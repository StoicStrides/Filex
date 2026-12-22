package app.filex

import app.filex.core.BumpDetector
import app.filex.core.Msg
import app.filex.core.OutFile
import app.filex.core.Progress
import app.filex.core.Protocol
import app.filex.core.Session
import app.filex.core.Transport
import app.filex.core.Trust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.PriorityQueue

/** Two phones talking over a pretend radio link with a delay, and clocks that disagree. */
class SessionTest {
    private class World(val lag: Long = 40) {
        var time = 1_000_000L
        private var order = 0
        private val events = PriorityQueue<Triple<Long, Int, () -> Unit>>(compareBy({ it.first }, { it.second }))
        fun after(ms: Long, f: () -> Unit) { events += Triple(time + ms, order++, f) }
        fun run(ms: Long = 5_000) {
            val end = time + ms
            while (events.isNotEmpty() && events.peek()!!.first <= end) {
                val (t, _, f) = events.poll()!!
                time = t
                f()
            }
            time = end
        }
    }

    private class Phone(
        val w: World, val id: String, peerId: String, secret: ByteArray?, confirmed: Boolean,
        val skew: Long = 0, token: String = "t",
    ) : Transport, Session.Listener {
        lateinit var other: Phone
        var trust = Trust.CHECKING
        var secret = secret
        var bumps = 0
        var last: Progress? = null
        val saved = ArrayList<String>()
        val discarded = ArrayList<Long>()
        val unreadable = HashSet<String>()
        var failSaving = false
        var fileLag = 100L
        var ids = 0L
        val s = Session(id, peerId, token.toByteArray(), secret, confirmed, this, { w.time + skew }, this)
        val sent = ArrayList<OutFile>()

        override fun send(bytes: ByteArray) = w.after(w.lag) { other.s.onMessage(bytes) }
        override fun prepare(file: OutFile): Long? {
            if (file.name in unreadable) return null
            sent += file
            return ++ids
        }
        override fun start(id: Long) = w.after(fileLag) {
            if (!other.s.onIncomingFile(id)) return@after s.onSent(id, false)
            other.s.onReceivedBytes(id, sent.last().size)
            other.s.onArrived(id, true)
            s.onSentBytes(id, sent.last().size)
            s.onSent(id, true)
        }
        override fun cancel(id: Long) = Unit
        override fun save(id: Long, meta: Msg.Meta, done: (Boolean) -> Unit) = w.after(5) {
            if (!failSaving) saved += meta.name
            done(!failSaving)
        }
        override fun discard(id: Long) { discarded += id }
        override fun onTrust(trust: Trust) { this.trust = trust }
        override fun onPaired(peerId: String, secret: ByteArray) { this.secret = secret }
        override fun onBump() { bumps++ }
        override fun onProgress(progress: Progress) { last = progress }
        fun bump() = s.onLocalBump(w.time + skew)
    }

    private val key = ByteArray(32) { 7 }
    private fun pair(
        w: World, aKey: ByteArray? = key, bKey: ByteArray? = key, confirmed: Boolean = false, aToken: String = "t",
    ): Pair<Phone, Phone> {
        val a = Phone(w, "a", "b", aKey, confirmed && aKey == null, skew = 0, token = aToken)
        val b = Phone(w, "b", "a", bKey, confirmed && bKey == null, skew = 987_654)
        a.other = b
        b.other = a
        a.s.start()
        b.s.start()
        w.run()
        return a to b
    }

    private fun file(name: String, size: Long = 1000) = OutFile(name, name, "image/jpeg", size)

    @Test fun `new phones agree on a secret and know each other next time`() {
        val w = World()
        val (a, b) = pair(w, null, null, confirmed = true)
        assertEquals(Trust.TRUSTED, a.trust)
        assertEquals(Trust.TRUSTED, b.trust)
        assertTrue(a.secret!!.contentEquals(b.secret!!))
        val (c, d) = pair(w, a.secret, b.secret)
        assertEquals(Trust.TRUSTED, c.trust)
        assertEquals(Trust.TRUSTED, d.trust)
    }

    @Test fun `a phone without the secret isn't trusted and can't send`() {
        val w = World()
        for (bad in listOf(null, ByteArray(32) { 9 })) {
            val (a, b) = pair(w, key, bad, confirmed = true)
            assertEquals(Trust.NEEDS_CODE, a.trust)
            assertFalse(b.s.send(listOf(file("x"))))
            // Even when it ignores the rules and pushes a file at us.
            assertFalse(a.s.onIncomingFile(5))
            a.s.onMessage(Protocol.encode(Msg.Offer(1, 1)))
            a.s.onMessage(Protocol.encode(Msg.Meta(5, "x", "a/b", 1)))
            a.s.onArrived(5, true)
            w.run()
            assertTrue(a.saved.isEmpty())
            assertNull(a.last)
        }
    }

    @Test fun `someone in the middle of the connection is noticed`() {
        val (a, b) = pair(World(), aToken = "different")
        assertEquals(Trust.NEEDS_CODE, a.trust)
        assertEquals(Trust.NEEDS_CODE, b.trust)
    }

    @Test fun `a phone that forgot us can pair again after both say yes`() {
        val w = World()
        val (a, b) = pair(w, key, null, confirmed = true)
        assertEquals(Trust.NEEDS_CODE, a.trust)
        assertEquals(Trust.WAITING_FOR_PEER, b.trust)
        a.s.confirmCode()
        w.run()
        assertEquals(Trust.TRUSTED, a.trust)
        assertEquals(Trust.TRUSTED, b.trust)
        assertTrue(a.secret!!.contentEquals(b.secret!!))
    }

    @Test fun `one bump is felt once by both phones although their clocks differ`() {
        for (lag in listOf(5L, 40L, 200L)) {
            val w = World(lag)
            val (a, b) = pair(w)
            a.bump()
            w.after(30) { b.bump() }
            w.after(160) { a.bump() } // the same bump, rattling
            w.after(190) { b.bump() }
            w.run()
            assertEquals("lag $lag", 1, a.bumps)
            assertEquals("lag $lag", 1, b.bumps)
            a.bump(); b.bump(); w.run()
            assertEquals(2, a.bumps)
        }
    }

    @Test fun `knocks at different times or on one phone do nothing`() {
        val w = World()
        val (a, b) = pair(w)
        a.bump()
        w.run(700)
        b.bump()
        w.run()
        a.bump()
        w.run()
        assertEquals(0, a.bumps + b.bumps)
    }

    @Test fun `files arrive in order and are counted when stored`() {
        val w = World()
        val (a, b) = pair(w)
        assertTrue(a.s.send(listOf(file("1.jpg"), file("2.jpg"), file("3.jpg"))))
        assertFalse(a.s.send(listOf(file("again"))))
        w.run()
        assertEquals(listOf("1.jpg", "2.jpg", "3.jpg"), b.saved)
        for (p in listOf(a.last!!, b.last!!)) {
            assertEquals(3, p.doneFiles)
            assertEquals(3000L, p.doneBytes)
            assertTrue(p.finished)
        }
        assertFalse(a.s.busy || b.s.busy)
        assertTrue(a.s.send(listOf(file("4.jpg"))))
    }

    @Test fun `a file that lands before its details is still stored`() {
        val w = World()
        val (a, b) = pair(w)
        a.fileLag = 1
        a.s.send(listOf(file("1.jpg"), file("2.jpg")))
        w.run()
        assertEquals(listOf("1.jpg", "2.jpg"), b.saved)
        assertTrue(a.last!!.finished && b.last!!.finished)
    }

    @Test fun `both phones can send at once`() {
        val w = World()
        val (a, b) = pair(w)
        a.s.send(listOf(file("a")))
        b.s.send(listOf(file("b")))
        w.run()
        assertEquals(listOf("a"), b.saved)
        assertEquals(listOf("b"), a.saved)
    }

    @Test fun `unreadable, unstorable and interrupted files are reported as failed`() {
        val w = World()
        val (a, b) = pair(w)
        a.unreadable += "2"
        a.s.send(listOf(file("1"), file("2"), file("3")))
        w.run()
        assertEquals(listOf("1", "3"), b.saved)
        assertEquals(2 to 1, a.last!!.doneFiles to a.last!!.failedFiles)
        assertEquals(2 to 1, b.last!!.doneFiles to b.last!!.failedFiles)

        b.failSaving = true
        a.s.send(listOf(file("4")))
        w.run()
        assertEquals(1, a.last!!.failedFiles)
        b.failSaving = false

        a.s.send(listOf(file("5"), file("6")))
        w.run(150)
        a.s.onLost()
        b.s.onLost()
        assertTrue(a.last!!.finished && a.last!!.failedFiles > 0)
        assertTrue(b.last!!.finished && b.last!!.failedFiles > 0)
    }

    @Test fun `names from the other phone can't escape the folder`() {
        assertEquals("_.._etc_passwd", Protocol.safeName("/../etc/passwd"))
        assertEquals("file", Protocol.safeName(".."))
        assertTrue(Protocol.safeName("x".repeat(400) + ".jpg").let { it.length <= 120 && it.endsWith(".jpg") })
        assertNull(Protocol.decode("nonsense".toByteArray()))
    }

    @Test fun `a sharp knock counts and slow movement doesn't`() {
        val d = BumpDetector()
        var hits = 0
        // Lifting and turning the phone over two seconds.
        for (i in 0..400) if (d.onReading(0f, 9.8f * i / 400, 9.8f - 9.8f * i / 400, i * 5L)) hits++
        assertEquals(0, hits)
        if (d.onReading(0f, 1f, 0f, 2005)) hits++
        if (d.onReading(0f, 12f, 0f, 2010)) hits++
        assertEquals(1, hits)
    }
}

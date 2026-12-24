package app.filex

import app.filex.core.Ask
import app.filex.core.Disk
import app.filex.core.LinkState
import app.filex.core.Msg
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Peers
import app.filex.core.Progress
import app.filex.core.Stage
import app.filex.core.Streams
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** A phone with everything that long distance needs, except a screen and Tor. */
class FarPhone(override val myId: String, override val myName: String, val dir: File, node: Node, quietMs: Long = 5_000, waitMs: LongRange = 100L..400L) : Peers {
    private val exec = Executors.newSingleThreadExecutor()
    fun <R> on(f: FarPhone.() -> R): R = exec.submit(Callable { f() }).get()

    val secrets = ConcurrentHashMap<String, ByteArray>()
    override val hasPeers get() = secrets.isNotEmpty()
    override fun secret(id: String) = secrets[id]
    override fun name(id: String): String? = null
    override fun remember(id: String, secret: ByteArray) { secrets[id] = secret }
    override fun rename(id: String, name: String) = Unit

    val saved = CopyOnWriteArrayList<Pair<String, ByteArray>>()
    @Volatile var onSave: () -> Unit = {}
    @Volatile var slow = 0L
    @Volatile var free = true
    @Volatile var link: LinkState = LinkState.Off
    @Volatile var ask: Ask? = null
    @Volatile var stage: Stage? = null
    @Volatile var progress: Progress? = null
    @Volatile var waiting: List<Parcel> = emptyList()
    @Volatile var refused = 0
    val asks = AtomicInteger()
    val history = CopyOnWriteArrayList<Progress>()

    val far: Far = Far(this, node, { exec.execute(it) }, { System.nanoTime() / 1_000_000 }, disk = { peer ->
        object : Disk {
            override val room = 10_000_000_000L
            override val inbox = File(dir, peer)
            override fun open(ref: Any) = object : java.io.ByteArrayInputStream(ref as ByteArray) {
                override fun read(b: ByteArray): Int {
                    if (slow > 0) Thread.sleep(slow)
                    return super.read(b)
                }
            }
            override fun save(file: File, meta: Msg.Meta): Boolean {
                saved += meta.name to file.readBytes()
                onSave()
                return true
            }
        }
    }, free = { free }, events = { _, _ ->
        object : FarEvents {
            override fun onLink(state: LinkState) { link = state }
            override fun onBump() = Unit
            override fun onProgress(progress: Progress) { this@FarPhone.progress = progress; if (progress.finished) history += progress }
            override fun onUnsent(unsent: List<OutFile>) = Unit
            override fun onPeerStage(stage: Stage?) { this@FarPhone.stage = stage }
            override fun onPeerPreview(index: Int, image: ByteArray) = Unit
            override fun onPeerDrag(position: Float) = Unit
            override fun onAsked(ask: Ask?) { this@FarPhone.ask = ask; if (ask != null) asks.incrementAndGet() }
            override fun onWaiting(parcels: List<Parcel>) { waiting = parcels }
            override fun onRefused(parcel: Parcel) { refused++ }
        }
    }, quietMs = quietMs, waitMs = waitMs)

    fun send(to: FarPhone, vararg files: OutFile) = on {
        far.person(to.myId)!!.send(Parcel(files.toList(), Stage(files.size, files.sumOf { it.size }, files.map { Stage.Item(it.name, it.mime) })))
    }
    fun answer(yes: Boolean) = on { far.everyone.forEach { it.link.session?.answer(yes) } }
    val ready get() = link is LinkState.Ready
}

fun until(what: String, seconds: Int = 15, test: () -> Boolean) {
    val end = System.nanoTime() + seconds * 1_000_000_000L
    while (!test()) {
        if (System.nanoTime() > end) throw AssertionError("still waiting: $what")
        Thread.sleep(10)
    }
}

class FarTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Stands in for the whole of Tor. */
    private inner class Net {
        val hosts = ConcurrentHashMap<String, (Streams) -> Unit>()
        val sockets = CopyOnWriteArrayList<Socket>()
        val bytes = AtomicLong()
        val dials = AtomicInteger()
        /** Connections that take nothing any more, but haven't closed. */
        @Volatile var stuck = 0
        private val made = AtomicInteger()
        fun cut() = sockets.toList().forEach { sockets -= it; it.close() }
        private fun streams(s: Socket) = Streams(s.getInputStream(), object : java.io.FilterOutputStream(s.getOutputStream()) {
            private val number = made.incrementAndGet()
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (number <= stuck) throw IOException("broken pipe")
                bytes.addAndGet(len.toLong())
                out.write(b, off, len)
            }
        }, s::close)

        inner class Side : Node {
            @Volatile var up = false
            override fun open(onReady: (Boolean) -> Unit) { up = true; Thread.sleep(30); onReady(true) }
            override fun close() { up = false }
            override fun host(seed: ByteArray, onStreams: (Streams) -> Unit): AutoCloseable {
                check(up)
                val name = Onion.address(seed)
                hosts[name] = onStreams
                return AutoCloseable { hosts.remove(name, onStreams) }
            }
            override fun dial(address: String): Streams {
                dials.incrementAndGet()
                val host = hosts[address]
                if (!up || host == null) throw IOException("nobody there")
                return ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { d ->
                    val a = Socket(d.inetAddress, d.localPort)
                    val b = d.accept()
                    sockets += listOf(a, b)
                    host(streams(b))
                    streams(a)
                }
            }
        }
    }

    private val net = Net()
    private val phones = ArrayList<FarPhone>()
    @After fun stop() = phones.forEach { p -> p.on { far.close() } }

    private fun phone(id: Char, name: String) = FarPhone(id.toString().repeat(16), name, tmp.newFolder(), net.Side()).also { phones += it }
    private fun pair(a: FarPhone, b: FarPhone) = Random.nextBytes(32).let { a.secrets[b.myId] = it; b.secrets[a.myId] = it }
    private fun two(open: Boolean = true): Pair<FarPhone, FarPhone> {
        val a = phone('a', "Oppo")
        val b = phone('b', "Mum")
        pair(a, b)
        a.on { far.set(listOf(b.myId)) }
        b.on { far.set(listOf(a.myId)) }
        if (open) {
            listOf(a, b).forEach { it.on { far.open() } }
            until("connected") { a.ready && b.ready }
        }
        return a to b
    }
    private fun file(name: String, size: Int) = OutFile(Random.nextBytes(size), name, "image/jpeg", size.toLong())
    private fun FarPhone.got(f: OutFile) {
        val mine = saved.filter { it.first == f.name }
        assertEquals("${f.name} arrived once", 1, mine.size)
        assertArrayEquals(f.ref as ByteArray, mine[0].second)
    }

    @Test fun `files arrive once the other person says yes`() {
        for (swap in listOf(false, true)) {
            val (a, b) = two().let { (x, y) -> if (swap) y to x else x to y }
            val files = arrayOf(file("1.jpg", 900_000), file("2.jpg", 0), file("3.jpg", 40))
            a.send(b, *files)
            until("asked") { b.ask != null && b.stage != null }
            assertEquals(Ask(3, 900_040), b.ask)
            assertEquals("Files", 3, b.stage!!.items.size)
            Thread.sleep(200)
            assertNull("nothing moves before that", b.progress)
            assertFalse("free for something else", a.on { far.busy } || b.on { far.busy })
            assertTrue(a.waiting.single().asked)
            b.answer(true)
            until("sent") { a.progress?.outcome == Outcome.DONE && b.progress?.outcome == Outcome.DONE }
            files.forEach { b.got(it) }
            assertTrue(a.waiting.isEmpty())
            phones.forEach { p -> p.on { far.close() } }
        }
    }

    @Test fun `no means no`() {
        val (a, b) = two()
        a.send(b, file("1.jpg", 1000))
        until("asked") { b.ask != null }
        b.answer(false)
        until("told") { a.refused == 1 }
        assertTrue(a.waiting.isEmpty() && b.saved.isEmpty() && a.progress == null && b.ask == null)
        // And taking it back before they answer.
        a.send(b, file("2.jpg", 1000))
        until("asked again") { b.ask != null }
        a.on { far.person(b.myId)!!.cancel() }
        until("gone") { b.ask == null }
        a.send(b, file("3.jpg", 1000))
        until("asked a third time") { b.ask != null }
        b.answer(true)
        until("sent") { b.saved.size == 1 }
    }

    @Test fun `files wait for someone who isn't there yet`() {
        val (a, b) = two(open = false)
        a.on { far.open() }
        val f = file("1.jpg", 5000)
        a.send(b, f)
        a.send(b, file("2.jpg", 10))
        Thread.sleep(700)
        assertEquals(2, a.waiting.size)
        assertFalse(a.waiting[0].asked)
        b.on { far.open() }
        until("asked") { b.ask != null }
        b.answer(true)
        until("one after the other") { b.saved.size == 1 && b.ask != null }
        b.got(f)
        b.answer(true)
        until("both") { b.saved.size == 2 && a.waiting.isEmpty() }
    }

    @Test fun `a dropped connection goes on where it stopped, without asking again`() {
        val (a, b) = two()
        a.slow = 2
        val first = file("0.jpg", 50_000)
        val movie = file("a.mp4", 12_000_000)
        a.send(b, first, movie, file("z.jpg", 3000))
        until("asked") { b.ask != null }
        b.answer(true)
        until("halfway") { (b.progress?.doneBytes ?: 0) > 6_000_000 }
        net.cut()
        until("noticed") { b.history.isNotEmpty() && a.history.isNotEmpty() }
        assertEquals(Outcome.LOST, b.history[0].outcome)
        until("sent", 30) { b.saved.size == 3 && a.waiting.isEmpty() }
        b.got(first)
        b.got(movie)
        assertEquals("asked once", 1, b.asks.get())
        assertTrue(b.history.last().again && !b.history[0].again)
        assertTrue("sent ${net.bytes.get()} for 12 MB", net.bytes.get() < 13_500_000)
        assertEquals("nothing left behind", 0, b.dir.walkTopDown().count { it.isFile })
    }

    @Test fun `the phone that sends can be the first to notice`() {
        val (a, b) = two()
        a.slow = 2
        val files = List(2) { file("$it.mp4", 6_000_000) }
        a.send(b, *files.toTypedArray())
        until("asked") { b.ask != null }
        b.answer(true)
        for (n in 1..3) {
            val before = b.progress?.doneBytes ?: 0
            until("moving", 20) { b.progress?.let { !it.finished && it.doneBytes > before + 1_000_000 } == true || b.saved.size == 2 }
            // Everything so far fails when it's written to, while reading just waits.
            net.stuck = net.dials.get() * 100
            Thread.sleep(150)
            net.stuck = 0
        }
        until("sent", 40) { b.saved.size == 2 && a.waiting.isEmpty() }
        files.forEach { b.got(it) }
        assertTrue("nothing counts as failed", a.history.none { it.failedFiles > 0 })
    }

    @Test fun `a file that was saved just before the connection dropped doesn't come twice`() {
        val (a, b) = two()
        val files = List(5) { file("$it.jpg", 20_000) }
        val cuts = AtomicInteger()
        b.onSave = { if (cuts.incrementAndGet() in listOf(1, 3)) net.cut() }
        a.send(b, *files.toTypedArray())
        until("asked") { b.ask != null }
        b.answer(true)
        until("all there", 30) { b.saved.size >= 5 && a.waiting.isEmpty() }
        Thread.sleep(300)
        files.forEach { b.got(it) }
    }

    @Test fun `what's left of one file never ends up in another`() {
        val (a, b) = two()
        a.slow = 2
        val old = file("IMG_1.jpg", 8_000_000)
        a.send(b, old)
        until("asked") { b.ask != null }
        b.answer(true)
        until("started") { (b.progress?.doneBytes ?: 0) > 2_000_000 }
        b.on { far.close() }
        a.on { far.person(b.myId)!!.cancel() }
        assertEquals("the first part is kept", 1, b.dir.walkTopDown().count { it.isFile })
        // Edited in the meantime: the same name and size, but not the same picture.
        val new = file("IMG_1.jpg", 8_000_000)
        a.slow = 0
        a.send(b, new)
        b.on { far.open() }
        until("asked about the new one") { b.ask != null }
        b.answer(true)
        until("sent", 30) { b.saved.size == 1 }
        b.got(new)
    }

    @Test fun `it only works when both have turned it on`() {
        val (a, b) = two(open = false)
        val c = phone('c', "Liv").also { pair(a, it) }
        b.on { far.set(emptyList()) }
        a.on { far.set(listOf(b.myId, c.myId)) }
        c.on { far.set(listOf(a.myId)) }
        listOf(a, b, c).forEach { it.on { far.open() } }
        until("Liv") { c.ready }
        Thread.sleep(600)
        assertEquals(LinkState.Off, b.link)
        assertEquals("one door each", 2, net.hosts.size)
        b.on { far.set(listOf(a.myId)) }
        until("Mum too") { b.ready }
        b.on { far.set(emptyList()) }
        until("and off again") { b.link == LinkState.Off && a.on { far.person(b.myId)!!.link.session == null } }
    }

    @Test fun `files that may go wait until this phone is free`() {
        val (a, b) = two()
        a.free = false
        a.send(b, file("1.jpg", 1000))
        until("asked") { b.ask != null }
        b.answer(true)
        Thread.sleep(400)
        assertTrue(b.saved.isEmpty() && a.progress == null)
        a.free = true
        a.on { far.go() }
        until("sent") { b.saved.size == 1 && a.progress?.outcome == Outcome.DONE }
    }

    @Test fun `opening and closing in a hurry ends the right way`() {
        val (a, b) = two()
        repeat(15) { n ->
            a.on { far.close() }
            if (n % 3 == 0) Thread.sleep(20)
            a.on { far.open() }
        }
        until("connected") { a.ready && b.ready }
        a.on { far.close() }
        until("closed") { a.link == LinkState.Off }
        Thread.sleep(300)
        assertEquals("no doors left open on this side", 0, net.hosts.size)
        val calls = net.dials.get()
        b.on { far.close() }
        Thread.sleep(600)
        assertTrue("no calls after closing", net.dials.get() - calls <= 1)
    }

    @Test fun `whatever happens to the connection, everything arrives once`() {
        val (a, b) = two()
        a.slow = 3
        val files = List(12) { file("$it.jpg", Random.nextInt(0, 3_000_000)) }
        a.send(b, *files.toTypedArray())
        until("asked") { b.ask != null }
        b.answer(true)
        var cuts = 0
        val end = System.nanoTime() + 60_000_000_000
        while (b.saved.size < 12 && System.nanoTime() < end) {
            Thread.sleep(Random.nextLong(30, 700))
            net.cut()
            cuts++
        }
        until("all there after $cuts cuts", 40) { b.saved.size >= 12 && a.waiting.isEmpty() }
        Thread.sleep(300)
        files.forEach { b.got(it) }
        assertEquals(1, b.asks.get())
        println("$cuts cuts")
    }
}

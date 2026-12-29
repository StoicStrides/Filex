package app.filex

import app.filex.core.Ask
import app.filex.core.LinkState
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Stage
import app.filex.core.Straight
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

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
        val carried = ConcurrentHashMap<Int, Long>()
        /** Up to this one, connections look fine, but nothing gets through any more. */
        @Volatile var mute = 0
        /** How many milliseconds everything takes to get to the other side. */
        @Volatile var lag = 0L
        /** The first one, and then the extra routes. */
        val connections = AtomicInteger()
        /** How many milliseconds 64 KB take on each connection. */
        @Volatile var delay: (Int) -> Long = { 0 }
        fun cutOne() = sockets.toList().drop(2).randomOrNull()?.let { sockets -= it; it.close() }
        fun cut() = sockets.toList().forEach { sockets -= it; it.close() }
        private fun streams(s: Socket, connection: Int) = Streams(s.getInputStream(), object : java.io.FilterOutputStream(s.getOutputStream()) {
            private val number = made.incrementAndGet()
            private val line by lazy { Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } } }
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (number <= stuck) throw IOException("broken pipe")
                if (connection <= mute) return
                bytes.addAndGet(len.toLong())
                carried.merge(number, len.toLong(), Long::plus)
                if (len > 1000) Thread.sleep(delay(connection) * len / 65_536)
                val at = System.nanoTime() + lag * 1_000_000
                val copy = b.copyOfRange(off, off + len)
                if (lag > 0) line.execute {
                    Thread.sleep(((at - System.nanoTime()) / 1_000_000).coerceAtLeast(0))
                    runCatching { out.write(copy) }
                } else out.write(b, off, len)
            }
        }, s::close)

        inner class Side : Node {
            @Volatile var up = false
            override fun open(onProgress: (Int) -> Unit) { up = true; onProgress(40); Thread.sleep(30); onProgress(100) }
            override fun close() { up = false }
            override fun host(seed: ByteArray, onStreams: (Streams) -> Unit): AutoCloseable {
                check(up)
                val name = Onion.address(seed)
                hosts[name] = onStreams
                return AutoCloseable { hosts.remove(name, onStreams) }
            }
            override fun dial(address: String, seconds: Long, lane: Int): Streams {
                dials.incrementAndGet()
                val host = hosts[address]
                if (!up || host == null) throw IOException("nobody there")
                return ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { d ->
                    val a = Socket(d.inetAddress, d.localPort)
                    val b = d.accept()
                    sockets += listOf(a, b)
                    val n = connections.incrementAndGet()
                    // Tor on Windows loses what the one that answers says before it has heard anything.
                    val heard = java.util.concurrent.atomic.AtomicBoolean()
                    val there = streams(b, n)
                    host(Streams(object : java.io.FilterInputStream(there.input) {
                        override fun read() = super.read().also { heard.set(true) }
                        override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, len).also { heard.set(true) }
                    }, object : java.io.FilterOutputStream(there.output) {
                        override fun write(b: ByteArray, off: Int, len: Int) { if (heard.get()) out.write(b, off, len) }
                    }, there.close))
                    streams(a, n)
                }
            }
        }
    }

    private val net = Net()
    private val phones = ArrayList<FarPhone>()
    @After fun stop() = phones.forEach { p -> p.on { far.close() } }

    private fun phone(id: Char, name: String, quietMs: Long = 5_000, straight: Straight? = null) =
        FarPhone(id.toString().repeat(16), name, tmp.newFolder(), net.Side(), quietMs, straight = straight).also { phones += it }
    private fun pair(a: FarPhone, b: FarPhone) = Random.nextBytes(32).let { a.secrets[b.myId] = it; b.secrets[a.myId] = it }
    private fun two(open: Boolean = true, quietMs: Long = 5_000, homes: Pair<Straight, Straight>? = null): Pair<FarPhone, FarPhone> {
        val a = phone('a', "Oppo", quietMs, homes?.first)
        val b = phone('b', "Mum", quietMs, homes?.second)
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
    /** What's still lying where files come in, apart from the list of what has been saved. */
    private fun FarPhone.left() = dir.walkTopDown().filter { it.isFile && it.name != "saved" }.toList()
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
        assertTrue("nothing left behind", b.left().isEmpty())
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

    @Test fun `a big file goes over several routes, and comes together right`() {
        for (swap in listOf(false, true)) {
            val (a, b) = two().let { (x, y) -> if (swap) y to x else x to y }
            net.delay = { 20 }
            net.carried.clear()
            val before = net.bytes.get()
            val files = List(3) { file("$it.flac", 15_000_000 + it * 777) }
            a.send(b, *files.toTypedArray())
            until("asked") { b.ask != null }
            b.answer(true)
            until("sent", 60) { b.saved.size == 3 && a.waiting.isEmpty() }
            files.forEach { b.got(it) }
            val busy = net.carried.values.count { it > 1_000_000 }
            assertTrue("$busy routes were used: ${net.carried.values}", busy in 5..8)
            assertTrue("little is sent twice", net.bytes.get() - before < 47_500_000)
            assertEquals(45_000_000L + 3 * 777, a.progress!!.doneBytes)
            net.delay = { 0 }
            phones.forEach { p -> p.on { far.close() } }
        }
    }

    @Test fun `routes that break are replaced, and nobody notices`() {
        val (a, b) = two()
        net.delay = { 15 }
        val movie = file("a.mp4", 60_000_000)
        a.send(b, movie)
        until("asked") { b.ask != null }
        b.answer(true)
        var cuts = 0
        while (b.saved.isEmpty() && cuts < 200) {
            Thread.sleep(150)
            if (net.cutOne() != null) cuts++
        }
        until("sent", 60) { b.saved.size == 1 && a.waiting.isEmpty() }
        b.got(movie)
        assertTrue("cut $cuts", cuts > 5)
        assertEquals("the transfer never stopped", listOf(Outcome.DONE), b.history.map { it.outcome })
    }

    @Test fun `one slow route doesn't hold up the rest`() {
        val (a, b) = two()
        // Every third one carries 60 KB/s, the others 3 MB/s.
        net.delay = { if (it % 3 == 0) 1_000 else 20 }
        val movie = file("a.mp4", 40_000_000)
        a.send(b, movie)
        until("asked") { b.ask != null }
        b.answer(true)
        val t = System.nanoTime()
        until("sent", 60) { b.saved.size == 1 && a.waiting.isEmpty() }
        val took = (System.nanoTime() - t) / 1e9
        b.got(movie)
        assertTrue("took $took s", took < 14)
    }

    @Test fun `a route that stays slow makes way for a new one`() = replaced(4, 8)

    /** The first connection carries less by design, so it isn't a slow one. */
    @Test fun `routes that are about as fast all stay`() = replaced(0, 7)

    private fun replaced(slow: Int, connections: Int) {
        val (a, b) = two()
        net.lag = 900
        // The slow one carries 30 KB/s, the others 650 KB/s.
        net.delay = { if (it == slow) 2_000 else 100 }
        val movie = file("a.mp4", 70_000_000)
        a.send(b, movie)
        until("asked") { b.ask != null }
        until("all routes are there before anyone says yes") { net.connections.get() == 7 }
        b.answer(true)
        until("sent", 60) { b.saved.size == 1 && a.waiting.isEmpty() }
        b.got(movie)
        assertEquals(connections, net.connections.get())
        assertEquals("it never stopped", listOf(Outcome.DONE), b.history.map { it.outcome })
    }

    @Test fun `what's there already is left out from far away too, but only after a yes`() {
        for (asks in listOf(true, false)) {
            val (a, b) = two()
            net.lag = 60
            if (!asks) b.noAsk += a.myId
            val old = Array(3) { file("$it.jpg", 700_000) }
            fun send(what: String, vararg files: OutFile): app.filex.core.Progress {
                val before = b.asks.get()
                val had = b.history.size
                a.send(b, *files)
                if (asks) {
                    until("$what: asked") { b.asks.get() > before && b.ask != null }
                    Thread.sleep(300)
                    assertEquals("nobody hears what's here before that", 0, b.looked)
                    b.answer(true)
                }
                until("$what: over") { a.waiting.isEmpty() && b.history.size > had }
                b.looked = 0
                assertEquals(what, listOf(Outcome.DONE, 0), b.history.last().run { listOf(outcome, failedFiles) })
                assertEquals("asked at most once", if (asks) before + 1 else before, b.asks.get())
                return b.history.last()
            }
            assertEquals(3 to 0, send("first", *old).let { it.count to it.already })
            b.skips = true
            b.on { far.tellSpots() }
            Thread.sleep(400)
            val new = file("new.jpg", 900_000)
            assertEquals(1 to 3, send("one more", *old, new).let { it.count to it.already })
            b.got(new)
            assertEquals(0 to 4, send("nothing new", *old, new).let { it.count to it.already })
            assertEquals(4, b.saved.size)
            // The same name and size, but not the same inside.
            val other = file("1.jpg", 700_000)
            assertEquals(1 to 1, send("another one", other, old[2]).let { it.count to it.already })
            assertArrayEquals(other.ref as ByteArray, b.saved.last().second)
            net.lag = 0
            over()
        }
    }

    /** A home with a router in front of it, which lets something in or not. */
    private open inner class Home(@Volatile var opens: Boolean = true, @Volatile var leads: Boolean = true) : Straight {
        val doors = CopyOnWriteArrayList<ServerSocket>()
        val open get() = doors.count { !it.isClosed }
        val dials = AtomicInteger()
        val sockets = CopyOnWriteArrayList<Socket>()
        val bytes = AtomicLong()
        private fun streams(s: Socket) = Streams(s.getInputStream(), object : java.io.FilterOutputStream(s.getOutputStream()) {
            override fun write(b: ByteArray, off: Int, len: Int) {
                bytes.addAndGet(len.toLong())
                // About 40 MB/s, on each of them.
                if (len > 1000) Thread.sleep(2)
                out.write(b, off, len)
            }
        }, s::close).also { sockets += s }

        override fun open(onStreams: (Streams) -> Unit): Straight.Door? {
            if (!opens) return null
            val d = ServerSocket(0, 16, InetAddress.getLoopbackAddress()).also { doors += it }
            thread(isDaemon = true) { runCatching { while (true) onStreams(streams(d.accept())) } }
            return object : Straight.Door {
                override val address = "8.8.4.4:${if (leads) d.localPort else 1}"
                override fun close() = d.close()
            }
        }

        override fun dial(address: String): Streams {
            dials.incrementAndGet()
            return streams(Socket(InetAddress.getLoopbackAddress(), Straight.parse(address)!!.second))
        }
        fun cut() = sockets.forEach { sockets -= it; it.close() }
    }

    private fun straight(h: Home, i: Home, swap: Boolean = false, allow: (FarPhone, FarPhone) -> Unit = { a, b -> a.goes += b.myId; b.goes += a.myId }): Pair<FarPhone, FarPhone> {
        val both = two(open = false, homes = h to i)
        allow(both.first, both.second)
        phones.takeLast(2).forEach { it.on { far.open() } }
        until("connected") { both.first.ready && both.second.ready }
        net.delay = { 60 }
        return if (swap) both.second to both.first else both
    }
    private fun FarPhone.gives(b: FarPhone, movie: OutFile) {
        send(b, movie)
        until("asked") { b.ask != null }
        b.answer(true)
    }
    private fun ends(a: FarPhone, b: FarPhone, movie: OutFile) {
        until("sent", 90) { b.saved.size == 1 && a.waiting.isEmpty() }
        b.got(movie)
        assertEquals("the transfer never stopped", listOf(Outcome.DONE), b.history.map { it.outcome })
    }
    /** Whole films would fill up the memory otherwise. */
    private fun over() {
        phones.forEach { p -> p.on { far.close() } }
        phones.clear()
    }
    private fun closed(vararg homes: Home) = until("every door is shut", 45) { homes.all { it.open == 0 } }

    @Test fun `files go straight there when both people allow that`() {
        for (swap in listOf(false, true)) for ((x, y) in listOf(true to true, true to false, false to true)) {
            val (h, i) = Home(x) to Home(y)
            val (a, b) = straight(h, i, swap)
            val before = net.bytes.get()
            val movie = file("a.mp4", 36_000_000)
            a.gives(b, movie)
            until("straight, $x $y") { a.goesNow && b.goesNow }
            assertTrue(h.sockets.size + i.sockets.size in 2..16)
            ends(a, b, movie)
            val tor = net.bytes.get() - before
            assertTrue("little of it went the long way: $tor", tor < 15_000_000)
            // The way in doesn't stay open, also while they're still connected.
            if (!swap && x && y) {
                closed(h, i)
                assertTrue(a.ready && b.ready)
                until("no longer") { !a.goesNow && !b.goesNow }
                // And there's a new one for the next file.
                val next = file("b.mp4", 36_000_000)
                a.gives(b, next)
                until("straight again") { a.goesNow && b.goesNow }
                until("sent", 60) { b.saved.size == 2 && a.waiting.isEmpty() }
                b.got(next)
            }
            over()
            closed(h, i)
            net.delay = { 0 }
        }
    }

    @Test fun `nothing goes straight, and nobody hears an address, unless both allow it`() {
        for (who in 0..2) {
            val (h, i) = Home() to Home()
            val (a, b) = straight(h, i) { a, b -> if (who == 0) a.goes += b.myId else if (who == 1) b.goes += a.myId }
            val movie = file("a.mp4", 30_000_000)
            a.gives(b, movie)
            ends(a, b, movie)
            assertEquals("nothing was opened or called", 0, h.doors.size + i.doors.size + h.dials.get() + i.dials.get())
            over()
        }
    }

    @Test fun `without a way through, everything takes the long one`() {
        for ((opens, leads) in listOf(false to true, true to false)) {
            val (h, i) = Home(opens, leads) to Home(opens, leads)
            val (a, b) = straight(h, i)
            net.delay = { 10 }
            val movie = file("a.mp4", 30_000_000)
            a.gives(b, movie)
            ends(a, b, movie)
            assertFalse(a.wentStraight || b.wentStraight)
            over()
            closed(h, i)
        }
    }

    @Test fun `a short way that breaks or is turned off doesn't stop anything`() {
        for (how in 0..2) {
            val (h, i) = Home() to Home()
            val (a, b) = straight(h, i)
            val movie = file("a.mp4", 40_000_000)
            a.gives(b, movie)
            until("straight") { a.goesNow && b.goesNow && a.progress!!.doneBytes > 10_000_000 }
            net.delay = { 10 }
            if (how == 0) listOf(h, i).forEach { it.cut() } else (if (how == 1) a else b).let { p ->
                p.goes.clear()
                p.on { far.everyone.forEach { it.link.tellStraight() } }
                until("both go the long way") { !a.goesNow && !b.goesNow }
                assertEquals(0, h.open + i.open)
            }
            ends(a, b, movie)
            over()
            closed(h, i)
        }
    }

    @Test fun `strangers at the door get nothing, and don't get in the way`() {
        val (h, i) = Home() to Home(opens = false)
        // The door is open, but the other one never comes.
        val (a, b) = straight(h, object : Home(false) { override fun dial(address: String) = throw IOException("no") })
        net.delay = { 60 }
        val movie = file("a.mp4", 40_000_000)
        a.gives(b, movie)
        until("a door") { h.open == 1 }
        val port = h.doors[0].localPort
        val knocks = List(40) { n ->
            Socket(InetAddress.getLoopbackAddress(), port).also { s ->
                runCatching {
                    when (n % 4) {
                        0 -> s.getOutputStream().write("GET / HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
                        1 -> s.getOutputStream().write(app.filex.core.Link.LANE_MAGIC + Random.nextBytes(16) + Random.nextBytes(2_000))
                        2 -> s.getOutputStream().write(Random.nextBytes(100_000))
                    }
                }
            }
        }
        for (s in knocks) {
            s.soTimeout = 12_000
            val said = runCatching { s.getInputStream().read() }
            assertTrue("shown out without a word: $said", said.getOrNull() == -1 || said.exceptionOrNull() is java.net.SocketException)
        }
        ends(a, b, movie)
        assertFalse(a.wentStraight || b.wentStraight)
        assertEquals(0, i.doors.size)
    }

    @Test fun `only places on the internet count as an address`() {
        for (bad in listOf("192.168.1.1:80", "10.0.0.1:80", "127.0.0.1:80", "169.254.1.1:80", "172.20.0.1:80", "100.100.0.1:80", "0.0.0.0:80", "224.0.0.1:80", "255.255.255.255:80", "192.0.2.1:80")) {
            assertFalse(bad, Straight.isPublic(Straight.parse(bad)!!.first))
            assertTrue(bad, runCatching { Router().dial(bad) }.exceptionOrNull() is IOException)
        }
        for (good in listOf("81.2.3.4:80", "100.63.1.1:80", "100.128.0.1:80", "172.15.0.1:1", "172.32.0.1:65535")) assertTrue(good, Straight.isPublic(Straight.parse(good)!!.first))
        for (nonsense in listOf("example.com:80", "1.2.3:80", "1.2.3.4", "1.2.3.4:0", "1.2.3.4:70000", "1.2.3.400:80", "", "[::1]:80", "1.2.3.4:80 ", "localhost:1")) assertNull(nonsense, Straight.parse(nonsense))
    }

    @Test fun `stopping halfway leaves nothing behind, and the next file is fine`() {
        val (a, b) = two()
        net.delay = { 20 }
        a.send(b, file("a.mp4", 40_000_000))
        until("asked") { b.ask != null }
        b.answer(true)
        until("halfway", 30) { (b.progress?.doneBytes ?: 0) > 15_000_000 }
        a.on { far.everyone.first().cancel() }
        until("stopped") { b.progress?.outcome == Outcome.CANCELLED && a.progress?.outcome == Outcome.CANCELLED }
        val next = file("b.mp4", 5_000_000)
        a.send(b, next)
        until("asked again") { b.ask != null }
        b.answer(true)
        until("sent", 30) { b.saved.size == 1 && a.waiting.isEmpty() }
        b.got(next)
        until("nothing left") { b.left().isEmpty() }
        // Small enough to be in line completely when it's stopped.
        net.delay = { 2_000 }
        a.send(b, file("c.mp4", 400_000))
        until("asked once more") { b.ask != null }
        b.answer(true)
        until("begun") { b.dir.walkTopDown().any { it.isFile } }
        Thread.sleep(300)
        b.on { far.everyone.first().link.session!!.cancel() }
        until("stopped") { b.progress?.outcome == Outcome.CANCELLED && a.progress?.outcome == Outcome.CANCELLED }
        until("nothing left") { b.left().isEmpty() }
        assertEquals(1, b.saved.size)
    }

    @Test fun `a backup with thousands of files gets there from far away`() {
        val (a, b) = two()
        val all = Array(12_000) { file("r.$it.mca", 200).copy(dir = "world/region ${it % 25}") }
        a.send(b, *all)
        until("asked", 30) { b.ask != null }
        b.answer(true)
        until("sent", 170) { a.waiting.isEmpty() && b.history.isNotEmpty() }
        assertEquals(listOf(Outcome.DONE, 12_000, 0), b.history.last().run { listOf(outcome, doneFiles, failedFiles) })
        assertEquals("each of them once", 12_000, b.saved.size)
    }

    @Test fun `at no moment does it forget how much of a file is there`() {
        val file = File(tmp.newFolder(), "a.part")
        val basket = app.filex.core.Basket(file, 0, 400_000_000, marks = true)
        val piece = java.nio.ByteBuffer.allocate(app.filex.core.Lanes.PIECE)
        val done = java.util.concurrent.atomic.AtomicBoolean()
        val seen = ArrayList<Long>()
        val looks = thread { while (!done.get()) seen += app.filex.core.Basket.sound(file) }
        var at = 0L
        while (at + piece.capacity() <= 400_000_000) { basket.put(at, piece.duplicate()); at += piece.capacity() }
        done.set(true)
        looks.join()
        assertTrue("${seen.size}", seen.size > 100)
        assertEquals("it only ever grows", seen.sorted(), seen)
        assertTrue(seen.last() > 390_000_000)
        basket.close()
        assertEquals("nothing else stays behind", listOf("a.part"), file.parentFile!!.list()!!.toList())
    }

    @Test fun `a phone that Android shuts down halfway goes on from there too`() {
        val (a, b) = two()
        net.delay = { 20 }
        val movie = file("a.mp4", 40_000_000)
        a.send(b, movie)
        until("asked") { b.ask != null }
        b.answer(true)
        until("halfway", 30) { (b.progress?.doneBytes ?: 0) > 20_000_000 }
        // Or it could be over before the phone is off.
        net.delay = { 3_000 }
        // What's on the storage at some random moment, with holes and all.
        val copy = tmp.newFolder()
        b.dir.walkTopDown().filter { it.isFile }.sortedByDescending { it.name.endsWith(".at") }.forEach { f ->
            val to = File(copy, f.relativeTo(b.dir).path).also { it.parentFile!!.mkdirs() }
            f.inputStream().use { i -> to.outputStream().use { i.copyTo(it) } }
        }
        b.on { far.close() }
        b.dir.deleteRecursively()
        copy.copyRecursively(b.dir)
        net.delay = { 20 }
        val before = net.bytes.get()
        b.on { far.open() }
        until("asked, as it can't remember", 60) { b.ask != null || b.saved.isNotEmpty() }
        b.answer(true)
        until("sent", 60) { b.saved.size == 1 && a.waiting.isEmpty() }
        b.got(movie)
        assertTrue("sent ${net.bytes.get() - before} again", net.bytes.get() - before < 26_000_000)
    }

    @Test fun `version 0,6,17 on the other phone still works, over one route`() {
        val (a, b) = two()
        val conn = a.on { far.everyone.first().link.let { l -> app.filex.core.Link::class.java.getDeclaredField("conn").apply { isAccessible = true }.get(l)!! } }
        Thread.sleep(300)
        conn.javaClass.getDeclaredField("canSpread").apply { isAccessible = true }.setBoolean(conn, false)
        net.carried.clear()
        val movie = file("a.mp4", 10_000_000)
        a.send(b, movie)
        until("asked") { b.ask != null }
        b.answer(true)
        until("sent", 30) { b.saved.size == 1 && a.waiting.isEmpty() }
        b.got(movie)
        assertEquals(1, net.carried.values.count { it > 1_000_000 })
    }

    @Test fun `it only says that it waits for a yes when the question has arrived`() {
        for (swap in listOf(false, true)) {
            val (a, b) = two(quietMs = 60_000).let { (x, y) -> if (swap) y to x else x to y }
            // What they still had to say to each other.
            Thread.sleep(500)
            // One of them changed networks, and neither has noticed.
            net.mute = net.connections.get()
            val photo = file("a.jpg", 300_000)
            a.send(b, photo)
            until("offered") { a.waiting.singleOrNull()?.asked == true }
            Thread.sleep(2_000)
            assertTrue(a.ready && b.ready)
            assertTrue("nobody has seen the question", b.ask == null && !a.waiting.single().arrived)
            until("found again, and asked", 20) { b.ask != null }
            until("now it waits for a yes") { a.waiting.single().arrived }
            b.answer(true)
            until("sent") { b.saved.size == 1 && a.waiting.isEmpty() }
            b.got(photo)
            assertEquals(1, b.asks.get())
            phones.forEach { p -> p.on { far.close() } }
        }
    }

    @Test fun `files from a device of your own come in without asking, and nobody else's do`() {
        val (a, b) = two()
        b.noAsk += a.myId
        val one = file("one.jpg", 700_000)
        a.send(b, one)
        until("there") { b.saved.size == 1 && a.waiting.isEmpty() }
        b.got(one)
        assertFalse("this is something new, not the rest of something", b.history.last().again)
        // One after the other, with nobody there, and only when there's time for it.
        b.free = false
        val two = file("two.jpg", 10)
        val three = file("three.jpg", 10)
        a.send(b, two)
        a.send(b, three)
        Thread.sleep(500)
        assertEquals(1, b.saved.size)
        b.free = true
        until("the others", 60) { b.saved.size == 3 }
        assertEquals(0, b.asks.get())
        // It only counts in one direction, and only for as long as it's on.
        b.send(a, one)
        until("asked over there") { a.ask != null }
        a.answer(false)
        until("told") { b.refused == 1 }
        b.noAsk -= a.myId
        a.send(b, one)
        until("asked again") { b.ask != null }
        assertEquals(3, b.saved.size)
    }

    /** What the test files are called on the shelf, and which of them can only be opened for the moment. */
    private class Known : Refs {
        val files = ConcurrentHashMap<String, ByteArray>()
        val loose = CopyOnWriteArrayList<Any>()
        val held = CopyOnWriteArrayList<Any>()
        /** They're on a drive that isn't there right now. */
        @Volatile var away = false
        private fun name(ref: Any) = files.entries.firstOrNull { it.value === ref }?.key
        override fun write(ref: Any) = name(ref) ?: "f${files.size}".also { files[it] = ref as ByteArray }
        override fun read(text: String): Any = files[text] ?: text
        override fun open(ref: Any) = (ref as ByteArray).inputStream()
        override fun hold(refs: List<Any>) = refs.filter { r -> loose.any { it === r } }.also { held.addAll(refs - it.toSet()) }
        override fun letGo(refs: List<Any>, others: Set<Any>) { held.removeAll((refs - others).toSet()) }
    }

    private val known = Known()
    private fun keeper(dir: File, room: Long = 100_000_000_000) =
        FarPhone("a".repeat(16), "Oppo", tmp.newFolder(), net.Side(), shelf = Shelf(dir, known) { room }).also { phones += it; it.reads = { !known.away } }

    /** One that keeps what waits, and someone who isn't there yet. */
    private fun waiting(dir: File, room: Long = 100_000_000_000): Pair<FarPhone, FarPhone> {
        val a = keeper(dir, room)
        val b = phone('b', "Mum")
        pair(a, b)
        a.on { far.set(listOf(b.myId)); far.open() }
        b.on { far.set(listOf(a.myId)) }
        return a to b
    }
    /** The same phone, after it was shut down. */
    private fun FarPhone.again(dir: File) = keeper(dir).also { new ->
        on { far.close() }
        // All of it is gone before it starts again. Otherwise the old one could still take the new one's place.
        until("shut down") { !(node as Net.Side).up }
        new.secrets += secrets
        new.on { far.set(new.secrets.keys.toList()); far.open() }
    }
    private fun File.all() = walkTopDown().filter { it.isFile }.map { it.name }.toList()

    @Test fun `files wait through a restart`() {
        val dir = tmp.newFolder()
        val (a, b) = waiting(dir)
        val one = file("one.flac", 400_000).copy(dir = "Album/Disc 1", album = true)
        val two = file("two é 🎵.jpg", 200_000).copy(place = "01")
        val later = file("later.txt", 10)
        a.on { far.person(b.myId)!!.run { send(Parcel(listOf(one, two), Stage(2, 600_000, listOf(Stage.Item("Album", "audio/flac", 1), Stage.Item("two", "image/jpeg")), listOf(-1, 5, 9, 2)), mapOf(1 to ByteArray(500) { 7 }))); send(Parcel(listOf(later), Stage(1, 10, emptyList()))) } }
        until("written down") { File(dir, "${b.myId}.json").exists() && a.waiting.size == 2 }
        a.on { far.written() }
        assertTrue(a.on { far.waits })
        val c = a.again(dir)
        assertTrue("known at once", c.on { far.waits })
        until("back") { c.waiting.size == 2 }
        assertEquals(listOf(2, 1), c.waiting.map { it.files.size })
        assertEquals("and marked the same", a.waiting.map { p -> p.id to p.files }, c.waiting.map { p -> p.id to p.files })
        b.on { far.open() }
        until("asked") { b.ask != null && b.stage != null }
        assertEquals(Stage(2, 600_000, listOf(Stage.Item("Album", "audio/flac", 1), Stage.Item("two", "image/jpeg")), listOf(-1, 5, 9, 2)), b.stage)
        b.answer(true)
        until("there") { b.saved.size == 2 }
        b.got(one)
        b.got(two)
        until("the next one is asked for") { b.asks.get() == 2 }
        b.answer(false)
        until("nothing left") { c.waiting.isEmpty() && dir.all().isEmpty() }
        assertFalse(c.on { far.waits })
        assertTrue("access given back", known.held.isEmpty())
    }

    @Test fun `a phone that sends and is shut down halfway goes on, and nothing arrives twice`() {
        val dir = tmp.newFolder()
        val (a, b) = waiting(dir)
        b.on { far.open() }
        until("connected") { a.ready && b.ready }
        val songs = List(12) { file("$it.flac", 1_500_000) }
        net.delay = { 8 }
        a.send(b, *songs.toTypedArray())
        until("asked") { b.ask != null }
        b.answer(true)
        until("some are there") { b.saved.size in 3..9 }
        // Shut down without a warning, so what's on the storage now is all there is.
        val copy = tmp.newFolder()
        dir.copyRecursively(copy, overwrite = true)
        net.delay = { 0 }
        a.again(copy)
        until("all there", 60) { b.saved.size >= 12 }
        Thread.sleep(1_500)
        assertEquals(songs.map { it.name }.sorted(), b.saved.map { it.first }.sorted())
        songs.forEach { b.got(it) }
        assertEquals("asked only once", 1, b.asks.get())
        until("nothing left") { copy.all().isEmpty() }
    }

    @Test fun `what another app shared is copied, so it can wait as well`() {
        val dir = tmp.newFolder()
        val (a, b) = waiting(dir)
        val shared = file("shared.mp4", 3_000_000)
        val picked = file("picked.jpg", 1_000)
        known.loose += shared.ref
        a.send(b, shared, picked)
        until("copied") { a.waiting.singleOrNull()?.files?.first()?.ref is File }
        a.on { far.written() }
        assertEquals("only the shared one", listOf(picked.ref), known.held.toList())
        a.on { far.everyone.forEach { it.cancel(onlyLoose = true) } }
        assertEquals("closing the app takes nothing away", 1, a.waiting.size)
        val c = a.again(dir)
        until("back") { c.waiting.size == 1 }
        b.on { far.open() }
        until("asked") { b.ask != null }
        b.answer(true)
        until("there") { b.saved.size == 2 }
        b.got(shared)
        b.got(picked)
        until("the copy is gone") { dir.all().isEmpty() }
    }

    @Test fun `without room for a copy, it only waits while Filex is open`() {
        val dir = tmp.newFolder()
        val (a, b) = waiting(dir, room = 501_000_000)
        val shared = file("shared.mp4", 3_000_000)
        val picked = file("picked.jpg", 1_000)
        known.loose += shared.ref
        a.send(b, shared)
        a.send(b, picked)
        until("said") { a.waiting.size == 2 && a.waiting[0].loose && !a.waiting[1].loose }
        a.on { far.everyone.forEach { it.cancel(onlyLoose = true) } }
        assertEquals(listOf("picked.jpg"), a.waiting.flatMap { it.files }.map { it.name })
        a.on { far.written() }
        until("written down") { dir.all() == listOf("${b.myId}.json") }
        // Closed at once, before it's clear whether there's room.
        a.on { far.person(b.myId)!!.run { send(Parcel(listOf(shared), Stage(1, 1, emptyList()))); cancel(onlyLoose = true) } }
        until("gone again") { a.waiting.flatMap { it.files }.map { it.name } == listOf("picked.jpg") }
    }

    @Test fun `taking files back, turning someone off, and files that are gone leave nothing behind`() {
        val dir = tmp.newFolder()
        val (a, b) = waiting(dir)
        val f = file("f.jpg", 1_000)
        fun put() {
            a.send(b, f)
            a.on { far.written() }
            until("kept") { dir.all().isNotEmpty() }
        }
        put()
        a.on { far.person(b.myId)!!.cancel() }
        until("taken back") { dir.all().isEmpty() && known.held.isEmpty() }
        put()
        a.on { far.set(emptyList()) }
        until("turned off") { dir.all().isEmpty() && known.held.isEmpty() }
        a.on { far.set(listOf(b.myId)) }
        assertTrue(a.waiting.isEmpty() || a.on { !far.waits })
        val c = a.again(dir)
        // Someone who was turned off while Filex wasn't there, a list that was cut short, and a leftover copy.
        File(dir, "c".repeat(16) + ".json").writeText("{}")
        File(dir, b.myId + ".json").writeText("{\"parcels\":[{\"id\"")
        File(dir, "abc123").apply { mkdirs() }.resolve("0").writeText("x")
        val d = c.again(dir)
        until("tidy") { !d.on { far.waits } && dir.walkTopDown().toList() == listOf(dir) }
        // And after all that, it still works.
        b.on { far.open() }
        until("connected") { d.ready && b.ready }
        d.send(b, f)
        until("asked") { b.ask != null }
        b.answer(true)
        until("there") { b.saved.size == 1 }
    }

    /** Two that have never been near each other. */
    private fun strangers(): Pair<FarPhone, FarPhone> {
        val a = phone('a', "Desktop")
        val b = phone('b', "Nick")
        listOf(a, b).forEach { it.on { far.open(); meeting.start() } }
        return a to b
    }
    private fun FarPhone.type(text: String) = on { meeting.enter(text) }
    private fun FarPhone.say(yes: Boolean) = on { meeting.answer(yes) }

    @Test fun `strangers meet with a code, compare numbers, and can send from then on`() {
        for (swap in listOf(false, true)) {
            val (a, b) = strangers().let { (x, y) -> if (swap) y to x else x to y }
            assertTrue(a.meet!!.code.matches(Regex("([0-9A-Z]{4}-){3}[0-9A-Z]{4}")) && a.meet!!.code != b.meet!!.code)
            assertFalse("their own", a.type(a.meet!!.code))
            assertFalse("not whole", b.type(a.meet!!.code.dropLast(1)))
            assertTrue(b.type("Hi! Here's the code for Filex: ${a.meet!!.code.lowercase()}, type it in"))
            until("numbers") { a.number != null && b.number != null }
            assertEquals(a.number, b.number)
            assertTrue("nothing yet", a.secrets.isEmpty() && b.secrets.isEmpty())
            a.say(true)
            until("waiting") { (a.meet?.link as? LinkState.Code)?.waiting == true }
            Thread.sleep(300)
            assertTrue("it takes both", a.secrets.isEmpty() && b.secrets.isEmpty())
            b.say(true)
            until("paired") { a.met.isNotEmpty() && b.met.isNotEmpty() }
            assertEquals(listOf(listOf(b.myName), listOf(a.myName)), listOf(a.met, b.met))
            assertArrayEquals(a.secrets[b.myId], b.secrets[a.myId])
            assertEquals("who's a computer", if (swap) listOf(b.myId) to emptyList<String>() else emptyList<String>() to listOf(a.myId), a.computers.toList() to b.computers.toList())
            until("connected as usual") { a.on { far.person(b.myId)?.link?.session?.trust == app.filex.core.Trust.TRUSTED } && a.meet == null && b.meet == null }
            val photo = file("a.jpg", 300_000)
            a.send(b, photo)
            until("asked") { b.ask != null }
            b.answer(true)
            until("there") { b.saved.size == 1 }
            b.got(photo)
            until("only the usual way is left") { net.hosts.size == 1 }
            phones.forEach { p -> p.on { far.close() } }
            phones.clear()
        }
    }

    @Test fun `both type in the other's code`() = repeat(4) {
        val (a, b) = strangers()
        val codes = a.meet!!.code to b.meet!!.code
        if (it % 2 == 0) { a.type(codes.second); b.type(codes.first) } else { b.type(codes.first); Thread.sleep(150L * it); a.type(codes.second) }
        until("the same number") { a.number != null && a.number == b.number }
        val number = a.number
        Thread.sleep(1_500)
        assertEquals("and it stays", listOf(number, number), listOf(a.number, b.number))
        a.say(true)
        b.say(true)
        until("paired") { a.met.isNotEmpty() && b.met.isNotEmpty() }
        phones.forEach { p -> p.on { far.close() } }
        phones.clear()
    }

    @Test fun `different numbers, so nobody is paired, and the code is used up`() {
        val (a, b) = strangers()
        val code = a.meet!!.code
        b.type(code)
        until("numbers") { a.number != null && b.number != null }
        b.say(true)
        a.say(false)
        until("ended here, and gone there") { a.meet == null && b.meet?.link == LinkState.Searching }
        Thread.sleep(1_500)
        assertTrue(a.secrets.isEmpty() && b.secrets.isEmpty() && b.number == null)
        assertFalse("nobody answers any more", Onion.address(MeetCode.read(code)!!.seed) in net.hosts.keys)
        b.on { meeting.stop() }
        until("nor there") { net.hosts.isEmpty() }
    }

    @Test fun `someone else with the code can't push in while they compare`() {
        val (a, b) = strangers()
        val c = phone('c', "Someone")
        c.on { far.open(); meeting.start() }
        b.type(a.meet!!.code)
        until("numbers") { a.number != null && b.number != null }
        val number = a.number
        c.type(a.meet!!.code)
        Thread.sleep(2_500)
        assertTrue(a.number == number && b.number == number && c.number == null)
        a.say(true)
        b.say(true)
        until("paired") { a.met.isNotEmpty() && b.met.isNotEmpty() }
        assertEquals(setOf(b.myId), a.secrets.keys.toSet())
        Thread.sleep(2_000)
        assertTrue("and the code is used up", c.number == null && c.secrets.isEmpty())
    }

    @Test fun `a code runs out, but not while they compare`() {
        val a = phone('a', "Desktop").apply { lastsMs = 1_500 }
        val b = phone('b', "Nick")
        listOf(a, b).forEach { it.on { far.open(); meeting.start() } }
        val code = a.meet!!.code
        until("over") { a.meet?.over == true }
        assertFalse(Onion.address(MeetCode.read(code)!!.seed) in net.hosts.keys)
        assertFalse("nothing goes any more", a.type(b.meet!!.code))
        a.on { meeting.start() }
        assertTrue(a.meet!!.code != code)
        b.type(a.meet!!.code)
        until("numbers") { a.number != null && b.number != null }
        Thread.sleep(2_500)
        assertTrue(a.number != null && a.number == b.number)
        // The connection drops, and comes back with another number.
        net.cut()
        until("nothing to compare", 5) { a.number == null }
    }

    @Test fun `Tor forgets between calls, and is never told too soon`() {
        // Like Tor: 200 ms instead of 10 seconds, and told sooner, it cuts off whoever is just calling.
        val told = CopyOnWriteArrayList<Long>()
        val calling = AtomicInteger()
        val cut = AtomicInteger()
        val f = Forgetting(everyMs = 200, lateMs = 2_000) { told += System.nanoTime() / 1_000_000; if (calling.get() > 0) cut.incrementAndGet() }
        f.await()
        assertTrue("nothing to forget yet", told.isEmpty())
        val callers = List(3) { n ->
            Thread {
                repeat(6) {
                    f.await()
                    val before = told.size
                    f.begin()
                    calling.incrementAndGet()
                    Thread.sleep(20L + 25 * n)
                    calling.decrementAndGet()
                    f.end(failed = true)
                    Thread.sleep(5)
                    if (n == 0 && it > 0) assertTrue(before > 0)
                }
            }.apply { start() }
        }
        callers.forEach { it.join(20_000) }
        assertTrue("$told", told.size >= 4 && told.zipWithNext().all { (a, b) -> b - a >= 199 })
        assertEquals("nobody was cut off", 0, cut.get())
        // Someone who takes forever doesn't hold up the others for as long.
        f.begin()
        f.begin()
        f.end(failed = true)
        val t = System.nanoTime()
        f.await()
        assertTrue((System.nanoTime() - t) / 1_000_000 in 1_900..4_000)
    }

    @Test fun `codes`() {
        val codes = List(2_000) { MeetCode.make() }
        assertEquals(2_000, codes.toSet().size)
        for (c in codes) assertEquals(c, MeetCode.read(c.text))
        val c = codes[0]
        assertEquals(c, MeetCode.read(c.text.replace("-", "")))
        assertEquals(c, MeetCode.read(c.text.replace('-', ' ').replace('0', 'o').replace('1', 'l')))
        for (x in codes) assertEquals(x, MeetCode.read("Pair with this code please ${x.text.replace("-", " \u2013 ")} thanks"))
        for (bad in listOf("", "ABCD", "hello", c.text.drop(1), "1234-5678")) assertEquals(null, MeetCode.read(bad))
        // One wrong letter shows nearly always.
        val slipped = codes.count { x -> MeetCode.read((if (x.text[0] == 'A') 'B' else 'A') + x.text.drop(1)) != null }
        assertTrue("$slipped", slipped < 120)
    }

    @Test fun `coming back to Filex finds out that the connection is gone`() {
        val (a, b) = two(quietMs = 60_000)
        listOf(a, b).forEach { it.on { far.rest(true) } }
        // What's still on its way would count as a sign of life.
        Thread.sleep(500)
        net.mute = net.connections.get()
        val before = net.connections.get()
        a.on { far.rest(false) }
        until("connected again", 20) { net.connections.get() > before && a.ready && b.ready }
    }

    @Test fun `changing networks halfway goes on without asking again`() {
        for (mover in 0..1) {
            val both = two(quietMs = 60_000).toList()
            val (a, b) = both
            net.delay = { 30 }
            val movie = file("a.mp4", 40_000_000)
            a.send(b, movie)
            until("asked") { b.ask != null }
            b.answer(true)
            until("halfway", 30) { (b.progress?.doneBytes ?: 0) > 15_000_000 }
            net.mute = net.connections.get()
            both[mover].on { far.moved() }
            until("sent", 90) { b.saved.size == 1 && a.waiting.isEmpty() }
            b.got(movie)
            assertEquals(1, b.asks.get())
            phones.forEach { p -> p.on { far.close() } }
        }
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

    // --- What the audit of December 2026 found -----------------------------------------------

    private fun FarPhone.agree(what: String = "asked") {
        until(what) { ask != null }
        answer(true)
    }

    @Test fun `a file that's edited while it waits goes the way it is now`() {
        for (size in listOf(25_000, 15_000)) {
            val (a, b) = two(open = false)
            val essay = File(tmp.newFolder(), "essay.docx").apply { writeBytes(Random.nextBytes(20_000)) }
            a.on { far.open() }
            a.send(b, OutFile(essay, essay.name, "application/msword", essay.length()))
            Thread.sleep(200)
            essay.writeBytes(Random.nextBytes(size))
            b.on { far.open() }
            b.agree()
            until("sent") { a.progress?.outcome == Outcome.DONE && a.waiting.isEmpty() }
            assertArrayEquals(essay.readBytes(), b.saved.single().second)
        }
    }

    @Test fun `a file that changes while it's being sent fails, and goes with the next try`() {
        val (a, b) = two()
        val log = File(tmp.newFolder(), "log.txt").apply { writeBytes(Random.nextBytes(3_000_000)) }
        a.slow = 20
        a.send(b, OutFile(log, log.name, "text/plain", log.length()))
        b.agree()
        until("on its way") { (b.progress?.doneBytes ?: 0) > 500_000 }
        log.appendBytes(Random.nextBytes(1_000))
        until("over", 30) { a.progress?.finished == true && b.progress?.finished == true }
        assertEquals(1, a.progress!!.unread)
        assertTrue(b.saved.isEmpty() && b.left().isEmpty())
        a.slow = 0
        a.on { far.person(b.myId)!!.again() }
        until("sent") { a.waiting.isEmpty() }
        assertArrayEquals(log.readBytes(), b.saved.single().second)
    }

    /** Someone with an earlier version, who sends more than was said. What's in the last pieces can't be saved, and nobody may hang. */
    @Test fun `trouble with the last pieces ends it on both sides`() {
        val (a, b) = two()
        net.delay = { 30 }
        val said = 3_000_000
        a.send(b, OutFile(Random.nextBytes(said), "a.bin", "x", said.toLong()))
        until("asked") { b.ask != null }
        b.answer(true)
        until("begun") { b.left().isNotEmpty() }
        // Whatever it's written to doesn't take any more.
        val conn = b.on { far.everyone.first().link.let { l -> app.filex.core.Link::class.java.getDeclaredField("conn").apply { isAccessible = true }.get(l)!! } }
        val coming = conn.javaClass.getDeclaredField("incoming").apply { isAccessible = true }.get(conn) as Map<*, *>
        until("there") { coming.isNotEmpty() }
        val basket = coming.values.first()!!.let { i -> i.javaClass.getDeclaredField("basket").apply { isAccessible = true }.get(i)!! }
        until("all but the last pieces are on their way") { (b.progress?.doneBytes ?: 0) > 1_000_000 }
        (basket.javaClass.getDeclaredField("out").apply { isAccessible = true }.get(basket) as java.io.RandomAccessFile).close()
        until("over on both sides") { a.progress?.finished == true && b.progress?.finished == true }
        assertEquals(1, a.progress!!.failedFiles)
        assertFalse(a.on { far.busy } || b.on { far.busy })
    }

    @Test fun `what couldn't be saved stays, lets others go first, and goes again`() {
        val (a, b) = two()
        val files = List(3) { file("$it.jpg", 1_000) }
        b.saves = { it.name != "1.jpg" }
        a.send(b, *files.toTypedArray())
        b.agree()
        until("over") { a.progress?.finished == true }
        until("one is left") { a.waiting.singleOrNull()?.files?.map { it.name } == listOf("1.jpg") && a.waiting[0].stuck != null }
        assertFalse("nothing to stay online for", a.on { far.waits })
        val other = file("other.jpg", 500)
        a.send(b, other)
        b.agree("asked about the other one")
        until("that one is there") { b.saved.size == 3 }
        b.got(other)
        until("only the first is left") { a.waiting.size == 1 }
        // They've said yes to it before, so this time nobody is asked.
        b.saves = { true }
        a.on { far.person(b.myId)!!.again() }
        until("all there") { a.waiting.isEmpty() }
        files.forEach { b.got(it) }
        // Someone who's too full, and then isn't.
        b.room = { 1_000 }
        val big = file("big.mp4", 900_000)
        a.send(b, big)
        b.agree("asked about the big one")
        until("too full") { a.waiting.singleOrNull()?.stuck?.outcome == Outcome.NO_ROOM }
        b.room = { 1L shl 40 }
        a.on { far.person(b.myId)!!.again() }
        until("it's there") { a.waiting.isEmpty() }
        b.got(big)
    }

    @Test fun `the rest of a big file only needs room for the rest`() {
        val (a, b) = two()
        val movie = file("video.mp4", 30_000_000)
        val space = 2 * movie.size + 55_000_000
        b.room = { space - b.left().sumOf { it.length() } }
        net.delay = { 25 }
        a.send(b, movie)
        b.agree()
        until("most of it", 60) { (b.progress?.doneBytes ?: 0) > 20_000_000 }
        net.cut()
        until("there", 60) { a.waiting.isEmpty() }
        b.got(movie)
    }

    @Test fun `something for the one who's just sending goes when that's done`() {
        val (a, b) = two()
        net.delay = { 40 }
        a.send(b, file("big.mp4", 10_000_000))
        b.agree()
        until("halfway") { (b.progress?.doneBytes ?: 0) > 3_000_000 }
        val back = file("back.jpg", 100_000)
        b.send(a, back)
        until("the other way", 60) { a.ask != null }
        a.answer(true)
        until("there") { a.saved.size == 1 && b.waiting.isEmpty() }
        a.got(back)
    }

    @Test fun `files with the same name and size don't get mixed up`() {
        val (a, b) = two()
        net.delay = { c -> if (c % 3 == 0) 120 else 15 }
        val files = List(5) { file("save.dat", 700_000) }
        a.send(b, *files.toTypedArray())
        b.agree()
        until("some") { b.saved.size >= 1 }
        net.cut()
        until("all there", 60) { a.waiting.isEmpty() }
        assertEquals(5, b.saved.size)
        files.forEach { f -> assertEquals(1, b.saved.count { it.second.contentEquals(f.ref as ByteArray) }) }
    }

    @Test fun `files on a drive that's missing for a while are kept`() {
        val dir = tmp.newFolder()
        val (a, b) = waiting(dir)
        val f = file("holiday.mp4", 200_000)
        a.send(b, f)
        until("written down") { dir.all().isNotEmpty() }
        a.on { far.written() }
        known.away = true
        val c = a.again(dir)
        until("still there") { c.waiting.singleOrNull()?.files?.size == 1 }
        b.on { far.open() }
        b.agree()
        until("said") { c.waiting.singleOrNull()?.stuck?.unread == 1 }
        c.on { far.written() }
        assertTrue("kept for next time", dir.all().isNotEmpty())
        known.away = false
        c.on { far.person(b.myId)!!.again() }
        until("there") { c.waiting.isEmpty() }
        b.got(f)
    }

    @Test fun `the same question after a dropped connection is known to be the same`() {
        val (a, b) = two()
        a.send(b, file("1.jpg", 1000))
        until("asked") { b.ask != null }
        assertFalse(b.ask!!.again)
        net.cut()
        until("asked again") { b.asks.get() == 2 && b.ask != null }
        assertTrue(b.ask!!.again)
        b.answer(true)
        until("sent") { a.waiting.isEmpty() }
        a.send(b, file("2.jpg", 1000))
        until("a new one") { b.ask != null }
        assertFalse(b.ask!!.again)
    }

    @Test fun `closed between saving and saying so, it doesn't come twice`() {
        val (a, b) = two()
        val f = file("song.flac", 400_000)
        b.onSave = { net.cut() }
        a.send(b, f)
        b.agree()
        until("saved") { b.saved.size == 1 }
        b.on { far.close() }
        val again = FarPhone(b.myId, "Mum", b.dir, net.Side()).also { phones += it }
        again.secrets += b.secrets
        again.on { far.set(listOf(a.myId)); far.open() }
        until("connected or over", 30) { again.ask != null || a.waiting.isEmpty() }
        again.answer(true)
        until("over") { a.waiting.isEmpty() }
        assertEquals(0, again.saved.size)
    }

    @Test fun `both stop at the same moment, over and over`() {
        val (a, b) = two()
        net.delay = { 10 }
        repeat(12) { n ->
            a.send(b, file("$n.mp4", 3_000_000), file("$n.txt", 5))
            b.agree("asked $n")
            Thread.sleep(Random.nextLong(0, 400))
            listOf({ a.on { far.everyone.first().cancel() } }, { b.on { far.everyone.first().link.session?.cancel() } }).map { kotlin.concurrent.thread { it() } }.forEach { it.join() }
            until("both free $n") { !a.on { far.busy } && !b.on { far.busy } && a.waiting.isEmpty() && b.ask == null }
        }
        net.delay = { 0 }
        val last = file("last.jpg", 500_000)
        a.send(b, last)
        b.agree()
        until("there") { a.waiting.isEmpty() }
        b.got(last)
        until("nothing left") { b.left().isEmpty() }
    }
}

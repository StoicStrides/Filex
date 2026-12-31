package app.filex

import app.filex.core.Disk
import app.filex.core.Door
import app.filex.core.Hub
import app.filex.core.Link
import app.filex.core.LinkState
import app.filex.core.Msg
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Peers
import app.filex.core.Progress
import app.filex.core.Stage
import app.filex.core.Streams
import app.filex.core.There
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.random.Random

/** Two computers on two networks at once, for example with a cable and with Wi-Fi, turn up twice. */
class HubTest {
    @get:Rule val tmp = TemporaryFolder()
    private val all = ArrayList<Pc>()
    @After fun stop() = all.forEach { it.on { hub.stop() } }

    private inner class Pc(id: Char, quietMs: Long) : Peers, Door {
        private val exec = Executors.newSingleThreadExecutor()
        fun <R> on(f: Pc.() -> R): R = exec.submit(Callable { f() }).get()
        override val myId = id.toString().repeat(16)
        override val myName = "PC $id"
        override val hasPeers = true
        override fun secret(id: String) = ByteArray(32) { 5 }
        override fun name(id: String): String? = null
        override fun remember(id: String, secret: ByteArray) = Unit
        override fun rename(id: String, name: String) = Unit
        override val last: InetAddress = InetAddress.getLoopbackAddress()
        override fun search() = Unit
        override fun rest() = Unit
        override fun avoid(who: InetAddress, ms: Long) = Unit
        override fun forgive() = Unit
        val saved = ConcurrentHashMap<String, ByteArray>()
        /** How long it takes to read a piece, in milliseconds. */
        @Volatile var pause = 0L
        @Volatile var progress: Progress? = null
        @Volatile var unsent: List<OutFile>? = null
        /** How long it takes to put a file in its place, and how often that was done. */
        @Volatile var slowSave = 0L
        val saves = java.util.concurrent.atomic.AtomicInteger()
        /** What's there already is left out, and it takes a while to find that out. */
        @Volatile var skips = false
        val hub: Hub = Hub(
            this, this, { exec.execute(it) }, { System.nanoTime() / 1_000_000 },
            disk = {
                object : Disk {
                    override val inbox = tmp.newFolder()
                    override val room = 10_000_000_000L
                    override fun open(ref: Any) = object : java.io.ByteArrayInputStream(ref as ByteArray) {
                        override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, len).also { Thread.sleep(pause) }
                    }
                    override val skips get() = this@Pc.skips
                    override fun there(files: List<Msg.Meta>, first: Boolean) = files.map { f -> saved[f.name]?.let { listOf(There(1) { open(it) }) }.orEmpty() }
                    override fun save(file: File, meta: Msg.Meta): Boolean { Thread.sleep(slowSave); saves.incrementAndGet(); saved[meta.name] = file.readBytes(); return true }
                }
            },
            free = { true },
            events = {
                object : Link.Events {
                    override fun onLink(state: LinkState) = Unit
                    override fun onBump() = Unit
                    override fun onProgress(progress: Progress) { this@Pc.progress = progress }
                    override fun onUnsent(unsent: List<OutFile>) { this@Pc.unsent = unsent }
                    override fun onPeerStage(stage: Stage?) = Unit
                    override fun onPeerPreview(index: Int, image: ByteArray) = Unit
                    override fun onPeerDrag(position: Float) = Unit
                }
            },
            quietMs = quietMs,
        ).also { it.start(); all += this }
        val ready get() = on { hub.ready.size }
    }

    private inner class Way {
        /** Nothing gets through any more, and nobody notices. */
        @Volatile var dead = false
        @Volatile var slow = 0L
        private fun end(s: Socket) = Streams(object : FilterInputStream(s.getInputStream() as InputStream) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (slow > 0 && len > 10_000) Thread.sleep(slow)
                return super.read(b, off, len).also { while (dead) Thread.sleep(20) }
            }
        }, s.getOutputStream(), s::close)
        fun connect(from: Pc, to: Pc) = apply {
            val (x, y) = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { s -> Socket(s.inetAddress, s.localPort).let { it to s.accept() } }
            to.on { hub.attach(end(y), false, computer = true) }
            from.on { hub.attach(end(x), true, computer = true) }
        }
    }

    @Test fun `a file that was saved, or still is being saved, doesn't come twice over another connection`() {
        for (slow in listOf(1_000L, 12_000L)) {
            val (a, b) = Pc('a', 2_000) to Pc('b', 2_000)
            val old = Way().connect(a, b)
            until("connected") { a.ready == 1 && b.ready == 1 }
            b.slowSave = slow
            val f = OutFile(ByteArray(300_000) { it.toByte() }, "film.mkv", "", 300_000)
            // The answer never gets there.
            a.on { assertTrue(hub.ready.single().link.session!!.send(listOf(f))) }
            until("all there") { b.progress?.doneBytes == 300_000L }
            old.dead = true
            until("noticed", 20) { a.unsent != null && a.ready == 0 }
            Way().connect(a, b)
            until("back", 20) { a.ready == 1 && b.ready == 1 }
            if (slow == 1_000L) until("saved") { b.saves.get() == 1 } else assertEquals("still being saved", 0, b.saves.get())
            val rest = a.unsent!!
            assertEquals("it can't know", 1, rest.size)
            a.progress = null
            a.on { assertTrue(hub.ready.single().link.session!!.send(rest)) }
            until("sent", 30) { a.progress?.outcome == app.filex.core.Outcome.DONE }
            Thread.sleep(300)
            assertEquals("with $slow ms", 1, b.saves.get())
            assertArrayEquals(f.ref as ByteArray, b.saved["film.mkv"])
        }
    }

    @Test fun `files on their way aren't cut off when the same computer turns up twice`() {
        for (old in listOf(true, false)) for (new in listOf(true, false)) for (sends in listOf(true, false)) {
            val what = "first made by a: $old, then by a: $new, a sends: $sends"
            val a = Pc('a', 5_000)
            val b = Pc('b', 5_000)
            val way = Way().connect(if (old) a else b, if (old) b else a)
            until("connected, $what") { a.ready == 1 && b.ready == 1 }
            way.slow = 10
            val (from, to) = if (sends) a to b else b to a
            val film = Random.nextBytes(12_000_000)
            from.on { assertTrue(hub.ready.single().link.session!!.send(listOf(OutFile(film, "film.mkv", "video/x-matroska", film.size.toLong())))) }
            until("on its way, $what") { (to.progress?.doneBytes ?: 0) > 1_000_000 }
            Way().connect(if (new) a else b, if (new) b else a)
            until("over, $what") { from.progress?.finished == true && to.progress?.finished == true }
            assertEquals(what, listOf(Outcome.DONE, Outcome.DONE), listOf(from.progress?.outcome, to.progress?.outcome))
            assertArrayEquals(what, film, to.saved["film.mkv"])
            assertEquals("one is left, $what", listOf(1, 1), listOf(a.ready, b.ready))
        }
    }

    @Test fun `finding out what's there already isn't cut off by that either`() {
        for (old in listOf(true, false)) for (new in listOf(true, false)) for (sends in listOf(true, false)) for (stops in listOf(false, true)) {
            val what = "first made by a: $old, then by a: $new, a sends: $sends, stops: $stops"
            val a = Pc('a', 5_000)
            val b = Pc('b', 5_000)
            val film = Random.nextBytes(3_000_000)
            for (p in listOf(a, b)) { p.skips = true; p.pause = 20; p.saved["film.mkv"] = film }
            Way().connect(if (old) a else b, if (old) b else a)
            until("connected, $what") { a.ready == 1 && b.ready == 1 }
            Thread.sleep(200)
            val (from, to) = if (sends) a to b else b to a
            from.on { assertTrue(hub.ready.single().link.session!!.send(listOf(OutFile(film, "film.mkv", "video/x-matroska", film.size.toLong())))) }
            until("checking, $what") { from.progress?.checking == true }
            Thread.sleep(200)
            if (stops) from.on { hub.ready.single().link.session!!.cancel() }
            Thread.sleep(100)
            Way().connect(if (new) a else b, if (new) b else a)
            if (stops) Thread.sleep(300) else {
                until("over, $what") { from.progress?.finished == true }
                assertEquals(what, listOf(Outcome.DONE, 0, 1), from.progress!!.run { listOf(outcome, count, already) })
            }
            until("one is left, $what") { a.ready == 1 && b.ready == 1 }
        }
    }

    @Test fun `a connection that died with files on their way makes room for the next one`() {
        val a = Pc('a', 3_000)
        val b = Pc('b', 3_000)
        val way = Way().connect(a, b)
        until("connected") { a.ready == 1 && b.ready == 1 }
        way.slow = 10
        val film = Random.nextBytes(12_000_000)
        a.on { hub.ready.single().link.session!!.send(listOf(OutFile(film, "film.mkv", "video/x-matroska", film.size.toLong()))) }
        until("on its way") { (b.progress?.doneBytes ?: 0) > 1_000_000 }
        way.dead = true
        val next = generateSequence { Way().connect(b, a).also { Thread.sleep(700) } }.take(12).firstOrNull { a.ready == 1 && b.ready == 1 && a.progress?.outcome == Outcome.LOST }
        assertTrue("the new one takes over", next != null)
        a.on { assertTrue(hub.ready.single().link.session!!.send(listOf(OutFile(film, "again.mkv", "video/x-matroska", film.size.toLong())))) }
        until("there after all") { b.saved.containsKey("again.mkv") }
    }

    @Test fun `a big file takes several ways to a computer, in both directions, and any of them can break`() {
        val a = Pc('a', 5_000)
        val b = Pc('b', 5_000)
        val sockets = CopyOnWriteArrayList<Socket>()
        val door = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
        fun streams(s: Socket) = Streams(s.getInputStream(), s.getOutputStream(), s::close)
        thread(isDaemon = true) {
            runCatching {
                while (true) door.accept().let { s -> Link.sort(streams(s)) { lane, st -> b.on { if (lane != null) hub.lane(lane, st) else hub.attach(st, false, computer = true) } } }
            }
        }
        fun dial() = streams(Socket(door.inetAddress, door.localPort).also(sockets::add))
        a.on { hub.attach(dial().also { it.again = ::dial }, true, computer = true) }
        until("connected") { a.ready == 1 && b.ready == 1 }
        for ((from, to) in listOf(a to b, b to a)) {
            from.pause = 10
            val film = Random.nextBytes(20_000_000)
            from.on { assertTrue(hub.ready.single().link.session!!.send(listOf(OutFile(film, "film.mkv", "video/x-matroska", film.size.toLong())))) }
            until("several") { sockets.size >= 4 }
            sockets.drop(1).random().close()
            until("over", 30) { from.progress?.finished == true && to.progress?.finished == true }
            assertEquals(Outcome.DONE, from.progress?.outcome)
            assertArrayEquals(film, to.saved["film.mkv"])
        }
        assertEquals("one connection, as far as anyone can see", listOf(1, 1), listOf(a.ready, b.ready))
        // Whoever doesn't know the number that was agreed on gets nowhere.
        val stranger = Socket(door.inetAddress, door.localPort)
        stranger.getOutputStream().write(Link.LANE_MAGIC + ByteArray(16) { 7 })
        stranger.soTimeout = 5_000
        assertEquals(-1, stranger.getInputStream().read())
        door.close()
    }
}

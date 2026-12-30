package app.filex

import app.filex.core.Disk
import app.filex.core.Handshake
import app.filex.core.Invite
import app.filex.core.Keys
import app.filex.core.Link
import app.filex.core.LinkState
import app.filex.core.Msg
import app.filex.core.Outcome
import app.filex.core.OutFile
import app.filex.core.Peers
import app.filex.core.Pipe
import app.filex.core.Progress
import app.filex.core.Radio
import app.filex.core.Stage
import app.filex.core.Streams
import app.filex.core.Wifi
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

/** Two complete Filexes, with real encryption, files and sockets. Only the antennas are pretend. */
class LinkTest {
    @get:Rule val tmp = TemporaryFolder()
    private val loop = InetAddress.getLoopbackAddress()
    private val phones = ArrayList<Phone>()
    private var hold = 12_000L

    @After fun stop() = phones.forEach { it.on { link.stop() } }

    private fun Socket.streams() = Streams(getInputStream(), getOutputStream(), ::close)
    private fun sockets(): Pair<Socket, Socket> = ServerSocket(0, 1, loop).use { s ->
        val a = Socket(loop, s.localPort)
        a to s.accept()
    }

    /** Joins two phones once both are searching. */
    private inner class Air {
        private val waiting = ArrayList<Phone>()
        val sockets = CopyOnWriteArrayList<Socket>()
        /** How much has gone over Bluetooth. */
        val bytes = AtomicLong()
        private fun counted(s: Streams) = Streams(s.input, object : java.io.FilterOutputStream(s.output) {
            override fun write(b: ByteArray, off: Int, len: Int) { bytes.addAndGet(len.toLong()); out.write(b, off, len) }
        }, s.close)
        @Synchronized fun search(p: Phone) {
            if (p !in waiting) waiting += p
            if (waiting.size < 2) return
            val (a, b) = waiting.sortedBy { it.myId }
            waiting.clear()
            val (x, y) = sockets()
            sockets += listOf(x, y)
            a.main { a.link.attach(counted(x.streams()), true) }
            b.main { b.link.attach(counted(y.streams()), false) }
        }
        @Synchronized fun rest(p: Phone) { waiting -= p }
    }

    private inner class Phone(val air: Air, override val myId: String, override val myName: String) :
        Peers, Disk, Radio, Wifi, Link.Events {
        private val exec = Executors.newSingleThreadExecutor()
        val main: (() -> Unit) -> Unit = { exec.execute(it) }
        fun <R> on(f: Phone.() -> R): R = exec.submit(Callable { f() }).get()

        val secrets = ConcurrentHashMap<String, ByteArray>()
        val names = ConcurrentHashMap<String, String>()
        override val hasPeers get() = secrets.isNotEmpty()
        override fun secret(id: String) = secrets[id]
        override fun name(id: String) = names[id]
        override fun remember(id: String, secret: ByteArray) { secrets[id] = secret }
        override fun rename(id: String, name: String) { names[id] = name }

        override val inbox = tmp.newFolder()
        override var room = 10_000_000_000L
        @Volatile var stage: Stage? = null
        val previews = ConcurrentHashMap<Int, ByteArray>()
        @Volatile var drag = 0f
        @Volatile var unsent: List<OutFile>? = null
        override fun onUnsent(unsent: List<OutFile>) { this.unsent = unsent }
        override fun onPeerStage(stage: Stage?) { this.stage = stage }
        override fun onPeerPreview(index: Int, image: ByteArray) { previews[index] = image }
        override fun onPeerDrag(position: Float) { drag = position }
        val saved = ConcurrentHashMap<String, ByteArray>()
        @Volatile var slowReading = false
        override fun open(ref: Any) = (ref as? ByteArray)?.let {
            object : java.io.ByteArrayInputStream(it) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (slowReading) Thread.sleep(5)
                    return super.read(b, off, len)
                }
            }
        }
        /** How many files have been saved, and how long 64 KB take, as Android copies them to where they belong. */
        val saves = AtomicInteger()
        @Volatile var slowSave = 0L
        override fun save(file: File, meta: Msg.Meta): Boolean {
            val all = java.io.ByteArrayOutputStream()
            val ok = runCatching {
                file.inputStream().use { i ->
                    val b = ByteArray(1 shl 16)
                    while (true) {
                        val n = i.read(b)
                        if (n < 0) break
                        all.write(b, 0, n)
                        if (slowSave > 0) Thread.sleep(slowSave)
                    }
                }
            }.isSuccess
            if (!ok || all.size().toLong() != meta.size) return false
            saved[meta.name] = all.toByteArray()
            saves.incrementAndGet()
            return true
        }

        override fun search() = air.search(this)
        override fun rest() = air.rest(this)
        override fun avoidLast(ms: Long) = Unit

        @Volatile var wifiWorks = true
        /** For the 6 GHz band: whether this phone says that it can, and whether that's true. */
        override var wide = false
        @Volatile var wideWorks = true
        val hostedWide = AtomicInteger()
        val joinedWide = AtomicInteger()
        override fun hostWide(onOpen: (String, String, Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit) {
            hostedWide.incrementAndGet()
            if (wideWorks) host(true, onOpen, onJoined, onFail) else onFail()
        }
        /** How long Android takes to open a network. */
        @Volatile var wifiDelay = 0L
        val hosted = AtomicInteger()
        private var server: ServerSocket? = null
        val wifiSockets = CopyOnWriteArrayList<Socket>()
        override fun host(quick: Boolean, onOpen: (String, String, Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit) {
            hosted.incrementAndGet()
            if (!wifiWorks) return onFail()
            val s = ServerSocket(0, 1, loop).also { server = it }
            thread(isDaemon = true) {
                Thread.sleep(wifiDelay)
                main { if (server === s) onOpen("DIRECT-fx", "password", s.localPort) }
                runCatching { s.accept() }.onSuccess { c -> wifiSockets += c; main { onJoined(c.streams()) } }
                runCatching {
                    while (true) s.accept().let { c -> extras += c; Link.sort(c.streams()) { lane, sorted -> onLane(lane!!, sorted) } }
                }
            }
        }
        /** More connections beside the one over Wi-Fi. */
        val extras = CopyOnWriteArrayList<Socket>()
        private var onLane: (String, Streams) -> Unit = { _, _ -> }
        override fun lanes(on: (id: String, Streams) -> Unit) { onLane = on }
        override fun join(invite: Invite, onJoined: (Streams) -> Unit, onFail: () -> Unit) {
            if (invite.wide) joinedWide.incrementAndGet()
            if (!wifiWorks || invite.wide && !wideWorks) return onFail()
            thread(isDaemon = true) {
                runCatching { Socket(loop, invite.port) }
                    .onSuccess { c -> wifiSockets += c; main { onJoined(c.streams().also { it.again = { Socket(loop, invite.port).also(extras::add).streams() } }) } }
                    .onFailure { main(onFail) }
            }
        }
        override fun close() { server?.close(); server = null; extras.forEach { runCatching { it.close() } } }

        @Volatile var state: LinkState = LinkState.Off
        @Volatile var progress: Progress? = null
        val bumps = AtomicInteger()
        @Volatile var queue: List<OutFile> = emptyList()
        override fun onLink(state: LinkState) { this.state = state }
        override fun onProgress(progress: Progress) { this.progress = progress }
        override fun onBump() {
            bumps.incrementAndGet()
            if (queue.isNotEmpty()) link.session!!.send(queue)
        }

        val skew = Random.nextLong(1_000_000)
        fun now() = System.nanoTime() / 1_000_000 + skew
        val link = Link(this, this, this, this, main, ::now, this, quietMs = 3_000, holdMs = hold)
        init { phones += this }
        fun bump() = on { link.session!!.onLocalBump(now()) }
    }

    private fun until(what: String, seconds: Int = 15, f: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!f()) {
            if (System.nanoTime() > end) throw AssertionError("never happened: $what. " + phones.map { "${it.state} ${it.progress}" })
            Thread.sleep(10)
        }
    }

    private fun two() = Air().let { Phone(it, "a".repeat(16), "Oppo") to Phone(it, "b".repeat(16), "Samsung") }
    private fun Phone.ready(fast: Boolean) = (state as? LinkState.Ready)?.fast == fast

    private fun paired(fast: Boolean = true, setUp: Phone.() -> Unit = {}): Pair<Phone, Phone> {
        val (a, b) = two()
        listOf(a, b).forEach { it.setUp(); it.on { link.start() } }
        until("codes") { a.state is LinkState.Code && b.state is LinkState.Code }
        assertEquals((a.state as LinkState.Code).code, (b.state as LinkState.Code).code)
        a.on { link.answerCode(true) }
        Thread.sleep(100)
        assertTrue("one yes isn't enough", b.state is LinkState.Code && b.secrets.isEmpty())
        b.on { link.answerCode(true) }
        until("ready") { a.ready(fast) && b.ready(fast) }
        return a to b
    }

    private fun file(name: String, size: Int) = Random.nextBytes(size).let { OutFile(it, name, "image/jpeg", size.toLong()) }

    @Test fun `pair, bump, and the exact files arrive over Wi-Fi`() {
        val (a, b) = paired()
        until("names") { a.state == LinkState.Ready("Samsung", true) && b.state == LinkState.Ready("Oppo", true) }
        val files = listOf(file("big.mp4", 30_000_000), file("empty.txt", 0), file("small.jpg", 700))
        a.queue = files
        Thread.sleep(300) // clocks
        a.bump(); b.bump()
        until("sent") { a.progress?.finished == true && b.progress?.finished == true }
        assertEquals(3, a.progress!!.doneFiles)
        assertEquals(3, b.progress!!.doneFiles)
        assertEquals(30_000_700L, b.progress!!.doneBytes)
        files.forEach { assertArrayEquals(it.name, it.ref as ByteArray, b.saved[it.name]) }
        assertEquals(1, a.bumps.get())
        assertEquals(1, b.bumps.get())
        assertEquals("nothing left behind", 0, b.inbox.list()!!.size)
    }

    @Test fun `without Wi-Fi, both phones have tried and Bluetooth carries the files`() {
        val (a, b) = paired(fast = false) { wifiWorks = false }
        until("both tried") { a.hosted.get() == 2 && b.hosted.get() == 2 }
        val f = file("photo.jpg", 200_000)
        b.on { assertTrue(link.session!!.send(listOf(f))) }
        until("sent") { b.progress?.finished == true }
        assertArrayEquals(f.ref as ByteArray, a.saved["photo.jpg"])
        // Wi-Fi gets turned on afterwards.
        listOf(a, b).forEach { it.wifiWorks = true }
        a.on { link.retryWifi() }
        until("fast") { a.ready(true) && b.ready(true) }
    }

    @Test fun `files wait for Wi-Fi that is on its way, rather than starting on Bluetooth`() {
        val (a, b) = paired(false) { wifiDelay = 2_500 }
        val before = a.air.bytes.get()
        val movie = Random.nextBytes(20_000_000)
        a.on { link.session!!.send(listOf(OutFile(movie, "a.mp4", "video/mp4", movie.size.toLong()))) }
        until("sent") { a.progress?.outcome == Outcome.DONE }
        assertArrayEquals(movie, b.saved["a.mp4"])
        assertTrue("Bluetooth carried ${a.air.bytes.get() - before}", a.air.bytes.get() - before < 100_000)
        assertTrue(a.ready(true) && b.ready(true))
    }

    @Test fun `a file that had to start on Bluetooth moves to Wi-Fi halfway`() {
        hold = 200
        val (a, b) = paired(false) { wifiDelay = 2_500; slowReading = true }
        for ((from, to) in listOf(a to b)) {
            val before = from.air.bytes.get()
            val movie = Random.nextBytes(20_000_000)
            from.on { link.session!!.send(listOf(OutFile(movie, "a.mp4", "video/mp4", movie.size.toLong()), file("b.jpg", 900_000))) }
            until("sent", 25) { from.progress?.finished == true && to.progress?.finished == true }
            assertEquals(Outcome.DONE, from.progress!!.outcome)
            assertArrayEquals(movie, to.saved["a.mp4"])
            assertEquals(900_000, to.saved["b.jpg"]!!.size)
            val slow = from.air.bytes.get() - before
            assertTrue("Bluetooth carried $slow", slow in 200_000..8_000_000)
        }
        // Bumps still work afterwards.
        Thread.sleep(500)
        a.bump(); b.bump()
        until("bump") { a.bumps.get() == 1 && b.bumps.get() == 1 }
    }

    /** What a phone with an earlier version says it can do: nothing. */
    private fun Phone.forgetWhatTheOtherCan() {
        val conn = Link::class.java.getDeclaredField("conn").apply { isAccessible = true }.get(link)!!
        conn.javaClass.getDeclaredField("canFollow").apply { isAccessible = true }.setBoolean(conn, false)
    }

    @Test fun `with an earlier version on the other phone, the next file moves to Wi-Fi`() {
        hold = 200
        val (a, b) = paired(false) { wifiDelay = 2_000; slowReading = true }
        Thread.sleep(300)
        a.on { forgetWhatTheOtherCan() }
        val before = a.air.bytes.get()
        val files = listOf(file("1.jpg", 3_000_000), file("2.jpg", 9_000_000), file("3.jpg", 9_000_000))
        a.on { link.session!!.send(files) }
        until("sent", 25) { a.progress?.finished == true && b.progress?.finished == true }
        files.forEach { assertArrayEquals(it.ref as ByteArray, b.saved[it.name]) }
        val slow = a.air.bytes.get() - before
        assertTrue("Bluetooth carried $slow", slow in 3_000_000..4_000_000)
    }

    @Test fun `Wi-Fi that comes back during a long transfer over Bluetooth is used`() {
        hold = 200
        val (a, b) = paired(false) { wifiWorks = false; slowReading = true }
        until("both tried") { a.hosted.get() == 2 && b.hosted.get() == 2 }
        val f = file("long.mov", 60_000_000)
        a.on { link.session!!.send(listOf(f)) }
        listOf(a, b).forEach { it.wifiWorks = true }
        until("sent", 45) { a.progress?.finished == true }
        assertArrayEquals(f.ref as ByteArray, b.saved["long.mov"])
        assertTrue(a.ready(true) && b.ready(true))
    }

    @Test fun `losing Bluetooth while files move to Wi-Fi never leaves a phone hanging`() {
        hold = 100
        var arrived = 0
        for (round in 0 until 10) {
            val (a, b) = paired(false) { wifiDelay = 700; slowReading = true }
            val f = file("a.mp4", 6_000_000)
            a.on { link.session!!.send(listOf(f, file("b.jpg", 700_000))) }
            until("Wi-Fi") { a.ready(true) || b.ready(true) }
            Thread.sleep(round * 12L)
            a.air.sockets.toList().forEach { it.close() }
            until("both know how it ended, round $round", 20) { a.progress?.finished == true && b.progress?.finished == true }
            if (a.progress!!.outcome == Outcome.DONE) {
                arrived++
                assertArrayEquals(f.ref as ByteArray, b.saved["a.mp4"])
            } else {
                assertEquals(Outcome.LOST, a.progress!!.outcome)
                assertTrue(a.unsent!!.isNotEmpty())
            }
            listOf(a, b).forEach { it.on { link.stop() } }
            phones.clear()
        }
        println("arrived in $arrived of 10 rounds")
    }

    @Test fun `files can be cancelled while they wait for Wi-Fi`() {
        val (a, b) = paired(false) { wifiDelay = 3_000 }
        a.on { link.session!!.send(listOf(file("a.mp4", 5_000_000))) }
        until("asked") { b.progress != null }
        Thread.sleep(300)
        a.on { link.session!!.cancel() }
        until("cancelled", 2) { a.progress!!.outcome == Outcome.CANCELLED && b.progress!!.outcome == Outcome.CANCELLED }
        until("fast") { a.ready(true) && b.ready(true) }
        a.on { assertTrue(link.session!!.send(listOf(file("b.mp4", 5_000_000)))) }
        until("sent") { b.saved["b.mp4"]?.size == 5_000_000 && a.progress!!.outcome == Outcome.DONE }
        assertEquals(setOf("b.mp4"), b.saved.keys.toSet())
    }

    @Test fun `if only one phone can open a network, that one does`() {
        val (a, b) = paired { }
        assertTrue(a.hosted.get() == 1 && b.hosted.get() == 0)
        a.on { link.stop() }; b.on { link.stop() }
        val (c, d) = two().let { (c, d) -> c to d }
        c.secrets[d.myId] = ByteArray(32); d.secrets[c.myId] = ByteArray(32)
        val broken = object : Wifi by c {
            override fun host(quick: Boolean, onOpen: (String, String, Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit) = onFail()
        }
        val link = Link(c, c, object : Radio {
            override fun search() = Unit
            override fun rest() = Unit
            override fun avoidLast(ms: Long) = Unit
        }, broken, c.main, c::now, c)
        val (x, y) = sockets()
        d.on { this.link.start() }
        c.on { link.start(); link.attach(x.streams(), true) }
        d.on { this.link.attach(y.streams(), false) }
        until("ready") { c.ready(true) && d.ready(true) }
        assertEquals(1, d.hosted.get())
        c.on { link.stop() }
    }

    @Test fun `losing the connection halfway is reported, and the phones find each other again`() {
        val (a, b) = paired()
        a.slowReading = true
        a.on { link.session!!.send(listOf(file("big.mp4", 60_000_000))) }
        until("moving") { (b.progress?.doneBytes ?: 0) > 1_000_000 }
        (a.air.sockets + a.wifiSockets + b.wifiSockets).forEach { it.close() }
        until("failed") { a.progress!!.outcome == Outcome.LOST && b.progress!!.outcome == Outcome.LOST }
        assertEquals(1, a.unsent!!.size)
        assertTrue(b.saved.isEmpty())
        until("back without a code") { a.ready(true) && b.ready(true) }
        until("clean") { b.inbox.list()!!.isEmpty() }
        a.slowReading = false
        val f = file("again.jpg", 5_000)
        a.on { link.session!!.send(listOf(f)) }
        until("sent") { b.saved.containsKey("again.jpg") && a.progress!!.doneFiles == 1 }
    }

    @Test fun `losing only Wi-Fi keeps the phones connected and brings it back`() {
        val (a, b) = paired()
        a.wifiSockets.forEach { it.close() }
        until("second network") { a.hosted.get() == 2 && a.ready(true) && b.ready(true) }
        assertEquals(2, a.air.sockets.size)
    }

    @Test fun `the other phone sees the previews and follows the swipe`() {
        val (a, b) = paired()
        val stage = Stage(7, 9_000, listOf(Stage.Item("a.jpg", "image/jpeg"), Stage.Item("b.flac", "audio/flac")), listOf(-1, 2, 3, 4))
        val image = Random.nextBytes(30_000)
        a.on { link.stage(stage); link.preview(1, image); link.drag(300f); link.drag(-42.5f) }
        until("swipe") { b.drag == -42.5f }
        assertEquals(stage, b.stage)
        assertArrayEquals(image, b.previews[1])
        a.on { link.stage(null) }
        until("gone") { b.stage == null }
    }

    @Test fun `cancelling a big file stops both phones quickly and leaves nothing behind`() {
        for (receiver in listOf(true, false)) {
            val (a, b) = paired()
            a.slowReading = true
            a.on { link.session!!.send(listOf(file("big.mp4", 80_000_000), file("next.jpg", 9))) }
            until("moving") { (b.progress?.doneBytes ?: 0) > 1_000_000 }
            (if (receiver) b else a).on { link.session!!.cancel() }
            until("cancelled", 2) { a.progress!!.outcome == Outcome.CANCELLED && b.progress!!.outcome == Outcome.CANCELLED }
            assertEquals(2, a.unsent!!.size)
            until("clean", 3) { b.inbox.list()!!.isEmpty() }
            assertTrue(a.ready(true) && b.ready(true))
            a.slowReading = false
            val f = file("after.jpg", 70_000)
            a.on { assertTrue(link.session!!.send(listOf(f))) }
            until("sent") { b.progress!!.outcome == Outcome.DONE && a.progress!!.outcome == Outcome.DONE }
            assertEquals(setOf("after.jpg"), b.saved.keys.toSet())
            listOf(a, b).forEach { it.on { link.stop() } }
            phones.clear()
        }
    }

    @Test fun `a file that can't be read fails alone`() {
        val (a, b) = paired()
        a.on { link.session!!.send(listOf(OutFile("gone", "gone.jpg", "image/jpeg", 5), file("ok.jpg", 50))) }
        until("finished") { a.progress?.finished == true && b.progress?.finished == true }
        assertEquals(1 to 1, a.progress!!.doneFiles to a.progress!!.failedFiles)
        assertEquals(1 to 1, b.progress!!.doneFiles to b.progress!!.failedFiles)
        assertEquals(setOf("ok.jpg"), b.saved.keys.toSet())
    }

    @Test fun `a stranger with Filex is turned away without a question`() {
        val (a, b) = two()
        a.secrets["c".repeat(16)] = ByteArray(32)
        var asked = false
        listOf(a, b).forEach { it.on { link.start() } }
        repeat(100) { Thread.sleep(10); if (a.state is LinkState.Code) asked = true }
        assertFalse(asked)
        assertFalse(a.state is LinkState.Ready || b.state is LinkState.Ready)
    }

    @Test fun `pretending to be a paired phone needs the code again`() {
        val (a, b) = two()
        a.secrets[b.myId] = ByteArray(32) { 1 }
        b.secrets[a.myId] = ByteArray(32) { 2 }
        listOf(a, b).forEach { it.on { link.start() } }
        until("codes") { a.state is LinkState.Code && b.state is LinkState.Code }
    }

    // --- Encryption ------------------------------------------------------------------------

    private fun handshake(a: Streams, b: Streams): Pair<Keys, Keys> {
        val pool = Executors.newFixedThreadPool(2)
        val x = pool.submit(Callable { Handshake.run(a.input, a.output, true) })
        val y = pool.submit(Callable { Handshake.run(b.input, b.output, false) })
        return x.get() to y.get()
    }

    @Test fun `someone relaying between the phones gives different codes`() {
        val (a1, a2) = sockets()
        val (b1, b2) = sockets()
        thread { runCatching { Handshake.run(a2.getInputStream(), a2.getOutputStream(), false) } }
        thread { runCatching { Handshake.run(b1.getInputStream(), b1.getOutputStream(), true) } }
        val pool = Executors.newFixedThreadPool(2)
        val x = pool.submit(Callable { Handshake.run(a1.getInputStream(), a1.getOutputStream(), true) }).get()
        val y = pool.submit(Callable { Handshake.run(b2.getInputStream(), b2.getOutputStream(), false) }).get()
        assertNotEquals(x.code, y.code)
        assertFalse(x.token.contentEquals(y.token))
    }

    @Test fun `nothing readable crosses the air, and a changed byte ends the connection`() {
        val (a, a2) = sockets()
        val (b2, b) = sockets()
        val seen = java.io.ByteArrayOutputStream()
        var spoil = false
        fun relay(from: Socket, to: Socket) = thread(isDaemon = true) {
            runCatching {
                val buf = ByteArray(4096)
                while (true) {
                    val n = from.getInputStream().read(buf)
                    if (n < 0) break
                    synchronized(seen) { seen.write(buf, 0, n) }
                    if (spoil) buf[n - 1] = (buf[n - 1] + 1).toByte()
                    to.getOutputStream().write(buf, 0, n)
                }
            }
        }
        relay(a2, b2); relay(b2, a2)
        val (ka, kb) = handshake(a.streams(), b.streams())
        assertEquals(ka.code, kb.code)
        val got = CopyOnWriteArrayList<String>()
        var closed = false
        val handler = object : Pipe.Handler {
            override fun onUp(pipe: Pipe) = Unit
            override fun onFrame(pipe: Pipe, type: Int, data: ByteBuffer) { got += String(ByteArray(data.remaining()).also(data::get)) }
            override fun onClosed(pipe: Pipe) { closed = true }
        }
        val quiet = object : Pipe.Handler {
            override fun onUp(pipe: Pipe) = Unit
            override fun onFrame(pipe: Pipe, type: Int, data: ByteBuffer) = Unit
            override fun onClosed(pipe: Pipe) = Unit
        }
        val pa = Pipe(a.streams(), ka, 1024, quiet).also { it.start() }
        Pipe(b.streams(), kb, 1024, handler).start()
        pa.write(2, "a very secret message".toByteArray())
        until("message") { got.isNotEmpty() }
        assertEquals("a very secret message", got[0])
        synchronized(seen) { assertFalse(String(seen.toByteArray(), Charsets.ISO_8859_1).contains("secret")) }
        spoil = true
        pa.write(2, "changed on the way".toByteArray())
        until("closed") { closed }
        assertEquals(1, got.size)
    }

    // --- What the audit of December 2026 found -----------------------------------------------

    private fun Phone.cut() = (air.sockets + phones.flatMap { it.wifiSockets }).forEach { it.close() }

    @Test fun `connected again while the last file is still being saved, both end up right`() {
        for (size in listOf(3_000_000, 2_000_000)) {
            val (a, b) = paired()
            b.slowSave = 50
            val one = file("one.mp4", 3_000_000)
            val two = file("two.mp4", size)
            a.on { link.session!!.send(listOf(one)) }
            until("all of it is there") { b.progress?.doneBytes == 3_000_000L }
            Thread.sleep(500)
            a.cut()
            until("noticed") { a.progress?.outcome == Outcome.LOST }
            until("back", 20) { a.ready(true) && b.ready(true) }
            a.on { assertTrue(link.session!!.send(listOf(two))) }
            until("over", 30) { a.progress?.finished == true && a.progress?.outcome != Outcome.LOST }
            assertEquals(0, a.progress!!.failedFiles)
            assertArrayEquals(one.ref as ByteArray, b.saved["one.mp4"])
            assertArrayEquals(two.ref as ByteArray, b.saved["two.mp4"])
        }
    }

    @Test fun `a file that was saved just before the connection dropped doesn't come twice`() {
        val (a, b) = paired()
        val f = file("song.flac", 300_000)
        b.slowSave = 100
        a.on { link.session!!.send(listOf(f)) }
        until("all there") { b.progress?.doneBytes == 300_000L }
        a.cut()
        until("noticed") { a.progress?.finished == true }
        until("saved all the same") { b.saves.get() == 1 }
        until("back", 20) { a.ready(true) && b.ready(true) }
        // What's left still counts as not sent on this side, so it's sent again.
        val rest = a.unsent!!
        assertEquals(listOf("song.flac"), rest.map { it.name })
        a.on { assertTrue(link.session!!.send(rest)) }
        until("sent") { a.progress?.outcome == Outcome.DONE }
        Thread.sleep(500)
        assertEquals(1, b.saves.get())
        assertEquals("nothing left behind", 0, b.inbox.list()!!.size)
    }

    @Test fun `a file that's still being saved when it's sent again doesn't come twice`() {
        val (a, b) = paired()
        val f = file("film.mkv", 300_000)
        // On a slow drive, with all of it here already.
        b.slowSave = 1_500
        a.on { link.session!!.send(listOf(f)) }
        until("all there") { b.progress?.doneBytes == 300_000L }
        a.cut()
        until("noticed") { a.progress?.finished == true }
        until("back", 20) { a.ready(true) && b.ready(true) }
        assertEquals("still being saved", 0, b.saves.get())
        a.on { assertTrue(link.session!!.send(a.unsent!!)) }
        until("sent", 40) { a.progress?.outcome == Outcome.DONE }
        Thread.sleep(500)
        assertEquals(1, b.saves.get())
        assertArrayEquals(f.ref as ByteArray, b.saved["film.mkv"])
        assertEquals("nothing left behind", 0, b.inbox.list()!!.size)
    }

    @Test fun `whatever goes wrong nearby, it ends, and what's called sent is there and right`() {
        hold = 1_500
        val mishaps = listOf<(Phone, Phone) -> Unit>(
            { a, _ -> a.air.sockets.forEach { it.close() } }, { a, b -> (a.wifiSockets + b.wifiSockets).forEach { it.close() } },
            { a, _ -> a.cut() }, { a, _ -> a.on { link.session?.cancel() } }, { _, b -> b.on { link.session?.cancel() } },
            { a, b -> listOf(a, b).map { p -> thread { p.on { link.session?.cancel() } } }.forEach { it.join() } },
        )
        for ((n, mishap) in (mishaps + mishaps).withIndex()) {
            val (a, b) = paired()
            a.slowReading = n % 2 == 0
            val files = List(4) { file("$n-$it", if (it == 2) 0 else Random.nextInt(1, 1_500_000)) }
            a.on { assertTrue(link.session!!.send(files)) }
            Thread.sleep(Random.nextLong(0, 200))
            mishap(a, b)
            var rest = files
            for (go in 1..8) {
                until("round $n ends, go $go") { a.progress?.finished == true }
                rest = a.unsent!!
                files.filter { f -> rest.none { it.ref === f.ref } }.forEach { assertArrayEquals("${it.name} was called sent", it.ref as ByteArray, b.saved[it.name]) }
                if (rest.isEmpty()) break
                until("ready", 20) { a.ready(true) && b.ready(true) }
                a.progress = null
                a.on { if (link.session?.send(rest) != true) a.progress = Progress(true, rest.size, 0, outcome = Outcome.LOST) }
            }
            assertTrue("everything got there", rest.isEmpty())
            assertEquals("and only once", files.size, b.saves.get())
            listOf(a, b).forEach { it.on { link.stop() } }
        }
    }

    @Test fun `big files go over several connections at once, and it doesn't matter when some of those break`() {
        val (a, b) = paired()
        val files = listOf(file("one.mkv", 16_000_000), file("empty.txt", 0), file("two.jpg", 3_000_001), file("small.jpg", 700), file("three.mkv", 6_000_000))
        listOf(a, b).forEach { it.slowReading = true }
        a.on { assertTrue(link.session!!.send(files)) }
        until("more connections") { a.extras.size + b.extras.size >= 8 }
        repeat(4) {
            Thread.sleep(50)
            (a.extras + b.extras).random().close()
        }
        until("all there", 40) { a.progress?.finished == true && a.on { !link.busy } && b.on { !link.busy } }
        // And back over what's left of them.
        val back = listOf(file("back.mkv", 9_000_000), file("back.jpg", 1_000_000))
        b.on { assertTrue(link.session!!.send(back)) }
        until("back again", 40) { back.all { a.saved[it.name] != null } }
        for (f in files) assertArrayEquals(f.name, f.ref as ByteArray, b.saved[f.name])
        for (f in back) assertArrayEquals(f.name, f.ref as ByteArray, a.saved[f.name])
        until("nobody waits for anything") { a.on { !link.busy } && b.on { !link.busy } }
        assertTrue("still connected", a.ready(true) && b.ready(true))
    }

    @Test fun `with several connections too, it always ends, and what's called sent is there and right`() {
        hold = 1_500
        val r = Random(System.nanoTime())
        repeat(12) { round ->
            val (a, b) = paired()
            val all = List(5) { file("$round-$it", if (it == 2) 900 else r.nextInt(1_000_000, 5_000_000)) }
            var todo = all
            for (turn in 0..8) {
                if (todo.isEmpty()) break
                until("connected, round $round", 25) { a.ready(true) && b.ready(true) }
                a.slowReading = turn < 4
                a.progress = null; a.unsent = null
                a.on { assertTrue(link.session!!.send(todo)) }
                if (turn < 4) {
                    Thread.sleep(r.nextLong(0, 260))
                    when (r.nextInt(5)) {
                        0 -> (a.wifiSockets + b.wifiSockets).forEach { it.close() }
                        1 -> a.on { link.session?.cancel() }
                        2 -> b.on { link.session?.cancel() }
                        3 -> (a.extras + b.extras).forEach { it.close() }
                        4 -> { a.air.sockets.forEach { it.close() }; (a.wifiSockets + b.wifiSockets).forEach { it.close() } }
                    }
                }
                until("it ends, round $round", 25) { a.progress?.finished == true && a.unsent != null }
                val left = a.unsent!!.map { it.name }
                for (f in todo) if (f.name !in left) assertArrayEquals("round $round, ${f.name}", f.ref as ByteArray, b.saved[f.name])
                todo = a.unsent!!
            }
            assertTrue("round $round, all of it in the end", todo.isEmpty())
            until("nothing is left lying around") { b.inbox.listFiles().orEmpty().isEmpty() }
            // What waits for a while after that, like a timer, shouldn't hold on to all these files.
            phones.forEach { it.on { link.stop() }; it.saved.clear(); it.unsent = null }
            phones.clear()
        }
    }

    @Test fun `the 6 GHz band is only for two phones that both can, and there's a way back`() {
        for ((both, hosts, joins) in listOf(Triple(true, true, true), Triple(false, true, true), Triple(true, false, true), Triple(true, true, false))) {
            val (a, b) = paired { wide = myName == "Oppo" || both; wideWorks = if (myName == "Oppo") hosts else joins }
            val what = "both: $both, opens: $hosts, joins: $joins"
            assertEquals(what, if (both) 1 else 0, a.hostedWide.get() + b.hostedWide.get())
            assertEquals(what, if (both && hosts) 1 else 0, a.joinedWide.get() + b.joinedWide.get())
            val f = file("photo.jpg", 2_000_000)
            a.on { assertTrue(link.session!!.send(listOf(f))) }
            until("there, $what") { b.saved["photo.jpg"] != null }
            assertArrayEquals(f.ref as ByteArray, b.saved["photo.jpg"])
            listOf(a, b).forEach { it.on { link.stop() } }
            phones.clear()
        }
    }
}

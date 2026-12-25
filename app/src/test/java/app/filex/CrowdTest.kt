package app.filex

import app.filex.core.Crowd
import app.filex.core.Disk
import app.filex.core.Invite
import app.filex.core.Link
import app.filex.core.LinkState
import app.filex.core.Msg
import app.filex.core.Net
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Peers
import app.filex.core.Progress
import app.filex.core.Radio
import app.filex.core.Stage
import app.filex.core.Streams
import app.filex.core.Wifi
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FilterOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

/** One phone that sends to several, each a complete Filex. Only the antennas are pretend. */
class CrowdTest {
    @get:Rule val tmp = TemporaryFolder()
    private val loop = InetAddress.getLoopbackAddress()
    private val everyone = ArrayList<Someone>()
    private var host: Host? = null

    @After fun stop() {
        everyone.forEach { p -> p.on { p.stop() }; p.quit() }
    }

    private fun Socket.streams() = Streams(getInputStream(), getOutputStream(), ::close)

    private abstract inner class Someone(override val myId: String, override val myName: String) : Peers {
        private val exec = Executors.newSingleThreadExecutor()
        val main: (() -> Unit) -> Unit = { exec.execute(it) }
        fun quit() = exec.shutdown()
        fun <R> on(f: () -> R): R = exec.submit(Callable { f() }).get()
        val secrets = ConcurrentHashMap<String, ByteArray>()
        override val hasPeers get() = secrets.isNotEmpty()
        override fun secret(id: String) = secrets[id]
        override fun name(id: String): String? = null
        override fun remember(id: String, secret: ByteArray) { secrets[id] = secret }
        override fun rename(id: String, name: String) = Unit
        fun now() = System.nanoTime() / 1_000_000
        /** Only what the files add up to, or the tests would need a lot of memory. */
        val saved = ConcurrentHashMap<String, ByteArray>()
        /** How long each read takes, in milliseconds. */
        @Volatile var pause = 0L
        fun disk() = object : Disk {
            override var room = 10_000_000_000L
            override val inbox = tmp.newFolder()
            override fun open(ref: Any) = object : java.io.ByteArrayInputStream(ref as ByteArray) {
                override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, len).also { Thread.sleep(pause) }
            }
            override fun save(file: File, meta: Msg.Meta): Boolean { saved[meta.name] = file.inputStream().use(::hash); return true }
        }
        init { @Suppress("LeakingThis") everyone += this }
        abstract fun stop()
    }

    /** A friend with an ordinary Filex, open on the screen. */
    private inner class Friend(id: Char, name: String) : Someone(id.toString().repeat(16), name), Radio, Wifi, Link.Events {
        @Volatile var state: LinkState = LinkState.Off
        @Volatile var stage: Stage? = null
        @Volatile var progress: Progress? = null
        @Volatile var drag = 0f
        @Volatile var searching = false
        @Volatile var bluetooth: Socket? = null
        @Volatile var wifi: Socket? = null
        @Volatile var wifiWorks = true
        /** Hosts itself when it's asked to, like any phone would. */
        val opened = AtomicInteger()
        val bluetoothBytes = AtomicLong()
        val link = Link(this, disk(), this, this, main, ::now, this, quietMs = 3_000, holdMs = 6_000)

        override fun search() { searching = true; meet(this) }
        override fun rest() { searching = false }
        override fun avoidLast(ms: Long) { avoids = true }
        @Volatile var avoids = false
        override fun host(quick: Boolean, onOpen: (String, String, Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit) {
            opened.incrementAndGet()
            thread(isDaemon = true) { Thread.sleep(200); main { onOpen("DIRECT-own", "x", 9) } }
        }
        override fun join(invite: Invite, onJoined: (Streams) -> Unit, onFail: () -> Unit) {
            if (!wifiWorks || invite.network != "DIRECT-all") return onFail()
            thread(isDaemon = true) {
                runCatching { Socket(loop, invite.port) }.onSuccess { wifi = it; main { onJoined(it.streams()) } }.onFailure { main(onFail) }
            }
        }
        override fun close() { wifi?.close(); wifi = null }
        override fun onLink(state: LinkState) { this.state = state }
        override fun onBump() = Unit
        override fun onProgress(progress: Progress) { this.progress = progress }
        override fun onUnsent(unsent: List<OutFile>) = Unit
        override fun onPeerStage(stage: Stage?) { this.stage = stage }
        override fun onPeerPreview(index: Int, image: ByteArray) = Unit
        override fun onPeerDrag(position: Float) { drag = position }
        override fun stop() = link.stop()
        fun start() = apply { on { link.start() } }
        val ready get() = (state as? LinkState.Ready)?.fast == true
        fun got(f: OutFile) = assertArrayEquals("$myName ${f.name}", hash((f.ref as ByteArray).inputStream()), saved[f.name])
    }

    private inner class Host : Someone("f".repeat(16), "Oppo"), Radio, Net {
        inner class Seen { @Volatile var state: LinkState = LinkState.Off; @Volatile var progress: Progress? = null; @Volatile var unsent: List<OutFile>? = null; val busy get() = progress?.finished == false }
        val seen = ConcurrentHashMap<Int, Seen>()
        @Volatile var searching = false
        /** How often a network was opened, and how much waited at one time. */
        val networks = AtomicInteger()
        @Volatile var quick = true
        @Volatile var up = false
        val doors = CopyOnWriteArrayList<ServerSocket>()
        @Volatile var slowFor: (Int) -> Long = { 0 }

        val crowd: Crowd = Crowd(this, this, this, main, ::now, { disk() }, { id ->
            val s = seen.getOrPut(id) { Seen() }
            object : Link.Events {
                override fun onLink(state: LinkState) { s.state = state }
                override fun onBump() = Unit
                override fun onProgress(progress: Progress) { s.progress = progress }
                override fun onUnsent(unsent: List<OutFile>) { s.unsent = unsent }
                override fun onPeerStage(stage: Stage?) = Unit
                override fun onPeerPreview(index: Int, image: ByteArray) = Unit
                override fun onPeerDrag(position: Float) = Unit
            }
        }, quietMs = 3_000)

        override fun search() { searching = true; everyone.filterIsInstance<Friend>().forEach(::meet) }
        override fun rest() { searching = false }
        override fun avoidLast(ms: Long) = Unit
        override fun open(quick: Boolean, keep: Boolean, onOpen: (String, String) -> Unit, onFail: () -> Unit) {
            if (keep && up) return onOpen("DIRECT-all", "x")
            networks.incrementAndGet()
            this.quick = quick
            thread(isDaemon = true) { Thread.sleep(300); main { up = true; onOpen("DIRECT-all", "x") } }
        }
        override fun door(onOpen: (Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit): () -> Unit {
            val s = ServerSocket(0, 1, loop).apply { soTimeout = 2_000 }
            doors += s
            onOpen(s.localPort)
            thread(isDaemon = true) { runCatching { s.accept() }.also { s.close() }.onSuccess { main { onJoined(it.streams()) } }.onFailure { main(onFail) } }
            return { s.close() }
        }
        override fun close() { up = false }
        override fun stop() = crowd.stop()
        fun id(f: Friend) = seen.keys.first { on { crowd[it]?.peerId } == f.myId }
        fun of(f: Friend) = seen.getValue(id(f))
        fun link(f: Friend) = id(f).let { i -> on { crowd[i]!! } }
        fun ready() = seen.values.count { (it.state as? LinkState.Ready)?.fast == true }
    }

    /** Joins a friend's phone with the one that gathers, once both are searching. */
    @Synchronized private fun meet(f: Friend) {
        val h = host ?: return
        if (!h.searching || !f.searching || f.avoids) return
        f.searching = false
        val (x, y) = ServerSocket(0, 1, loop).use { s -> Socket(loop, s.localPort).let { it to s.accept() } }
        f.bluetooth = x
        val counted = Streams(y.getInputStream(), object : FilterOutputStream(y.getOutputStream()) {
            override fun write(b: ByteArray, off: Int, len: Int) { f.bluetoothBytes.addAndGet(len.toLong()); out.write(b, off, len) }
        }, y::close)
        f.main { f.link.attach(x.streams(), true, stranger = true) }
        h.main { h.crowd.attach(counted, false) }
    }

    private fun until(what: String, seconds: Int = 20, f: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!f()) {
            if (System.nanoTime() > end) throw AssertionError("never happened: $what. host ${host?.seen?.map { "${it.key} ${it.value.state} ${it.value.progress}" }}, friends " + everyone.filterIsInstance<Friend>().map { "${it.myName} ${it.state} ${it.progress}" })
            Thread.sleep(10)
        }
    }

    private fun hash(s: java.io.InputStream) = java.security.MessageDigest.getInstance("SHA-256").run {
        val b = ByteArray(1 shl 16)
        while (true) update(b, 0, s.read(b).takeIf { it > 0 } ?: break)
        digest()
    }

    private fun file(name: String, size: Int) = OutFile(Random.nextBytes(size), name, "application/octet-stream", size.toLong())

    private fun pair(a: Someone, b: Someone) = Random.nextBytes(32).let { a.secrets[b.myId] = it; b.secrets[a.myId] = it }

    /** Friends whose phones have been paired before, all there. */
    private fun together(vararg names: String): Pair<Host, List<Friend>> {
        val h = Host().also { host = it }
        val friends = names.mapIndexed { i, n -> Friend('a' + i, n).also { pair(h, it) } }
        friends.forEach { it.start() }
        h.on { h.crowd.start() }
        until("everyone is there") { h.ready() == names.size && friends.all { it.ready } }
        return h to friends
    }

    @Test fun `everyone gets the same game at the same time, over one network`() {
        val (h, friends) = together("Liv", "Nick", "Sam", "Jo")
        assertEquals("one network for all", 1, h.networks.get())
        val game = file("game.apk", 40_000_000)
        val more = file("save.dat", 3_000)
        friends.forEach { h.link(it).let { l -> h.on { l.stage(Stage(2, 40_003_000, emptyList())); l.drag(-50f) } } }
        until("everyone sees it coming") { friends.all { it.stage?.count == 2 && it.drag == -50f } }
        friends.forEach { f -> h.link(f).let { l -> assertTrue(h.on { l.session!!.send(listOf(game, more)) }) } }
        until("all at once") { friends.count { it.progress?.let { p -> !p.finished && p.doneBytes > 0 } == true } >= 3 || friends.all { it.progress?.finished == true } }
        until("everyone has it") { friends.all { it.progress?.outcome == Outcome.DONE && it.saved.size == 2 } && friends.all { h.of(it).progress?.outcome == Outcome.DONE } }
        friends.forEach { it.got(game); it.got(more); assertTrue("not over Bluetooth", it.bluetoothBytes.get() < 1_000_000) }
        assertFalse(h.on { h.crowd.busy })
    }

    @Test fun `new friends confirm a code each, and someone who is refused stays out`() {
        val h = Host().also { host = it }
        val (liv, nick, thief) = listOf("Liv", "Nick", "Stranger").mapIndexed { i, n -> Friend('a' + i, n) }
        // Has been paired with someone else before, so it doesn't look for new phones by itself.
        liv.secrets["e".repeat(16)] = Random.nextBytes(32)
        listOf(liv, nick, thief).forEach { it.start() }
        h.on { h.crowd.start() }
        until("codes") { h.seen.values.count { it.state is LinkState.Code } == 3 && listOf(liv, nick, thief).all { it.state is LinkState.Code } }
        for (f in listOf(liv, nick)) {
            val id = h.id(f)
            assertEquals((f.state as LinkState.Code).code, (h.seen.getValue(id).state as LinkState.Code).code)
            h.on { h.crowd.answerCode(id, true) }
            f.on { f.link.answerCode(true) }
        }
        h.id(thief).let { h.on { h.crowd.answerCode(it, false) } }
        until("two are in") { h.ready() == 2 && liv.ready && nick.ready }
        // It keeps trying, but nobody is bothered again.
        Thread.sleep(3_000)
        assertEquals(0, h.seen.values.count { it.state is LinkState.Code })
        assertTrue(thief.secrets.isEmpty() && !h.secrets.containsKey(thief.myId))
    }

    @Test fun `one who leaves or cancels doesn't stop the others, and can have it again`() {
        val (h, friends) = together("Liv", "Nick", "Sam")
        val (liv, nick, sam) = friends
        h.pause = 10
        val game = file("game.apk", 40_000_000)
        val ids = friends.associateWith { h.id(it) }
        friends.forEach { f -> h.link(f).let { l -> h.on { l.session!!.send(listOf(game)) } } }
        until("under way") { friends.all { (it.progress?.doneBytes ?: 0) > 2_000_000 } }
        nick.on { nick.link.session!!.cancel() }
        sam.bluetooth!!.close()
        sam.wifi?.close()
        until("Liv has it", 40) { liv.progress?.outcome == Outcome.DONE }
        liv.got(game)
        assertEquals(Outcome.CANCELLED, h.seen.getValue(ids.getValue(nick)).progress!!.outcome)
        until("Sam is back") { sam.ready && h.ready() == 3 }
        assertEquals(1, h.networks.get())
        h.pause = 0
        listOf(nick, sam).forEach { f -> h.link(f).let { l -> assertTrue(h.on { l.session!!.send(listOf(game)) }) } }
        until("they have it too", 40) { listOf(nick, sam).all { it.progress?.outcome == Outcome.DONE && it.saved.isNotEmpty() } }
        nick.got(game)
        sam.got(game)
    }

    @Test fun `without Wi-Fi on one phone, that one gets it over Bluetooth`() {
        val h = Host().also { host = it }
        val friends = listOf("Liv", "Nick").mapIndexed { i, n -> Friend('a' + i, n).also { pair(h, it) } }
        friends[1].wifiWorks = false
        friends.forEach { it.start() }
        h.on { h.crowd.start() }
        until("both") { friends[0].ready && friends[1].state.let { it is LinkState.Ready && !it.joining } }
        assertEquals("the others aren't thrown out for it", 1, h.networks.get())
        val photo = file("photo.jpg", 2_000_000)
        friends.forEach { f -> h.link(f).let { l -> h.on { l.session!!.send(listOf(photo)) } } }
        until("both have it") { friends.all { it.saved.isNotEmpty() } }
        friends.forEach { it.got(photo) }
        assertTrue(friends[1].bluetoothBytes.get() > 2_000_000 && friends[0].bluetoothBytes.get() < 1_000_000)
    }

    @Test fun `if the fast band doesn't work for the only one there, another is tried`() {
        val h = Host().also { host = it }
        val liv = Friend('a', "Liv").also { pair(h, it) }
        liv.wifiWorks = false
        liv.start()
        h.on { h.crowd.start() }
        until("the other band") { h.networks.get() == 2 && !h.quick }
    }

    @Test fun `friends can't send to it meanwhile, and afterwards everything is as before`() {
        val (h, friends) = together("Liv", "Nick")
        val liv = friends[0]
        liv.on { liv.link.session!!.send(listOf(file("a.jpg", 1000))) }
        until("busy") { liv.progress?.outcome == Outcome.BUSY }
        h.on { h.crowd.stop() }
        until("gone") { friends.all { it.state == LinkState.Searching } }
        assertFalse(h.up)
        h.on { h.crowd.start() }
        friends.forEach { meet(it) }
        until("back") { h.ready() == 2 }
    }
}

package app.filex.desktop

import app.filex.Scene
import app.filex.core.Disk
import app.filex.core.Lan
import app.filex.core.LanDoor
import app.filex.core.Link
import app.filex.core.LinkState
import app.filex.core.Msg
import app.filex.core.NoWifi
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Peers
import app.filex.core.Progress
import app.filex.core.Stage
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.random.Random

/** The real Windows app, minus its window, against the phone app's own connection code, over a real network. */
class PhoneAndPcTest {
    @get:Rule val tmp = TemporaryFolder()
    private val callPort = DatagramSocket().use { it.localPort }
    private val linkPort = ServerSocket(0).use { it.localPort }
    private val stops = ArrayList<() -> Unit>()

    @Before fun open() { Lan.allowLoopback = true }
    @After fun close() { stops.forEach { it() }; Lan.allowLoopback = false }

    private inner class Phone(val callPortHere: Int = callPort) : Peers, Disk, Link.Events {
        private val exec = Executors.newSingleThreadExecutor()
        fun <R> on(f: Phone.() -> R): R = exec.submit(Callable { f() }).get()
        override val myId = Random.nextLong().toULong().toString(16).padStart(16, '0')
        override val myName = "Find X9 Ultra"
        val secrets = ConcurrentHashMap<String, ByteArray>()
        override val hasPeers get() = secrets.isNotEmpty()
        override fun secret(id: String) = secrets[id]
        override fun name(id: String): String? = null
        override fun remember(id: String, secret: ByteArray) { secrets[id] = secret }
        override fun rename(id: String, name: String) = Unit
        override val inbox = tmp.newFolder()
        override val room = 10_000_000_000L
        override fun open(ref: Any) = (ref as ByteArray).inputStream()
        val saved = ConcurrentHashMap<String, ByteArray>()
        override fun save(file: File, meta: Msg.Meta): Boolean { saved[meta.name] = file.readBytes(); return true }
        @Volatile var state: LinkState = LinkState.Off
        @Volatile var progress: Progress? = null
        @Volatile var stage: Stage? = null
        @Volatile var drag = 0f
        val previews = ConcurrentHashMap<Int, ByteArray>()
        override fun onLink(state: LinkState) { this.state = state }
        override fun onBump() = Unit
        override fun onProgress(progress: Progress) { this.progress = progress }
        override fun onUnsent(unsent: List<OutFile>) = Unit
        override fun onPeerStage(stage: Stage?) { this.stage = stage }
        override fun onPeerPreview(index: Int, image: ByteArray) { previews[index] = image }
        override fun onPeerDrag(position: Float) { drag = position }
        @Volatile var free = true
        val door = LanDoor({ exec.execute(it) }, callPortHere, linkPort) { s, first -> link.attach(s, first) }
        val link: Link = Link(
            this, this, door, NoWifi, { exec.execute(it) }, { System.nanoTime() / 1_000_000 }, this, direct = true, pairsByItself = false, free = { free },
        )
        init { stops += { on { link.stop() } } }
    }

    private inner class Pc(home: File = tmp.newFolder()) {
        private val exec = Executors.newSingleThreadExecutor()
        val store = Store(home).apply { folder = File(home, "Downloads/Filex") }
        val desk = Desk(store, home, { exec.execute(it) }, callPort, linkPort)
        fun <R> on(f: Desk.() -> R): R = exec.submit(Callable { desk.f() }).get()
        val state get() = on { state }
        init { stops += { on { stop() } } }
    }

    private fun until(what: String, seconds: Int = 15, f: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!f()) {
            if (System.nanoTime() > end) throw AssertionError("never happened: $what")
            Thread.sleep(15)
        }
    }

    private fun paired(): Pair<Phone, Pc> {
        val phone = Phone()
        val pc = Pc()
        pc.on { start() }
        phone.on { link.pairNew() }
        until("codes") { phone.state is LinkState.Code && pc.state.scene == Scene.CODE }
        assertEquals((phone.state as LinkState.Code).code, (pc.state.link as LinkState.Code).code)
        phone.on { link.answerCode(true) }
        pc.on { answerCode(true) }
        until("ready") { phone.state is LinkState.Ready && pc.state.phone == "Find X9 Ultra" }
        return phone to pc
    }

    @Test fun `phone to computer, byte for byte, into the right folder`() {
        val (phone, pc) = paired()
        val music = Random.nextBytes(40_000_000)
        phone.on {
            link.stage(Stage(2, 40_000_009, listOf(Stage.Item("Song.flac", "audio/flac"), Stage.Item("con.txt", "text/plain")), listOf(1, 2, 3, 4)))
            link.drag(-120f)
        }
        until("the pile shows up") { pc.state.scene == Scene.PEER_ARMED && pc.desk.peerDrag.floatValue == -120f }
        phone.on { assertTrue(link.session!!.send(listOf(OutFile(music, "Song.flac", "audio/flac", 40_000_000), OutFile(ByteArray(9), "con.txt", "text/plain", 9)))) }
        until("arrived") { pc.state.scene == Scene.GOT && phone.progress?.outcome == Outcome.DONE }
        assertArrayEquals(music, File(pc.store.folder, "Song.flac").readBytes())
        assertEquals("a name that Windows can't use", 9, File(pc.store.folder, "_con.txt").length())
        assertEquals("All yours", pc.state.words().first)
        assertEquals(2, pc.state.received.size)
        // The same name again doesn't replace the first one.
        phone.on { link.session!!.send(listOf(OutFile(ByteArray(3), "Song.flac", "audio/flac", 3))) }
        until("second") { File(pc.store.folder, "Song (1).flac").length() == 3L }
        assertEquals(40_000_000, File(pc.store.folder, "Song.flac").length())
    }

    @Test fun `computer to phone, with previews, and whole folders`() {
        val (phone, pc) = paired()
        val folder = tmp.newFolder("Album")
        val picture = javaClass.getResourceAsStream("/filex.png")!!.readBytes()
        File(folder, "cover.png").writeBytes(picture)
        val song = Random.nextBytes(5_000_000)
        File(folder, "disc 1").mkdir()
        File(folder, "disc 1/one.flac").writeBytes(song)
        pc.on { add(listOf(folder)) }
        until("the phone sees them") { phone.stage?.count == 2 && phone.previews.isNotEmpty() }
        assertEquals(Scene.ARMED, pc.state.scene)
        assertEquals("a small JPEG", 0xFF.toByte(), phone.previews.values.first()[0])
        assertEquals(4, phone.stage!!.glow.size)
        pc.on { drag(-300f); send() }
        until("sent") { pc.state.scene == Scene.SENT && phone.progress?.outcome == Outcome.DONE }
        assertEquals(-300f, phone.drag)
        assertArrayEquals(song, phone.saved["one.flac"])
        assertArrayEquals("the picture itself is untouched", picture, phone.saved["cover.png"])
        assertTrue(pc.state.files.isEmpty())
    }

    @Test fun `they find each other again without a code, also by address alone`() {
        val (phone, pc) = paired()
        phone.on { link.stop() }
        until("gone") { pc.state.phone == null }
        phone.on { link.start() }
        until("back") { phone.state is LinkState.Ready && pc.state.phone != null }
        assertEquals("remembers where the phone was", true, pc.store.address != null)
        phone.on { link.stop() }
        // A network that swallows calls: this phone listens for them somewhere else.
        val deaf = Phone(DatagramSocket().use { it.localPort })
        pc.on { forgetAll() }
        deaf.on { link.pairNew() }
        Thread.sleep(2_000)
        assertFalse(deaf.state is LinkState.Code)
        assertFalse("not on the internet", pc.on { tryAddress("8.8.8.8") } || pc.on { tryAddress("example.com") })
        val home = Lan.addresses().map { it.address.hostAddress }
        assertTrue(home.all { pc.on { tryAddress(it) } })
        until("found by address") { deaf.state is LinkState.Code }
    }

    @Test fun `someone else's computer gets nowhere`() {
        val (phone, pc) = paired()
        pc.on { stop() }
        val stranger = Pc()
        stranger.on { start() }
        Thread.sleep(3_000)
        assertNull(stranger.state.phone)
        assertFalse(stranger.state.scene == Scene.CODE && phone.state is LinkState.Code)
        assertFalse(phone.state is LinkState.Ready)
        assertEquals(1, phone.secrets.size)
    }

    @Test fun `a phone in the middle of something says so`() {
        val (phone, pc) = paired()
        phone.free = false
        val f = tmp.newFile("a.txt").apply { writeText("hello") }
        pc.on { add(listOf(f)) }
        until("chosen") { pc.state.scene == Scene.ARMED }
        pc.on { send() }
        until("busy") { pc.state.progress?.outcome == Outcome.BUSY }
        assertNull(phone.progress)
        phone.free = true
        pc.on { finish(); send() }
        until("sent") { phone.saved.containsKey("a.txt") }
    }

    @Test fun `cancelling and losing the connection leave the files chosen`() {
        val (phone, pc) = paired()
        val big = tmp.newFile("big.bin").apply { outputStream().use { o -> repeat(300) { o.write(ByteArray(1_000_000)) } } }
        pc.on { add(listOf(big)) }
        until("chosen") { pc.state.files.size == 1 && !pc.state.adding }
        pc.on { send() }
        until("moving") { (pc.state.progress?.doneBytes ?: 0) > 0 }
        phone.on { link.session!!.cancel() }
        until("stopped") { pc.state.progress?.outcome == Outcome.CANCELLED }
        assertEquals(1, pc.state.files.size)
        assertTrue(phone.saved.isEmpty())
    }

    @Test fun `settings survive, and names are safe on Windows`() {
        val home = tmp.newFolder()
        val a = Store(home)
        a.remember("ab", ByteArray(32) { 5 })
        a.staysOpen = false
        val b = Store(home)
        assertEquals(a.myId, b.myId)
        assertArrayEquals(ByteArray(32) { 5 }, b.secret("ab"))
        assertFalse(b.staysOpen)
        assertEquals("_NUL.flac", FolderDisk.windowsName("NUL.flac"))
        assertEquals("a_b", FolderDisk.windowsName("a:b. "))
        assertEquals("_.._x.exe", FolderDisk.windowsName("\\..\\x.exe"))
    }

    @Test fun `the finished program checks itself`() = assertEquals(0, check())
}

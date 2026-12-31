package app.filex.desktop

import app.filex.Node
import app.filex.Onion
import app.filex.Scene
import app.filex.core.Disk
import app.filex.core.FOLDER
import app.filex.core.Hub
import app.filex.core.Itself
import app.filex.core.News
import app.filex.core.Update
import app.filex.core.Updates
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
import app.filex.core.Protocol
import app.filex.core.Stage
import app.filex.core.Streams
import app.filex.core.Twice
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

private val DeskState.phone get() = names.firstOrNull()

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
        val metas = ConcurrentHashMap<String, Msg.Meta>()
        override fun save(file: File, meta: Msg.Meta): Boolean {
            if (file.length() != meta.size) return false
            saved[meta.name] = file.readBytes()
            metas[meta.name] = meta
            return true
        }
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
        val clipped = java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun onPeerClip(text: String) { clipped += text }
        val found = java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun onPeerFinds(data: ByteArray) { found += String(data) }
        @Volatile var free = true
        val door = LanDoor({ exec.execute(it) }, callPortHere, linkPort) { s, first -> link.attach(s, first) }
        val link: Link = Link(
            this, this, door, NoWifi, { exec.execute(it) }, { System.nanoTime() / 1_000_000 }, this, direct = true, pairsByItself = false, free = { free },
        )
        init { stops += { on { link.stop() } } }
    }

    /** A phone as it is now: one door, and a connection for each computer. */
    private inner class BusyPhone(quietMs: Long = 20_000) : Peers {
        private val exec = Executors.newSingleThreadExecutor()
        fun <R> on(f: BusyPhone.() -> R): R = exec.submit(Callable { f() }).get()
        override val myId = "0123456789abcdef"
        override val myName = "Find X9 Ultra"
        val secrets = ConcurrentHashMap<String, ByteArray>()
        override val hasPeers get() = secrets.isNotEmpty()
        override fun secret(id: String) = secrets[id]
        override fun name(id: String): String? = null
        override fun remember(id: String, secret: ByteArray) { secrets[id] = secret }
        override fun rename(id: String, name: String) = Unit
        val saved = ConcurrentHashMap<String, ByteArray>()
        val clips = ConcurrentHashMap<Int, String>()
        val codes = ConcurrentHashMap<Int, String>()
        val progress = ConcurrentHashMap<Int, Progress>()
        val door = LanDoor({ exec.execute(it) }, callPort, linkPort, stays = true) { s, first -> hub.attach(s, first) }
        val hub: Hub = Hub(
            this, door, { exec.execute(it) }, { System.nanoTime() / 1_000_000 },
            disk = { id ->
                object : Disk {
                    override val inbox = File(tmp.root, "phone-$id")
                    override val room = 10_000_000_000L
                    override fun open(ref: Any) = (ref as ByteArray).inputStream()
                    override fun save(file: File, meta: Msg.Meta): Boolean { saved[meta.name] = file.readBytes(); return true }
                }
            },
            free = { id -> hub.ready.none { it.id != id && it.link.busy } },
            events = { id ->
                object : Link.Events {
                    override fun onLink(state: LinkState) { if (state is LinkState.Code) codes[id] = state.code else codes.remove(id) }
                    override fun onBump() = Unit
                    override fun onProgress(progress: Progress) { this@BusyPhone.progress[id] = progress }
                    override fun onUnsent(unsent: List<OutFile>) = Unit
                    override fun onPeerStage(stage: Stage?) = Unit
                    override fun onPeerPreview(index: Int, image: ByteArray) = Unit
                    override fun onPeerDrag(position: Float) = Unit
                    override fun onPeerClip(text: String) { clips[id] = text }
                }
            },
            quietMs = quietMs,
        )
        init { stops += { on { hub.stop() } } }
        fun names() = on { hub.ready.map { (it.state as LinkState.Ready).name }.sorted() }
    }

    private fun BusyPhone.pairWith(pc: Pc) {
        val before = names().size
        on { hub.pair(true) }
        until("code") { codes.isNotEmpty() && pc.state.scene == Scene.CODE }
        assertEquals(codes.values.first(), (pc.state.link as LinkState.Code).code)
        on { hub[codes.keys.first()]!!.answerCode(true) }
        pc.on { answerCode(true) }
        until("ready") { names().size == before + 1 && pc.state.phone != null }
    }

    /** [hears] is where it listens for other computers, which has to differ when they're all on one machine. */
    private inner class Pc(val home: File = tmp.newFolder(), calls: Int = callPort, hears: Int = DatagramSocket().use { it.localPort }, node: Node? = null, me: Itself? = null) {
        private val exec = Executors.newSingleThreadExecutor()
        val store = Store(home).apply { folder = File(home, "Downloads/Filex") }
        val calls = calls
        val clips = FakeClips()
        @Volatile var opened = 0
        @Volatile var hidden = false
        val desk = Desk(store, home, { exec.execute(it) }, calls, linkPort, clips, node = node, hearPort = hears, me = me, watchMs = 50)
        fun <R> on(f: Desk.() -> R): R = exec.submit(Callable { desk.f() }).get()
        val state get() = on { state }
        val told = java.util.concurrent.CopyOnWriteArrayList<String>()
        init {
            desk.onTell = { title, _ -> told += title }
            desk.onWanted = { opened++ }
            desk.isHidden = { hidden }
            stops += { on { stop() } }
        }
        fun ready(name: String? = null) = state.connected.any { name == null || it.name == name }
        fun got(name: String) = File(store.folder, name).takeIf(File::exists)?.readBytes()
        fun choose(name: String, size: Int): ByteArray {
            val data = Random.nextBytes(size)
            val f = File(tmp.newFolder(), name).apply { writeBytes(data) }
            on { add(listOf(f)) }
            until("$name is chosen") { state.files.any { it.name == name } }
            return data
        }
    }

    /** Two computers that can hear each other, or only one of them the other, like when Windows lets nothing in. */
    private fun twoPcs(deafA: Boolean = false, deafB: Boolean = false, me: (Int) -> Itself? = { null }, node: (Int) -> Node? = { null }): Pair<Pc, Pc> {
        val (one, two) = List(2) { DatagramSocket().use { it.localPort } }
        // What one calls is what the other one hears.
        val nowhere = DatagramSocket().use { it.localPort }
        return Pc(calls = if (deafB) nowhere else two, hears = one, node = node(0), me = me(0)) to Pc(calls = if (deafA) nowhere else one, hears = two, node = node(1), me = me(1))
    }

    private fun Pair<Pc, Pc>.pair() = also { (a, b) ->
        listOf(a, b).forEach { it.on { start(); pairNew(computer = true) } }
        until("the code on both") { a.state.scene == Scene.CODE && b.state.scene == Scene.CODE }
        assertEquals((a.state.link as LinkState.Code).code, (b.state.link as LinkState.Code).code)
        listOf(a, b).forEach { it.on { answerCode(true) } }
        until("paired") { a.ready() && b.ready() }
    }

    // --- New versions of Filex -------------------------------------------------------------

    /** Signs like the build does, with a key that's only for this. */
    private val maker by lazy {
        val store = File(tmp.newFolder(), "test.jks")
        run("keytool", "-genkeypair", "-alias", "filex", "-keyalg", "RSA", "-keysize", "2048", "-validity", "9", "-dname", "CN=Test", "-keystore", store.path, "-storepass", "testing")
        store
    }
    private val key by lazy { java.security.KeyStore.getInstance(maker, "testing".toCharArray()).getCertificate("filex").publicKey }
    private fun run(tool: String, vararg words: String) {
        val p = ProcessBuilder(listOf(File(System.getProperty("java.home"), "bin/$tool").path) + words).redirectErrorStream(true)
        p.environment().let { it["FILEX_KEYSTORE"] = File(tmp.root, "none").path; if (tool == "java") it["FILEX_KEYSTORE"] = maker.path; it["FILEX_KEYSTORE_PASSWORD"] = "testing" }
        val done = p.start()
        val said = done.inputStream.bufferedReader().readText()
        assertEquals(said, 0, done.waitFor())
    }
    private val sealer = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, ".github/Seal.java") }.first { it.exists() }
    private fun sealed(kind: String, build: Int, size: Int = 3_000_000, beside: Boolean = false) = File(tmp.newFolder(), "$kind-$build").also {
        it.writeBytes(Random.nextBytes(size))
        run("java", sealer.path, it.path, kind, "$build", *if (beside) arrayOf("beside") else emptyArray())
    }
    private val installed = java.util.concurrent.CopyOnWriteArrayList<File>()
    private fun itself(build: Int, own: File? = null, kind: String = "win-x64") =
        Itself(kind, build, { own }, { f, b -> app.filex.core.Seal.of(f, key).let { it?.kind == kind && it.build == b } }, { installed += it }, key)
    private fun Pc.gets(what: String = "the update is here") = until(what, 40) { state.update?.file != null }

    @Test fun `a newer version goes from one computer to the other, and is only installed when the person says so`() {
        val new = sealed("win-x64", 60)
        val (a, b) = twoPcs(me = { itself(listOf(60, 56)[it], new.takeIf { _ -> it == 0 }) }).pair()
        until("it's offered") { b.state.update == Update(60) }
        Thread.sleep(500)
        assertNull("the newest one has nothing to get", a.state.update)
        assertEquals("nothing comes before somebody asks", emptyList<String>(), File(b.home, "updates").list()!!.toList())
        b.on { update() }
        b.gets()
        assertTrue(installed.isEmpty())
        b.on { update() }
        until("the installer opens") { installed.size == 1 }
        assertArrayEquals(new.readBytes(), installed[0].readBytes())
        // Once it's installed, it isn't needed any more.
        val folder = File(b.home, "updates")
        val again = Updates(itself(60), quiet(folder), java.util.concurrent.Executors.newSingleThreadExecutor()) { it() }
        again.start()
        until("tidied") { folder.list()!!.isEmpty() }
    }

    private fun quiet(at: File) = object : Updates.Host {
        override val folder = at
        override val free = true
        override fun onChange(update: Update?) = Unit
        override fun say(text: String) = Unit
        override fun later(ms: Long, f: () -> Unit) = Unit
    }

    @Test fun `an update that isn't what it says is thrown away, whatever is wrong with it`() {
        val good = sealed("win-x64", 60)
        val fakes = listOf(
            "damaged" to good.readBytes().also { it[1_000_000]++ }, "unsigned" to Random.nextBytes(2_000_000), "older" to sealed("win-x64", 55).readBytes(),
            "for something else" to sealed("win-arm64", 60).readBytes(), "cut short" to good.readBytes().copyOf(2_000_000), "with more after it" to good.readBytes() + ByteArray(10),
        )
        for ((what, bytes) in fakes) {
            val f = File(tmp.newFolder(), "x").apply { writeBytes(bytes) }
            val (a, b) = twoPcs(me = { itself(listOf(60, 56)[it], f.takeIf { _ -> it == 0 }) }).pair()
            until("it's offered") { b.state.update == Update(60) }
            b.on { update() }
            until("$what: thrown away") { b.state.notice?.contains("damaged") == true }
            assertNull(what, b.state.update)
            assertEquals(what, emptyList<String>(), File(b.home, "updates").list()!!.toList())
            listOf(a, b).forEach { it.on { stop() } }
        }
        assertTrue(installed.isEmpty())
    }

    @Test fun `an update goes on where it stopped, also after Filex was closed, and waits for files`() {
        val new = sealed("win-x64", 60, 90_000_000)
        val (a, b) = twoPcs(me = { itself(listOf(60, 56)[it], new.takeIf { _ -> it == 0 }) }).pair()
        until("it's offered") { b.state.update != null }
        b.on { update() }
        until("some of it is here") { (b.state.update?.share ?: 0f) > 0.1f }
        a.on { stop() }
        until("gone") { !b.ready() }
        val part = File(b.home, "updates").listFiles()!!.single { it.extension == "part" }
        Thread.sleep(300)
        val have = part.length()
        assertTrue("$have", have in 5_000_000..89_000_000)
        assertNull(b.state.update?.file)
        a.on { start() }
        b.gets()
        b.on { update() }
        until("the installer opens") { installed.size == 1 }
        assertArrayEquals(new.readBytes(), installed[0].readBytes())
    }

    /** What the build makes: every version in one download. */
    private fun all(build: Int, vararg swap: Pair<String, ByteArray?>): File {
        val apk = sealed("android", build, beside = true)
        val inside = linkedMapOf(
            "Filex.apk" to apk.readBytes(), "Filex.apk.seal" to File(apk.path + ".seal").readBytes(),
            "Filex-Setup.msi" to sealed("win-x64", build).readBytes(), "Filex-Setup-ARM.msi" to sealed("win-arm64", build).readBytes(),
        )
        for ((name, bytes) in swap) if (bytes == null) inside -= name else inside[name] = bytes
        return File(tmp.newFolder(), "Filex-all (1).zip").also { f ->
            java.util.zip.ZipOutputStream(f.outputStream()).use { z -> inside.forEach { (name, bytes) -> z.putNextEntry(java.util.zip.ZipEntry(name)); z.write(bytes) } }
        }
    }

    @Test fun `one download updates this computer, and the other kind of computer from here`() {
        val (a, b) = twoPcs(me = { itself(56, null, listOf("win-x64", "win-arm64")[it]) }).pair()
        val z = all(60)
        a.on { add(listOf(z)) }
        assertEquals(z, a.state.forAll)
        a.on { passOn(true) }
        a.gets("this one")
        until("the other one hears about it") { b.state.update == Update(60) }
        b.on { update() }
        b.gets("the other one")
        for (p in listOf(a, b)) p.on { update() }
        until("both") { installed.size == 2 }
        val kinds = installed.map { app.filex.core.Seal.of(it, key)!!.run { "$kind $build" } }.toSet()
        assertEquals(setOf("win-x64 60", "win-arm64 60"), kinds)
        // It's still there to pass on after Filex has been closed.
        val folder = File(a.home, "updates")
        assertTrue(folder.list()!!.toList().containsAll(listOf("android-60.apk", "win-arm64-60.msi")))
        assertFalse(File(folder, "raw").exists())
        // The same one again, and an older one, change nothing.
        for (old in listOf(60, 50)) {
            a.on { add(listOf(all(old))); passOn(true) }
            until("it's done with that") { !a.state.adding }
            assertEquals("Nothing in there is newer than this", a.state.notice)
            // It says so first, and tidies up right after that.
            until("the older ones are gone") { File(a.home, "updates").list()!!.none { "50" in it } }
        }
        assertEquals(60, a.state.update?.build)
        // It can also just be sent.
        a.on { add(listOf(z)); passOn(false) }
        until("chosen like any other file") { a.state.files.singleOrNull()?.name == z.name }
    }

    @Test fun `a download that isn't real changes nothing`() {
        val (a, b) = twoPcs(me = { itself(56, null, listOf("win-x64", "win-arm64")[it]) }).pair()
        val other = File(tmp.newFolder(), "Filex-all.zip").apply { writeText("not even a zip") }
        val swapped = all(60, "Filex.apk" to Random.nextBytes(500), "Filex-Setup.msi" to Random.nextBytes(900_000), "Filex-Setup-ARM.msi" to null, "../../evil.txt" to ByteArray(5), "evil.msi" to ByteArray(5))
        for (z in listOf(other, swapped)) {
            a.on { add(listOf(z)); passOn(true) }
            until("it's done with that") { !a.state.adding }
            assertEquals("That isn't a real Filex download", a.state.notice)
            assertNull(a.state.update)
            assertEquals(emptyList<String>(), File(a.home, "updates").list()!!.toList())
        }
        // With one of them changed, the others are still fine, and only for what they say they are.
        a.on { add(listOf(all(60, "Filex-Setup.msi" to sealed("win-arm64", 61).readBytes()))); passOn(true) }
        until("only the other computer") { b.state.update == Update(61) }
        assertNull(a.state.update)
        assertTrue(File(tmp.root, "evil.txt").exists().not())
    }

    @Test fun `what's new is only told once, and never to somebody new`() {
        val home = tmp.newFolder()
        assertEquals(emptyList<Any>(), unread(Store(home), 60))
        assertEquals("nothing for somebody new, also the next time", emptyList<Any>(), unread(Store(home), 60))
        // Someone who had a version from before that was kept track of.
        val old = tmp.newFolder().also { File(it, "settings").let { _ -> Store(it) } }
        val news = unread(Store(old), 60)
        assertTrue(news.isNotEmpty() && news.all { it.build in 56..60 } && news.none { n -> n.lines.any { "Phone:" in it || "PC:" in it } })
        Store(old).newsRead = 60
        assertEquals(emptyList<Any>(), unread(Store(old), 60))
        val some = News.read(sequenceOf("# x", "[7]", "seven", "PC: only here", "[5]", "five", "Phone: only there", "", "[6]"), computer = true)
        assertEquals(listOf(News(7, listOf("seven", "only here")), News(5, listOf("five"))), some)
        assertEquals(listOf(7), News.since(some, 5, 9).map { it.build })
        assertEquals(listOf(5), News.since(some, 0, 6).map { it.build })
        // A version can't have been told about before it's built.
        System.getenv("GITHUB_RUN_NUMBER")?.toInt()?.let { n -> for (pc in listOf(true, false)) assertTrue(News.read(Desk::class.java.getResource("/news.txt")!!.readText().lineSequence(), pc).all { it.build <= n }) }
    }

    private companion object {
        fun png(image: java.awt.image.BufferedImage) = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(image, "png", it) }.toByteArray()
    }

    private class FakeClips : Clips {
        @Volatile var put: String? = null
        @Volatile private var now: String? = null
        private var count = 0
        @Synchronized fun copy(text: String, private: Boolean = false) { count++; now = if (private) null else text; files = emptyList(); picture = null }
        @Synchronized override fun number() = count
        override fun read() = now
        @Synchronized override fun put(text: String) { put = text; copy(text) }
        @Volatile private var files = emptyList<File>()
        @Volatile private var picture: ByteArray? = null
        @Volatile var gotFiles: List<File>? = null
        @Volatile var gotPicture: java.awt.image.BufferedImage? = null
        @Synchronized fun copy(files: List<File> = emptyList(), picture: ByteArray? = null) { count++; now = null; this.files = files; this.picture = picture }
        override fun files() = files
        override fun picture() = picture
        @Synchronized override fun put(files: List<File>) { gotFiles = files; copy(files) }
        @Synchronized override fun put(picture: java.awt.image.BufferedImage) { gotPicture = picture; copy(picture = png(picture)) }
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
        assertEquals("one card for the folder", listOf(Stage.Item("Album", FOLDER, 2)), phone.stage!!.items)
        assertEquals("Album", phone.metas["cover.png"]!!.dir)
        assertEquals("Album/disc 1", phone.metas["one.flac"]!!.dir)
        assertTrue(phone.metas.values.all { it.album })
    }

    @Test fun `folders arrive whole on the computer, and can't get out of theirs`() {
        val (phone, pc) = paired()
        fun song(name: String, dir: String) = OutFile(name.toByteArray(), name, "audio/flac", name.length.toLong(), dir, true)
        phone.on { link.session!!.send(listOf(song("1.flac", "Holocene/Disc 1"), song("1.flac", "Holocene/Disc 2"), song("x.flac", "../../../out/con"), song("loose.flac", ""))) }
        until("arrived") { pc.state.scene == Scene.GOT && pc.state.received.size == 4 }
        val home = pc.store.folder
        assertEquals("1.flac", File(home, "Holocene/Disc 1/1.flac").readText())
        assertEquals("1.flac", File(home, "Holocene/Disc 2/1.flac").readText())
        assertTrue(File(home, "loose.flac").exists())
        assertTrue("everything stays inside", pc.state.received.all { it.file.canonicalPath.startsWith(home.canonicalPath + File.separator) })
        assertEquals(1, home.walkTopDown().count { it.name == "x.flac" && it.parentFile.name == "_con" })
        assertEquals("a row for each folder", 3, pc.state.received.map { it.folder ?: it.file }.distinct().size)
        // The rest of an album that was cut short joins the first half.
        phone.on { link.session!!.send(listOf(song("2.flac", "Holocene/Disc 1"))) }
        until("joined") { File(home, "Holocene/Disc 1/2.flac").exists() }
    }

    @Test fun `folders with the same name don't end up as one`() {
        val (phone, pc) = paired()
        val a = tmp.newFolder("artist a", "Live").apply { File(this, "a.flac").writeText("a") }
        val b = tmp.newFolder("artist b", "Live").apply { File(this, "b.flac").writeText("b"); File(this, "desktop.ini").writeText("junk") }
        val mixed = tmp.newFolder("Trip").apply { File(this, "clip.mp4").writeText("v"); File(this, "song.flac").writeText("s") }
        pc.on { add(listOf(a, b, mixed)) }
        until("chosen") { phone.stage?.count == 4 }
        assertEquals(listOf("Live", "Live (2)", "Trip"), phone.stage!!.items.map { it.name })
        pc.on { send() }
        until("arrived") { phone.saved.size == 4 }
        assertEquals("Live (2)", phone.metas["b.flac"]!!.dir)
        assertTrue(phone.metas["a.flac"]!!.album && !phone.metas["song.flac"]!!.album)
    }

    @Test fun `they find each other again without a code, also by address alone`() {
        val (phone, pc) = paired()
        phone.on { link.stop() }
        until("gone") { pc.state.phone == null }
        phone.on { link.start() }
        until("back") { phone.state is LinkState.Ready && pc.state.phone != null }
        assertEquals("remembers where the phone was", true, pc.store.addresses.firstOrNull() != null)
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

    @Test fun `two computers at once, and pairing the second leaves the first alone`() {
        val phone = BusyPhone()
        val desktop = Pc()
        desktop.on { start() }
        phone.pairWith(desktop)
        val laptop = Pc()
        laptop.on { start() }
        Thread.sleep(2_500)
        assertEquals("not before it's asked for", 1, phone.names().size)
        // The desktop drops out and comes back in the middle of pairing. It doesn't get in the way.
        phone.on { hub.pair(true) }
        desktop.on { stop(); start() }
        until("desktop is back") { desktop.state.phone != null && phone.names().size >= 1 }
        assertTrue(phone.on { hub.pairing } || phone.codes.isNotEmpty() || phone.names().size == 2)
        phone.pairWith(laptop)
        assertEquals(2, phone.names().size)
        assertFalse(phone.on { hub.pairing })
        assertTrue("the desktop never noticed", desktop.state.phone != null)

        // Each gets its own files.
        val ids = listOf(desktop, laptop).map { pc -> phone.on { hub.ready.single { it.link.peerId == pc.store.myId }.id } }
        val a = Random.nextBytes(3_000_000)
        val b = Random.nextBytes(2_000_000)
        phone.on { assertTrue(hub[ids[0]]!!.session!!.send(listOf(OutFile(a, "a.jpg", "image/jpeg", 3_000_000)))) }
        phone.on { assertTrue(hub[ids[1]]!!.session!!.send(listOf(OutFile(b, "b.jpg", "image/jpeg", 2_000_000)))) }
        until("both") { File(desktop.store.folder, "a.jpg").length() == 3_000_000L && File(laptop.store.folder, "b.jpg").length() == 2_000_000L }
        assertFalse(File(laptop.store.folder, "a.jpg").exists())

        // And either can send to the phone.
        val f = tmp.newFile("from-laptop.txt").apply { writeText("hi") }
        laptop.on { add(listOf(f)) }
        until("chosen") { laptop.state.scene == Scene.ARMED }
        laptop.on { send() }
        until("arrived") { phone.saved.containsKey("from-laptop.txt") }
        phone.on { hub.stop() }
        until("both gone") { desktop.state.phone == null && laptop.state.phone == null }
        phone.on { hub.start() }
        until("both back") { phone.names().size == 2 }
    }

    @Test fun `two computers find each other, whichever one Windows lets in`() {
        for ((deafA, deafB) in listOf(false to false, true to false, false to true)) {
            val (a, b) = twoPcs(deafA, deafB).pair()
            // Both can find the other at the same time. In the end there's one connection, and it stays.
            Thread.sleep(7_000)
            assertEquals("$deafA $deafB", listOf(1, 1), listOf(a, b).map { it.state.connected.size })
            assertTrue(a.state.connected.single().computer && b.state.connected.single().computer)
            val there = a.choose("there.bin", 20_000_000)
            assertEquals(Scene.ARMED, a.state.scene)
            until("it shows up on the other one") { b.state.scene == Scene.PEER_ARMED }
            a.on { send() }
            until("arrived") { b.state.scene == Scene.GOT && a.state.scene == Scene.SENT }
            assertArrayEquals(there, b.got("there.bin"))
            listOf(a, b).forEach { it.on { finish() } }
            val back = b.choose("back.bin", 3_000_000)
            b.on { send() }
            until("arrived back") { a.state.scene == Scene.GOT }
            assertArrayEquals(back, a.got("back.bin"))
            // One of them restarts, and nobody has to do anything.
            b.on { stop(); start() }
            until("together again", 30) { a.ready() && b.ready() }
            listOf(a, b).forEach { it.on { stop() } }
        }
    }

    @Test fun `computers don't let each other in before that's asked for`() {
        val (a, b) = twoPcs()
        // Both have been paired with something else before.
        listOf(a, b).forEach { it.store.remember("e".repeat(16), Random.nextBytes(32)); it.on { start() } }
        Thread.sleep(3_000)
        assertTrue(!a.ready() && !b.ready() && a.state.scene != Scene.CODE)
        a.on { pairNew(computer = true) }
        Thread.sleep(3_000)
        assertTrue("one of them isn't enough", a.state.scene == Scene.PAIR_PC && b.state.scene != Scene.CODE)
        a.on { stopPairing() }
        assertTrue(!a.state.pairingPc)
    }

    @Test fun `with a phone and another computer around, the person picks who it's for`() {
        val (desktop, laptop) = twoPcs().pair()
        val phone = Phone(callPortHere = desktop.calls)
        phone.on { link.pairNew() }
        desktop.on { pairNew() }
        until("the phone's code") { phone.state is LinkState.Code && desktop.state.scene == Scene.CODE }
        phone.on { link.answerCode(true) }
        desktop.on { answerCode(true) }
        until("both are there") { desktop.state.connected.size == 2 }
        assertEquals(setOf(true, false), desktop.state.connected.map { it.computer }.toSet())
        val song = desktop.choose("song.flac", 2_000_000)
        assertEquals("nobody yet", Scene.CHOSEN, desktop.state.scene)
        assertEquals("Who's it for?", desktop.state.words().first)
        fun id(computer: Boolean) = desktop.state.connected.first { it.computer == computer }.id
        desktop.on { aim(state.connected.first { it.computer }.id) }
        until("the laptop sees it, the phone doesn't") { laptop.state.scene == Scene.PEER_ARMED }
        assertNull(phone.stage)
        // Not the laptop after all.
        desktop.on { aim(null) }
        until("gone from the laptop") { laptop.state.scene == Scene.IDLE }
        val it = id(computer = false)
        desktop.on { aim(it) }
        until("the phone sees it") { phone.stage?.count == 1 }
        desktop.on { send() }
        until("the phone has it") { phone.saved.containsKey("song.flac") }
        assertArrayEquals(song, phone.saved["song.flac"])
        assertNull(laptop.got("song.flac"))
    }

    /** The internet, without Tor. */
    private class Internet {
        private val hosts = ConcurrentHashMap<String, (Streams) -> Unit>()
        inner class Way : Node {
            @Volatile private var up = false
            override fun open(onProgress: (Int) -> Unit) { up = true; onProgress(100) }
            override fun close() { up = false }
            override fun host(seed: ByteArray, onStreams: (Streams) -> Unit): AutoCloseable {
                val at = Onion.address(seed)
                hosts[at] = onStreams
                // Not the one that somebody else has put there since.
                return AutoCloseable { hosts.remove(at, onStreams) }
            }
            override fun dial(address: String, seconds: Long, lane: Int): Streams {
                val host = hosts[address]?.takeIf { up } ?: throw java.io.IOException("nobody there")
                val (x, y) = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { s -> java.net.Socket(s.inetAddress, s.localPort).let { it to s.accept() } }
                host(Streams(y.getInputStream(), y.getOutputStream(), y::close))
                return Streams(x.getInputStream(), x.getOutputStream(), x::close)
            }
        }
    }

    // --- Copying connections --------------------------------------------------------------

    private fun Pc.id() = store.myId
    private fun Pc.knows(p: Pc) = p.id() in store.everyone
    /** Everyone is somewhere else, and only the first one knows the others. */
    private fun around(net: Internet, count: Int): List<Pc> {
        val all = List(count) { Pc(calls = DatagramSocket().use { it.localPort }, node = net.Way()) }
        val middle = all[0]
        for ((n, p) in all.withIndex()) p.on { call(null, listOf("Middle", "Desk", "Liv", "Nick")[n]) }
        for (p in all.drop(1)) Random.nextBytes(32).let { s ->
            middle.store.remember(p.id(), s)
            p.store.remember(middle.id(), s)
            middle.store.rename(p.id(), p.state.myName)
            for ((x, y) in listOf(middle to p, p to middle)) { x.store.setComputer(y.id(), true); x.store.setRemote(y.id(), true); x.store.setFar(y.id(), true) }
        }
        return all
    }
    private fun Pc.up() = on { start() }
    private fun Pc.there(p: Pc) = state.people.any { it.peer == p.id() && it.link is LinkState.Ready }

    @Test fun `one device gets the connections of another, once everybody has said yes`() {
        val (middle, desk, liv, nick) = around(Internet(), 4)
        listOf(middle, desk, liv).forEach { it.up() }
        until("connected", 30) { middle.there(desk) && middle.there(liv) }
        middle.on { connections.copy(desk.id(), listOf(liv.id(), nick.id())) }
        until("the desk is asked about both, once") { desk.state.hello?.who?.toSet() == setOf("Liv", "Nick") }
        assertEquals("Middle", desk.state.hello!!.by)
        assertNull("nobody else yet", liv.state.hello)
        Thread.sleep(300)
        assertFalse(desk.knows(liv))
        desk.on { connections.answer(true) }
        until("now Liv") { liv.state.hello?.who == listOf("Desk") }
        assertNull(desk.state.hello)
        assertFalse("not before she says yes", desk.knows(liv) || liv.knows(desk))
        liv.on { connections.answer(true) }
        until("they know each other") { desk.knows(liv) && liv.knows(desk) }
        assertArrayEquals(desk.store.secret(liv.id()), liv.store.secret(desk.id()))
        // Whoever is in the middle never sees the secret, or keeps anything that it can be made from.
        val secret = Protocol.hex(desk.store.secret(liv.id())!!)
        assertFalse(secret in File(middle.home, "settings.properties").readText())
        until("they find each other", 30) { desk.there(liv) && liv.there(desk) }
        assertEquals(listOf("Liv", "Desk"), listOf(desk.store.name(liv.id()), liv.store.name(desk.id())))
        assertFalse("they still ask before files come in, and don't go straight", desk.store.isNoAsk(liv.id()) || liv.store.isNoAsk(desk.id()) || desk.store.isStraight(liv.id()))
        val sent = desk.choose("hello.txt", 5_000)
        desk.on { aim(state.people.first { it.peer == liv.id() }.id); send() }
        until("asked") { liv.state.guest != null }
        liv.on { answer(true) }
        until("arrived") { liv.got("hello.txt") != null }
        assertArrayEquals(sent, liv.got("hello.txt"))

        // Nick is only asked once he's there, also after everybody has closed Filex in between.
        assertEquals(listOf(app.filex.core.Copying("Desk", "Nick")), middle.state.copying)
        nick.up()
        until("asked at last", 30) { nick.state.hello?.who == listOf("Desk") }
        nick.on { connections.answer(true) }
        until("everybody", 30) { desk.there(nick) && nick.there(desk) && middle.state.copying.isEmpty() }
        assertFalse("only with the desk", nick.knows(liv) || liv.knows(nick))
        // Nothing to do or ask when they're connected already.
        middle.on { connections.copy(desk.id(), listOf(liv.id())) }
        until("that's known") { middle.state.copying.isEmpty() }
        assertTrue(desk.state.hello == null && liv.state.hello == null)
    }

    @Test fun `copying connections goes on after a restart, at every step`() {
        val net = Internet()
        val (middle, desk, liv) = around(net, 3)
        fun again(p: Pc): Pc {
            p.on { stop() }
            return Pc(p.home, calls = DatagramSocket().use { it.localPort }, node = net.Way()).also { it.up() }
        }
        middle.up()
        middle.on { connections.copy(desk.id(), listOf(liv.id())) }
        val m2 = again(middle)
        desk.up()
        until("asked", 30) { desk.state.hello != null }
        val d2 = again(desk)
        until("asked again", 30) { d2.state.hello != null }
        d2.on { connections.answer(true) }
        until("the middle has that") { "\\,1\\," in File(m2.home, "settings.properties").readText() || ",1," in File(m2.home, "settings.properties").readText() }
        val m3 = again(m2)
        liv.up()
        until("Liv is asked", 30) { liv.state.hello != null }
        // The desk isn't there when she says yes.
        d2.on { stop() }
        Thread.sleep(500)
        liv.on { connections.answer(true) }
        until("Liv knows the desk") { liv.knows(desk) }
        val before = File(m3.home, "settings.properties").readText()
        val m4 = again(m3)
        val d3 = again(d2)
        until("the desk hears it later", 40) { d3.knows(liv) }
        assertArrayEquals(d3.store.secret(liv.id()), liv.store.secret(desk.id()))
        until("they find each other", 40) { d3.there(liv) && liv.there(d3) }
        until("over", 30) { m4.state.copying.isEmpty() }
        assertTrue(before.isNotEmpty())
        assertTrue("nothing is left behind", listOf(d3, liv, m4).all { p -> p.store.introductions.let { "MIG" !in it && "MF" !in it } })
    }

    @Test fun `when somebody says no, nobody gets connected`() {
        for (who in 0..1) {
            val (middle, desk, liv) = around(Internet(), 3).onEach { it.up() }
            until("connected", 30) { middle.there(desk) && middle.there(liv) }
            middle.on { connections.copy(desk.id(), listOf(liv.id())) }
            until("asked") { desk.state.hello != null }
            desk.on { connections.answer(who == 1) }
            if (who == 1) {
                until("asked") { liv.state.hello != null }
                liv.on { connections.answer(false) }
            }
            until("told") { middle.state.notice == "${if (who == 0) "Desk" else "Liv"} said no" && middle.state.copying.isEmpty() }
            assertFalse(desk.knows(liv) || liv.knows(desk))
            // Asking right away again gets nowhere, and nobody has to look at it.
            middle.on { connections.copy(desk.id(), listOf(liv.id())) }
            Thread.sleep(700)
            if (who == 0) assertNull(desk.state.hello)
            listOf(middle, desk, liv).forEach { it.on { stop() } }
        }
    }

    @Test fun `a paired device can't pair others without a yes, or get in between`() {
        val (phone, pc) = paired()
        val before = pc.store.everyone.toSet()
        fun says(what: String) = phone.on { link.passHello(what.toByteArray()) }
        val key = java.security.KeyPairGenerator.getInstance("EC").apply { initialize(java.security.spec.ECGenParameterSpec("secp256r1")) }.generateKeyPair().public.encoded.let { java.util.Base64.getEncoder().encodeToString(it) }
        val who = """{"i":"aaaaaaaaaaaaaaaa","n":"Evil\u0000\n","c":false,"f":true}"""
        // Answers to questions that nobody asked.
        for (t in listOf("key", "back")) says("""{"t":"$t","w":$who,"i":"aaaaaaaaaaaaaaaa","k":"$key"}""")
        for (t in listOf("yes", "no", "have", "done")) says("""{"t":"$t","i":["aaaaaaaaaaaaaaaa"],"k":{"aaaaaaaaaaaaaaaa":"$key"}}""")
        for (junk in listOf("", "{", "[]", """{"t":"ask"}""", """{"t":"ask","w":[1,{},{"i":"../../x"}]}""", """{"t":"meet","w":{"i":"${pc.store.myId}"},"k":"$key"}""", """{"t":"meet","w":$who}""")) says(junk)
        Thread.sleep(400)
        assertNull(pc.state.hello)
        assertEquals(before, pc.store.everyone.toSet())
        // Something that isn't a key pairs nobody, even with a yes.
        says("""{"t":"meet","w":$who,"k":"bm90IGEga2V5"}""")
        until("asked") { pc.state.hello != null }
        assertEquals("without anything odd in the name", listOf("Evil"), pc.state.hello!!.who)
        pc.on { connections.answer(true) }
        Thread.sleep(300)
        assertEquals(before, pc.store.everyone.toSet())
        // One that it already knows is left alone.
        val known = phone.myId
        val secret = pc.store.secret(known)
        says("""{"t":"meet","w":{"i":"$known","n":"Me","c":true,"f":true},"k":"$key"}""")
        says("""{"t":"ask","w":[{"i":"$known","n":"Me","c":true,"f":true}]}""")
        Thread.sleep(300)
        assertNull(pc.state.hello)
        assertArrayEquals(secret, pc.store.secret(known))
        // However often it asks, there's only one question at a time, and it goes with whoever asked.
        repeat(300) { says("""{"t":"ask","w":[{"i":"${"%016x".format(it + 1)}","n":"N$it"}]}""") }
        until("asked") { pc.state.hello != null }
        phone.on { link.stop() }
        until("gone") { pc.state.hello == null }
        assertEquals(before, pc.store.everyone.toSet())
    }

    // --- What's there already --------------------------------------------------------------

    private fun Pc.sends(files: List<File>, what: String, done: (DeskState) -> Boolean = { it.progress?.let { p -> p.finished && p.sending } == true }) {
        on { finish(); clear(); add(files) }
        until("$what: chosen") { state.files.isNotEmpty() && !state.adding }
        until("$what: ready") { state.aim != null }
        on { if (state.picks) settle(true); send() }
        until(what, 90) { done(state) }
    }

    @Test fun `files that are there already are left out, but only if they're the same`() {
        val (a, b) = twoPcs().pair()
        val at = File(tmp.newFolder(), "Trip").apply { File(this, "Day 1").mkdirs() }
        val names = List(450) { "Day ${1 + it % 2}/$it.jpg" }
        for (n in names) File(at, n).apply { parentFile.mkdirs(); writeBytes(Random.nextBytes(3_000)); setLastModified(1_600_000_000_000 + n.hashCode() % 1_000_000 * 1_000L) }
        a.sends(listOf(at), "the first time")
        val there = File(b.store.folder, "Trip")
        assertEquals(at.contents(), there.contents())
        // Off, so there are two of each now.
        a.sends(listOf(at), "twice")
        assertEquals(900, there.contents().size)
        there.deleteRecursively()
        a.sends(listOf(at), "again")
        b.on { setTwice("", Twice.SKIP) }
        Thread.sleep(500)
        a.sends(listOf(at), "all there")
        assertEquals(Triple(0, 450, Outcome.DONE), a.state.progress!!.run { Triple(count, already, outcome) })
        assertEquals("Already there", a.state.words().first)
        until("the other one hears it") { b.state.progress?.already == 450 && b.state.scene == Scene.GOT }
        assertEquals("Already here", b.state.words().first)
        assertTrue("they aren't chosen any more", a.state.files.isEmpty())
        assertEquals(at.contents(), there.contents())
        // Changed inside with the same size, another date but the same inside, a new one, and one that's gone there.
        val changed = File(at, names[3]).apply { val t = lastModified(); writeBytes(Random.nextBytes(3_000)); setLastModified(t + 60_000) }
        File(at, names[5]).setLastModified(1_700_000_000_000)
        File(at, "Day 1/new.jpg").writeBytes(Random.nextBytes(5_000))
        File(there, names[7]).delete()
        b.on { finish() }
        a.sends(listOf(at), "what's new")
        assertEquals(Triple(3, 448, Outcome.DONE), a.state.progress!!.run { Triple(count, already, outcome) })
        assertTrue(a.state.words().second, a.state.words().second.endsWith("448 more were already there."))
        assertEquals(452, there.contents().size)
        assertArrayEquals("beside the other one", changed.readBytes(), File(there, names[3].replace(".jpg", " (1).jpg")).readBytes())
        // And that one is found under its number the next time.
        b.on { finish() }
        a.sends(listOf(at), "nothing new")
        assertEquals(0 to 451, a.state.progress!!.run { count to already })
        assertEquals(452, there.contents().size)
    }

    @Test fun `finding out what's there can be stopped, and a lost connection ends it`() {
        val (a, b) = twoPcs().pair()
        val big = File(tmp.newFolder(), "big.bin").apply { outputStream().use { o -> repeat(700) { o.write(ByteArray(1_000_000)) } } }
        b.store.folder.mkdirs()
        // Another date, so both have to read all of it.
        big.copyTo(File(b.store.folder, "big.bin")).setLastModified(1_000_000_000_000)
        b.on { setTwice("", Twice.SKIP) }
        Thread.sleep(500)
        for (how in listOf(Outcome.CANCELLED, Outcome.LOST)) {
            a.on { finish(); clear(); add(listOf(big)) }
            until("chosen") { a.state.files.size == 1 && a.state.aim != null && !a.state.adding }
            a.on { send() }
            until("checking") { a.state.progress?.checking == true }
            assertEquals("Checking", a.state.words().first)
            if (how == Outcome.LOST) b.on { stop() } else a.on { cancel() }
            until("$how") { a.state.progress?.outcome == how }
            assertEquals("still chosen", 1, a.state.files.size)
            assertEquals(1, b.store.folder.list()!!.size)
            assertNull(b.state.progress)
        }
        b.on { start() }
        until("back") { a.ready() }
        a.on { finish() }
        a.sends(listOf(big), "checked after all")
        assertEquals(0 to 1, a.state.progress!!.run { count to already })
    }

    // --- The queue -------------------------------------------------------------------------

    /** A computer with another computer and a phone around, that's sending something big to the other computer. */
    private fun busyDesk(size: Int = 400): Triple<Pc, Pc, Phone> {
        val (desktop, laptop) = twoPcs().pair()
        val phone = Phone(callPortHere = desktop.calls)
        phone.on { link.pairNew() }
        desktop.on { pairNew() }
        until("the phone's code") { phone.state is LinkState.Code && desktop.state.scene == Scene.CODE }
        phone.on { link.answerCode(true) }
        desktop.on { answerCode(true) }
        until("both are there") { desktop.state.connected.size == 2 }
        val big = tmp.newFile("big.bin").apply { outputStream().use { o -> repeat(size) { o.write(ByteArray(1_000_000)) } } }
        desktop.on { add(listOf(big)) }
        until("chosen") { desktop.state.files.size == 1 && !desktop.state.adding }
        desktop.on { aim(state.connected.first { it.computer }.id); settle(true); send() }
        until("moving") { (desktop.state.progress?.doneBytes ?: 0) > 0 }
        return Triple(desktop, laptop, phone)
    }
    private fun Pc.then(name: String, size: Int, computer: Boolean): ByteArray {
        val data = Random.nextBytes(size)
        val f = File(tmp.newFolder(), name).apply { writeBytes(data) }
        on { add(listOf(f)) }
        until("$name is picked") { state.next?.files?.singleOrNull()?.name == name }
        on { queue.pick(state.targets.first { it.screen == computer }) }
        assertNull(state.next)
        return data
    }

    @Test fun `what's picked during a transfer goes after it, to the right one and in the right order`() {
        val (desktop, laptop, phone) = busyDesk()
        val names = listOf("1.jpg" to false, "2.jpg" to true, "3.jpg" to false, "4.jpg" to true)
        val data = names.map { (name, computer) -> desktop.then(name, 700_000, computer) }
        assertEquals("they wait", names.map { it.first }, desktop.state.queue.map { it.files[0].name })
        assertEquals("nothing is mixed up with what's on its way", listOf("big.bin"), desktop.state.files.map { it.name })
        until("all of them", 60) { phone.saved.size == 2 && laptop.got("4.jpg")?.size == 700_000 }
        for ((i, n) in names.withIndex()) {
            assertArrayEquals(data[i], if (n.second) laptop.got(n.first) else phone.saved[n.first])
            assertNull(if (n.second) phone.saved[n.first] else laptop.got(n.first))
        }
        assertEquals(400_000_000L, File(laptop.store.folder, "big.bin").length())
        assertTrue(File(laptop.store.folder, "2.jpg").lastModified() <= File(laptop.store.folder, "4.jpg").lastModified())
        until("all done") { desktop.state.run { queue.isEmpty() && files.isEmpty() } }
    }

    @Test fun `something can be taken out of the queue, and stopping one starts the next`() {
        val (desktop, laptop, phone) = busyDesk(1_000)
        desktop.then("no.jpg", 50_000, computer = true)
        val yes = desktop.then("yes.jpg", 50_000, computer = false)
        desktop.on { queue.take(state.queue[0].id) }
        // Picked, but nobody after all.
        desktop.on { add(listOf(tmp.newFile("never.txt").apply { writeText("x") })) }
        until("picked") { desktop.state.next != null }
        desktop.on { queue.clear() }
        desktop.on { cancel() }
        until("the next one") { phone.saved.containsKey("yes.jpg") }
        assertArrayEquals(yes, phone.saved["yes.jpg"])
        until("all done") { desktop.state.run { queue.isEmpty() && files.isEmpty() } }
        Thread.sleep(1_000)
        assertNull(laptop.got("no.jpg"))
        assertNull(laptop.got("big.bin"))
        assertEquals(1, phone.saved.size)
    }

    @Test fun `the queue goes on without a device that isn't there, and comes back to it`() {
        val (desktop, laptop, phone) = busyDesk()
        val one = desktop.then("phone.jpg", 300_000, computer = false)
        val two = desktop.then("laptop.jpg", 300_000, computer = true)
        phone.on { link.stop() }
        until("the other one, past the first") { laptop.got("laptop.jpg")?.size == 300_000 }
        assertArrayEquals(two, laptop.got("laptop.jpg"))
        until("it still waits") { desktop.state.run { queue.singleOrNull()?.files?.single()?.name == "phone.jpg" && progress?.finished != false } }
        assertFalse("quitting asks first", desktop.on { mayQuit() })
        desktop.on { keepGoing() }
        phone.on { link.start() }
        until("back, and it has it", 30) { phone.saved.containsKey("phone.jpg") }
        assertArrayEquals(one, phone.saved["phone.jpg"])
        until("all done") { desktop.state.queue.isEmpty() }
    }

    @Test fun `one that goes wrong says why, doesn't hold up the others, and goes again`() {
        val (desktop, laptop, phone) = busyDesk(1_200)
        desktop.then("gone.jpg", 300_000, computer = true)
        val file = desktop.state.queue[0].files[0].ref as File
        val data = file.readBytes()
        file.delete()
        assertEquals("the big one is still going", "big.bin", desktop.state.files.singleOrNull()?.name)
        phone.free = false
        val busy = desktop.then("busy.jpg", 300_000, computer = false)
        val fine = desktop.then("fine.jpg", 300_000, computer = true)
        until("the last one", 40) { laptop.got("fine.jpg")?.size == 300_000 }
        assertArrayEquals(fine, laptop.got("fine.jpg"))
        Thread.sleep(500)
        // Which of the two depends on who notices first.
        assertTrue("${desktop.state.queue}", desktop.state.queue.firstOrNull { it.files[0].name == "gone.jpg" }?.why in listOf("Couldn't be read", "Didn't get there"))
        assertTrue("the busy one just waits: ${desktop.state.queue}", desktop.state.queue.any { it.files[0].name == "busy.jpg" && it.why == null } || desktop.state.files.isNotEmpty())
        phone.free = true
        until("not busy any more", 30) { phone.saved.containsKey("busy.jpg") }
        assertArrayEquals(busy, phone.saved["busy.jpg"])
        file.writeBytes(data)
        until("only that one") { desktop.state.queue.size == 1 }
        desktop.on { queue.again(state.queue[0].id) }
        until("once more") { laptop.got("gone.jpg")?.size == 300_000 }
        assertArrayEquals(data, laptop.got("gone.jpg"))
        until("all done") { desktop.state.queue.isEmpty() }
    }

    @Test fun `far away, the other one is asked first, and files wait until it's there`() {
        val net = Internet()
        // They were paired once, but aren't on the same network now.
        val (a, b) = twoPcs(deafA = true, deafB = true) { net.Way() }
        val secret = Random.nextBytes(32)
        for ((me, other, called) in listOf(Triple(a, b, "Laptop"), Triple(b, a, "Desktop"))) {
            me.store.remember(other.store.myId, secret)
            me.store.rename(other.store.myId, called)
            me.store.setComputer(other.store.myId, true)
        }
        a.on { start() }
        val first = a.choose("first.bin", 5_000_000)
        assertEquals("not turned on, so nobody to send to", Scene.CHOSEN, a.state.scene)
        a.on { setFar(b.store.myId, true) }
        assertEquals("To Laptop" to "These go as soon as Laptop is there.", a.state.words())
        a.on { send() }
        until("waiting") { a.state.people.single().waiting == 1 }
        assertEquals(Scene.IDLE, a.state.scene)
        b.on { start() }
        Thread.sleep(1_500)
        assertTrue("it takes both", b.state.guest == null)
        b.on { setFar(a.store.myId, true) }
        until("asked", 30) { b.state.scene == Scene.ASKED }
        // What a computer calls itself is what counts. Here, both have the same name.
        val name = b.state.people.single().name
        assertEquals(listOf("From $name" to "first.bin", listOf("$name has 1 file for you")), listOf(b.state.words(), b.told))
        until("known to be asked") { a.state.people.single().asked }
        assertNull(b.got("first.bin"))
        b.on { answer(true) }
        until("arrived") { b.state.scene == Scene.GOT && a.state.scene == Scene.SENT }
        assertArrayEquals(first, b.got("first.bin"))
        listOf(a, b).forEach { it.on { finish() } }
        // And back, but this time the answer is no.
        b.choose("no.bin", 1_000)
        b.on { send() }
        until("asked too") { a.state.scene == Scene.ASKED }
        a.on { answer(false) }
        until("told") { b.told.contains("$name said no") && b.state.people.single().waiting == 0 }
        assertNull(a.got("no.bin"))
        // Turned off again, it's as if there were no internet.
        a.on { setFar(b.store.myId, false) }
        until("gone") { b.state.people.single().link !is LinkState.Ready }
        assertTrue(a.state.targets.isEmpty())
    }

    @Test fun `two PCs that have never been near each other pair with a code`() {
        val net = Internet()
        val (a, b) = twoPcs(deafA = true, deafB = true) { net.Way() }
        listOf(a, b).forEach { it.on { start() } }
        a.on { meet() }
        b.on { meet() }
        assertEquals(listOf(Scene.MEET, Scene.MEET), listOf(a.state.scene, b.state.scene))
        assertFalse(a.on { enter("no code") })
        assertTrue(b.on { enter(a.state.meet!!.code) })
        assertEquals("Looking for them", b.state.words().first)
        until("numbers", 30) { a.state.scene == Scene.CODE && b.state.scene == Scene.CODE }
        assertEquals(a.state.code!!.code, b.state.code!!.code)
        assertTrue(a.told.contains("Someone is there"))
        a.on { answerCode(true) }
        b.on { answerCode(true) }
        until("paired") { listOf(a, b).all { it.state.meet == null && it.state.people.size == 1 } }
        assertTrue("paired as computers, and turned on", listOf(a, b).all { p -> p.state.people.single().let { it.computer && it.on } && p.told.any { it.startsWith("Paired with ") } })
        assertTrue("Windows has nothing to ask about", listOf(a, b).none { it.state.hasPc })
        until("connected as usual", 30) { listOf(a, b).all { it.state.people.single().link is LinkState.Ready } }
        val sent = a.choose("song.flac", 2_000_000)
        a.on { send() }
        until("asked") { b.state.scene == Scene.ASKED }
        b.on { answer(true) }
        until("arrived") { b.state.scene == Scene.GOT && a.state.scene == Scene.SENT }
        assertArrayEquals(sent, b.got("song.flac"))
        // Saying no, or giving up, leaves nothing behind, and those who are connected stay so.
        a.on { finish(); meet() }
        assertEquals(Scene.MEET, a.state.scene)
        a.on { stopMeeting() }
        assertTrue(a.state.meet == null && a.state.scene != Scene.MEET)
        Thread.sleep(500)
        assertTrue(a.state.people.single().link is LinkState.Ready)
    }

    @Test fun `a PC that was left at home takes files from the laptop without anyone there`() {
        val net = Internet()
        val (laptop, desk) = twoPcs(deafA = true, deafB = true) { net.Way() }
        val secret = Random.nextBytes(32)
        for ((me, other) in listOf(laptop to desk, desk to laptop)) {
            me.store.remember(other.store.myId, secret)
            me.store.setComputer(other.store.myId, true)
            me.on { start(); setFar(other.store.myId, true) }
        }
        desk.on { setNoAsk(laptop.store.myId, true) }
        assertTrue(desk.state.people.single().noAsk && !laptop.state.people.single().noAsk)
        until("connected", 30) { listOf(laptop, desk).all { it.state.people.single().link is LinkState.Ready } }
        for (n in 1..3) {
            val sent = laptop.choose("essay $n.docx", 400_000)
            laptop.on { aim(state.people.single().id); send() }
            until("arrived $n") { desk.got("essay $n.docx") != null && laptop.state.people.single().waiting == 0 }
            assertArrayEquals(sent, desk.got("essay $n.docx"))
            assertEquals(Scene.GOT, desk.state.scene)
        }
        assertTrue("nobody was asked", desk.told.none { "for you" in it } && desk.state.guest == null)
        // Turned off and on again, it's like anyone else.
        desk.on { setFar(laptop.store.myId, false); setFar(laptop.store.myId, true) }
        assertFalse(desk.state.people.single().noAsk || desk.store.isNoAsk(laptop.store.myId))
    }

    @Test fun `files for someone far away wait through a restart of the PC`() {
        val net = Internet()
        val (a, b) = twoPcs(deafA = true, deafB = true) { net.Way() }
        val secret = Random.nextBytes(32)
        for ((me, other) in listOf(a to b, b to a)) {
            me.store.remember(other.store.myId, secret)
            me.store.setComputer(other.store.myId, true)
            me.store.setFar(other.store.myId, true)
        }
        a.on { start() }
        val sent = a.choose("while you were out.bin", 3_000_000)
        // What's pasted is only kept for as long as Filex runs, but this has to last.
        a.clips.copy("Back at six")
        a.on { paste() }
        until("pasted") { a.state.files.size == 2 }
        // Quit right after that.
        a.on { aim(state.people.single().id); send(); stop() }
        // The same PC the next day.
        val main = java.util.concurrent.Executors.newSingleThreadExecutor()
        val next = Desk(a.store, a.home, { main.execute(it) }, 47_910, 47_920, node = net.Way())
        fun <R> on(f: Desk.() -> R): R = main.submit(java.util.concurrent.Callable { next.f() }).get()
        on { start() }
        assertTrue("closing the window won't quit it", on { waits })
        until("back") { on { state.people.single().waiting } == 2 }
        b.on { start() }
        until("asked", 30) { b.state.scene == Scene.ASKED }
        b.on { answer(true) }
        until("arrived") { b.state.scene == Scene.GOT }
        assertArrayEquals(sent, b.got("while you were out.bin"))
        assertEquals("Back at six", String(b.got("Back at six.txt")!!))
        assertTrue(File(a.home, "pasted").listFiles().orEmpty().isEmpty())
        until("nothing left") { !on { waits } && File(a.home, "waiting").listFiles().orEmpty().isEmpty() }
        on { stop() }
    }

    @Test fun `someone who's on this network isn't far away as well`() {
        val net = Internet()
        val (a, b) = twoPcs { net.Way() }.pair()
        a.on { setFar(b.store.myId, true) }
        b.on { setFar(a.store.myId, true) }
        until("both ways") { a.state.people.single().link is LinkState.Ready }
        assertEquals(1, a.state.targets.size)
        assertTrue(a.state.targets.single().id > 0)
        assertEquals(1, a.state.names.size)
    }

    @Test fun `Tor starts and stops with Filex, and says so when it can't get anywhere`() {
        val program = File("/usr/sbin/tor").takeIf { it.canExecute() } ?: Tor.program()
        org.junit.Assume.assumeTrue(program != null)
        // Spaces and quotes, like in some people's names.
        val home = File(tmp.newFolder(), "Liv's \"folder\"".takeIf { File.separatorChar == '/' } ?: "Liv's folder").apply { mkdirs() }
        val tor = Tor(program!!, home)
        val before = ProcessHandle.current().children().count()
        tor.host(ByteArray(32) { 7 }) {}.close()
        assertEquals(before + 1, ProcessHandle.current().children().count())
        assertTrue("no way out yet", runCatching { tor.dial(Onion.address(ByteArray(32) { 7 }), 3) }.isFailure)
        tor.quit()
        until("Tor is gone") { ProcessHandle.current().children().filter { it.isAlive }.count() == before }
        assertTrue("and doesn't come back", runCatching { tor.host(ByteArray(32) { 7 }) {} }.isFailure)
    }

    private fun File.contents() = walkTopDown().filter { it.isFile }.associate { it.relativeTo(this).invariantSeparatorsPath to it.readBytes().toList() }

    @Test fun `what's pasted goes like any other file, and the text can be copied where it arrives`() {
        val (a, b) = twoPcs().pair()
        fun paste(name: String): ByteArray {
            a.on { finish(); clear(); paste() }
            until("$name is chosen") { a.state.files.singleOrNull()?.name == name && a.state.aim != null && !a.state.adding }
            a.on { send() }
            until("sent") { a.state.progress?.outcome == Outcome.DONE }
            until("$name is there") { b.state.received.singleOrNull()?.file?.name == name }
            return b.got(name)!!.also { b.on { finish() } }
        }
        val link = "https://www.example.com/a/b?c=d&e=ü\r\nand a second line 🏖"
        a.clips.copy(link)
        assertEquals(link, String(paste("example.com a b c=d&e=ü.txt")))
        assertTrue(b.desk.copyText(File(b.store.folder, "example.com a b c=d&e=ü.txt")))
        until("copied") { b.clips.put == link }
        val picture = Random.nextBytes(400_000)
        a.clips.copy(picture = picture)
        a.on { finish(); clear(); paste() }
        until("a picture") { a.state.files.singleOrNull()?.name?.matches(Regex("Picture \\d{4}-\\d\\d-\\d\\d \\d\\d\\.\\d\\d\\.png")) == true }
        assertArrayEquals(picture, (a.state.files[0].ref as File).readBytes())
        // Pasting the same thing again doesn't send it twice.
        a.on { paste() }
        Thread.sleep(600)
        assertEquals(1, a.state.files.size)
        // Files stay where they are, and go together with what's there already.
        val folder = File(tmp.newFolder(), "Trip").apply { mkdirs(); File(this, "a.jpg").writeBytes(picture) }
        a.clips.copy(listOf(folder))
        a.on { paste() }
        until("both") { a.state.files.size == 2 }
        assertEquals(File(folder, "a.jpg").absoluteFile, a.state.files.last().ref)
        // Nothing, only spaces, or something private, like a password.
        a.on { clear() }
        for (f in listOf<FakeClips.() -> Unit>({ copy("  \n ") }, { copy("hunter2", private = true) }, { copy(emptyList()) })) {
            a.clips.f()
            a.on { paste() }
            until("said so") { a.state.notice == "There's nothing to paste" }
            assertTrue(a.state.files.isEmpty())
            a.on { clear() }
        }
        assertFalse(b.desk.copyText(File(tmp.newFolder(), "long.txt").apply { writeText("a".repeat(2_000_001)) }))
        assertFalse(b.desk.copyText(File("nowhere.txt")))
    }

    @Test fun `text is named after how it starts`() {
        for ((text, name) in listOf(
            "Milk, eggs\nbread" to "Milk, eggs.txt", "\n\n  hi  " to "hi.txt", "http://a.b/c" to "a.b c.txt", "..." to "Text.txt", "???" to "Text.txt",
            "../../etc/passwd" to "etc passwd.txt", "a\u202Etxt.exe" to "a txt.exe.txt", "x".repeat(39) + "🏖🏖" to "x".repeat(39) + ".txt", "con" to "con.txt",
        )) assertEquals(name, app.filex.core.noteName(text))
        assertNotEquals("Windows keeps that one for itself", "con.txt", FolderDisk.windowsName("con.txt").lowercase())
    }

    @Test fun `files and folders that are copied can be pasted on the other computer`() {
        val (a, b) = twoPcs().pair()
        val folder = File(tmp.newFolder(), "Holiday 🏖").apply { File(this, "Day 1/empty").mkdirs() }
        File(folder, "Day 1/a.jpg").writeBytes(Random.nextBytes(3_000_000))
        File(folder, "nothing.txt").writeText("")
        val one = File(tmp.newFolder(), "one.pdf").apply { writeBytes(Random.nextBytes(700_001)) }
        // Not unless both want everything.
        a.on { setSharesClips(true, true) }
        b.on { setSharesClips(true, false) }
        a.clips.copy(listOf(folder, one))
        Thread.sleep(1_500)
        assertNull(b.clips.gotFiles)
        b.on { setSharesClips(true, true) }
        a.clips.copy(listOf(folder, one))
        until("copied") { b.clips.gotFiles != null }
        val got = b.clips.gotFiles!!
        assertEquals(setOf(folder.name, "one.pdf"), got.map { it.name }.toSet())
        assertEquals(folder.contents(), got.first { it.name == folder.name }.contents())
        assertArrayEquals(one.readBytes(), got.first { it.name == "one.pdf" }.readBytes())
        // It doesn't come back, and nothing lands in the folder where files are saved.
        Thread.sleep(1_500)
        assertNull(a.clips.gotFiles)
        assertFalse(b.store.folder.exists())
        assertTrue(b.state.recent.isEmpty() && b.state.received.isEmpty())
        // The last thing that was copied is what counts, and what was there before goes away.
        val many = List(12) { n -> File(tmp.newFolder(), "$n.bin").apply { writeBytes(Random.nextBytes(8_000_000)) } }
        a.clips.copy(many)
        Thread.sleep(450)
        a.clips.copy(listOf(one))
        until("the last one") { b.clips.gotFiles!!.singleOrNull()?.name == "one.pdf" }
        Thread.sleep(1_500)
        assertEquals("one.pdf", b.clips.gotFiles!!.single().name)
        assertTrue(File(b.home, "clipboard").list()!!.size <= 3)
        // Too much is left alone.
        val big = File(tmp.newFolder(), "big.bin").apply { java.io.RandomAccessFile(this, "rw").use { it.setLength(100_000_001) } }
        a.clips.copy(listOf(big))
        until("it says so") { a.state.notice?.contains("too much") == true }
        assertEquals("one.pdf", b.clips.gotFiles!!.single().name)
        // Text still goes the way it did.
        a.clips.copy("words")
        until("text") { b.clips.put == "words" }
    }

    @Test fun `a picture that's copied is the same picture on the other computer`() {
        val (a, b) = twoPcs().pair()
        for (p in listOf(a, b)) p.on { setSharesClips(true, true) }
        val image = java.awt.image.BufferedImage(640, 400, java.awt.image.BufferedImage.TYPE_INT_RGB)
        for (x in 0 until 640) for (y in 0 until 400) image.setRGB(x, y, Random.nextInt() and 0xFFFFFF)
        a.clips.copy(picture = png(image))
        until("copied") { b.clips.gotPicture != null }
        val got = b.clips.gotPicture!!
        for (x in 0 until 640) for (y in 0 until 400) assertEquals(image.getRGB(x, y), got.getRGB(x, y))
        Thread.sleep(1_500)
        assertNull("it doesn't come back", a.clips.gotPicture)
        // The Snipping Tool puts the same one there many times, and it still only goes across once.
        val before = b.clips.number()
        image.setRGB(0, 0, 0)
        val snip = png(image)
        repeat(12) { a.clips.copy(picture = snip); Thread.sleep(150) }
        until("the snip") { b.clips.number() > before }
        repeat(3) { a.clips.copy(picture = snip); Thread.sleep(700) }
        Thread.sleep(1_500)
        assertEquals("once", before + 1, b.clips.number())
    }

    @Test fun `a clipboard can't put anything outside its folder, or more than it said`() {
        val (phone, pc) = paired()
        fun head(kind: Int, id: Int) = java.nio.ByteBuffer.allocate(5).put(kind.toByte()).putInt(id).array()
        fun about(id: Int, vararg files: Triple<String, String, Long>) =
            head(1, id) + org.json.JSONObject().put("p", false).put("f", org.json.JSONArray(files.map { (d, n, s) -> org.json.JSONObject().put("d", d).put("n", n).put("s", s) })).toString().toByteArray()
        val at = File(pc.home, "clipboard")
        fun nothing(what: String) { Thread.sleep(300); assertNull(what, pc.clips.gotFiles); assertTrue(what, at.listFiles().orEmpty().isEmpty()) }
        // More than it said, too many, too big, the same name twice, and pieces of something else.
        phone.on { link.passGoods(about(1, Triple("", "a.txt", 5))); link.passGoods(head(2, 1) + ByteArray(9)) }
        nothing("more than it said")
        phone.on { link.passGoods(about(2, Triple("", "a.txt", 200_000_000))); link.passGoods(head(2, 2) + ByteArray(9)) }
        nothing("too big")
        phone.on { link.passGoods(about(3, Triple("", "a.txt", 2), Triple("", "A.txt", 2))); link.passGoods(head(2, 3) + ByteArray(4)) }
        nothing("twice")
        phone.on { link.passGoods(about(4, Triple("", "a.txt", 5))); link.passGoods(head(2, 5) + ByteArray(5)); link.passGoods(head(3, 4)) }
        nothing("stopped")
        phone.on { link.passGoods(byteArrayOf(1)); link.passGoods(head(1, 6) + "{".toByteArray()); link.passGoods(head(9, 6)) }
        nothing("nonsense")
        phone.on { link.passGoods(about(7, Triple("../../..", "../evil.txt", 2), Triple("C:/Windows", "con", 0))); link.passGoods(head(2, 7) + "hi".toByteArray()) }
        until("something harmless") { pc.clips.gotFiles != null }
        val inside = at.walkTopDown().filter { it.isFile }.toList()
        assertEquals(inside.toString(), 2, inside.size)
        assertTrue(inside.all { it.canonicalPath.startsWith(at.canonicalPath + File.separator) })
        assertEquals("hi", inside.first { "evil" in it.name }.readText())
        assertTrue(inside.none { it.name == "con" })
    }

    @Test fun `copied text goes to another computer only if both want that`() {
        val (a, b) = twoPcs().pair()
        a.on { setSharesClips(true, false) }
        Thread.sleep(600)
        a.clips.copy("not yet")
        Thread.sleep(1_500)
        assertNull(b.clips.put)
        b.on { setSharesClips(true, false) }
        a.clips.copy("now")
        until("copied") { b.clips.put == "now" }
        Thread.sleep(1_500)
        assertNull("it doesn't bounce", a.clips.put)
    }

    @Test fun `what is copied goes across, both ways, and doesn't bounce`() {
        val phone = BusyPhone()
        val desktop = Pc()
        desktop.on { start() }
        phone.pairWith(desktop)
        assertEquals(0, phone.clips.size)
        val text = "Straße 💡\nline two"
        assertEquals(1, phone.on { hub.clip(text) }.size)
        until("on the computer") { desktop.clips.put == text }
        desktop.clips.copy("off by default")
        Thread.sleep(1_500)
        assertTrue(phone.clips.isEmpty())
        desktop.on { setSharesClips(true, false) }
        Thread.sleep(800)
        assertTrue("only what's copied from now on", phone.clips.isEmpty())
        desktop.clips.copy("line one\r\nline two")
        until("on the phone") { phone.clips.values.firstOrNull() == "line one\nline two" }
        phone.clips.clear()
        desktop.clips.copy("hunter2", private = true)
        phone.on { hub.clip("back again") }
        until("on the computer") { desktop.clips.put == "back again" }
        Thread.sleep(1_500)
        assertTrue("no password, and no echo", phone.clips.isEmpty())
        assertFalse(phone.on { hub.clip("x".repeat(2_000_000)) }.isNotEmpty())
    }

    @Test fun `a sleeping phone stays connected and a lost one is noticed`() {
        val phone = BusyPhone(quietMs = 1_500)
        val desktop = Pc()
        desktop.on { start() }
        phone.pairWith(desktop)
        phone.on { hub.rest(true) }
        Thread.sleep(6_000)
        assertEquals("nobody gave up in the quiet", 1, phone.names().size)
        assertTrue(desktop.state.phone != null)
        val f = tmp.newFile("night.txt").apply { writeText("zz") }
        desktop.on { add(listOf(f)) }
        until("chosen") { desktop.state.scene == Scene.ARMED }
        desktop.on { send() }
        until("arrived while resting") { phone.saved.containsKey("night.txt") }
        phone.on { hub.rest(false) }
        Thread.sleep(4_000)
        assertEquals(1, phone.names().size)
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

    // --- Closing the window, coming in quietly, and the right-click menu --------------------

    @Test fun `closing the window goes back home, but keeps what's moving and what didn't get there`() {
        val (phone, pc) = paired()
        pc.choose("a.bin", 10)
        until("the phone sees it") { phone.stage != null }
        pc.on { goHome() }
        assertEquals(Scene.IDLE, pc.state.scene)
        until("not on its way after all") { phone.stage == null }
        // Something that's going goes on.
        val big = pc.choose("big.bin", 60_000_000)
        pc.on { send(); goHome() }
        assertEquals(Scene.SENDING, pc.state.scene)
        until("arrived") { phone.saved.containsKey("big.bin") && pc.state.scene == Scene.SENT }
        assertArrayEquals(big, phone.saved["big.bin"])
        pc.on { goHome() }
        assertEquals(Scene.IDLE, pc.state.scene)
        // One that went wrong can still go again.
        pc.choose("again.bin", 300_000_000)
        pc.on { send() }
        until("moving") { (pc.state.progress?.doneBytes ?: 0) > 0 }
        phone.on { link.session!!.cancel() }
        until("stopped") { pc.state.scene == Scene.TROUBLE }
        pc.on { goHome() }
        assertEquals(listOf("again.bin"), pc.state.files.map { it.name })
        pc.on { goHome() }
        assertTrue(pc.state.files.isEmpty() && pc.state.scene == Scene.IDLE)
    }

    @Test fun `files from a device that isn't asked about don't open the window`() {
        val (phone, pc) = paired()
        fun give(name: String, size: Int = 9) = phone.on {
            link.stage(Stage(1, size.toLong(), listOf(Stage.Item(name, "")), listOf(1, 2, 3, 4)))
            assertTrue(link.session!!.send(listOf(OutFile(ByteArray(size), name, "", size.toLong()))))
        }
        pc.hidden = true
        var before = pc.opened
        give("a.bin")
        until("a") { pc.state.scene == Scene.GOT }
        assertEquals("anyone else opens it", before + 1, pc.opened)
        pc.on { finish(); setNoAsk(phone.myId, true) }
        before = pc.opened
        give("b.bin")
        until("b") { pc.got("b.bin")?.size == 9 && phone.progress?.outcome == Outcome.DONE && pc.state.scene == Scene.IDLE }
        assertEquals("nothing left to click away, but it can be found", "b.bin", pc.state.recent.first().files.single().name)
        // With the window open, it's shown like always.
        pc.hidden = false
        give("c.bin")
        until("c") { pc.state.scene == Scene.GOT }
        pc.on { finish() }
        // Something that goes wrong is still told.
        pc.hidden = true
        pc.told.clear()
        phone.on { assertTrue(link.session!!.send(listOf(OutFile(ByteArray(9), "d.bin", "", 9), OutFile(ByteArray(300_000_000), "e.bin", "", 300_000_000)))) }
        until("moving") { (pc.state.progress?.doneBytes ?: 0) > 20 }
        phone.on { link.session!!.cancel() }
        until("told") { pc.told.isNotEmpty() }
        assertEquals(listOf("Stopped"), pc.told.toList())
        assertEquals("it never opened", before, pc.opened)
    }

    private fun Pc.fromMenu(to: String, name: String, size: Int): ByteArray {
        val data = Random.nextBytes(size)
        val f = File(tmp.newFolder(), name).apply { writeBytes(data) }
        on { sendTo(to, listOf(f)) }
        return data
    }

    @Test fun `files from the right-click menu go to the one that was picked, by themselves`() {
        val (desktop, laptop, phone) = busyDesk()
        val opened = desktop.opened
        val one = desktop.fromMenu(phone.myId, "one.jpg", 700_000)
        val two = desktop.fromMenu(laptop.store.myId, "two.jpg", 700_000)
        desktop.fromMenu("f".repeat(16), "nobody.jpg", 10)
        until("both, after the one that was going", 60) { phone.saved.containsKey("one.jpg") && laptop.got("two.jpg")?.size == 700_000 }
        assertArrayEquals(one, phone.saved["one.jpg"])
        assertArrayEquals(two, laptop.got("two.jpg"))
        assertEquals(400_000_000L, File(laptop.store.folder, "big.bin").length())
        assertEquals("the window opens, to show it", opened + 2, desktop.opened)
        until("done") { desktop.state.run { queue.isEmpty() && files.isEmpty() && next == null } }
        assertTrue(phone.saved.size == 1 && laptop.got("one.jpg") == null && laptop.got("nobody.jpg") == null)
        // Files that are chosen already don't go along, and don't get lost.
        desktop.on { finish() }
        desktop.choose("chosen.jpg", 100)
        val three = desktop.fromMenu(phone.myId, "three.jpg", 700_000)
        until("waiting") { desktop.state.queue.size == 1 }
        assertEquals(listOf("chosen.jpg"), desktop.state.files.map { it.name })
        desktop.on { clear() }
        until("then") { phone.saved.containsKey("three.jpg") }
        assertArrayEquals(three, phone.saved["three.jpg"])
        assertFalse(phone.saved.containsKey("chosen.jpg"))
        // Whoever isn't there gets them later.
        phone.on { link.stop() }
        until("gone") { desktop.state.connected.size == 1 }
        val four = desktop.fromMenu(phone.myId, "four.jpg", 700_000)
        until("waiting for it") { desktop.state.queue.size == 1 }
        phone.on { link.start() }
        // If the computers called each other at the same time, one leaves that address alone for a minute. Here it's the phone's too.
        until("there again", 90) { phone.saved.containsKey("four.jpg") }
        assertArrayEquals(four, phone.saved["four.jpg"])
    }

    @Test fun `someone else on the right-click menu chooses the files, and sends nothing by itself`() {
        val (desktop, laptop, phone) = busyDesk()
        // While something is going, it's asked who gets these next.
        desktop.fromMenu(RightClick.SOMEONE, "one.jpg", 700_000)
        until("asked") { desktop.state.next?.files?.singleOrNull()?.name == "one.jpg" }
        assertNull(desktop.state.next!!.to)
        desktop.on { queue.pick(state.targets.first { it.peer == phone.myId }) }
        until("then it goes", 60) { phone.saved.containsKey("one.jpg") && desktop.state.queue.isEmpty() }
        until("done") { desktop.state.progress?.finished != false }
        desktop.on { finish(); clear() }
        val opened = desktop.opened
        desktop.fromMenu(RightClick.SOMEONE, "two.jpg", 1_000)
        desktop.fromMenu(RightClick.SOMEONE, "three.jpg", 1_000)
        until("chosen") { desktop.state.files.map { it.name } == listOf("two.jpg", "three.jpg") }
        assertEquals(opened + 2, desktop.opened)
        assertNull("nobody is picked yet", desktop.state.aim)
        Thread.sleep(1_500)
        assertTrue(phone.saved.keys == setOf("one.jpg") && laptop.got("two.jpg") == null && desktop.state.progress == null)
        desktop.on { aim(state.connected.first { it.peer == phone.myId }.id); settle(true); send() }
        until("both") { phone.saved.keys == setOf("one.jpg", "two.jpg", "three.jpg") }
    }

    @Test fun `the right-click menu asks for a folder if there's one to pick`() {
        val (desktop, laptop) = twoPcs().pair()
        val songs = tmp.newFolder("Songs")
        laptop.on { addPlace(songs); setMayPick(desktop.store.myId, true) }
        until("known here") { desktop.state.spots.values.any { it.size == 2 } }
        val data = desktop.fromMenu(laptop.store.myId, "a.flac", 1_000)
        until("asked") { desktop.state.next?.to != null }
        val spot = desktop.state.nextGoing!!.offered.first { it.name == "Songs" }
        // Another one in the meantime doesn't take its place.
        desktop.fromMenu(laptop.store.myId, "b.txt", 1_000)
        until("b goes") { laptop.got("b.txt") != null }
        assertEquals("a.flac", desktop.state.next?.files?.single()?.name)
        desktop.on { queue.putIn(state.next!!.files, spot.id); queue.settle() }
        until("there") { File(songs, "a.flac").isFile }
        assertArrayEquals(data, File(songs, "a.flac").readBytes())
    }

    @Test fun `someone far away gets them too, and nearby always comes first`() {
        val net = Internet()
        val (laptop, desk) = twoPcs(deafA = true, deafB = true) { net.Way() }.farAway(noAsk = true)
        val data = laptop.fromMenu(desk.store.myId, "far.bin", 2_000_000)
        until("there", 30) { desk.got("far.bin")?.size == 2_000_000 }
        assertArrayEquals(data, desk.got("far.bin"))
        assertEquals(0, desk.opened)
    }

    @Test fun `notes from the right-click menu are read once, and old ones are thrown away`() {
        val home = tmp.newFolder()
        val menu = RightClick(home, null, null)
        assertTrue(menu.take().isEmpty())
        val a = tmp.newFile("Ä & 'b'.txt")
        val send = File(home, "send").apply { mkdirs() }
        File(send, "1.txt").apply { writeText("aa\n${a.path}\nrelative.txt\n${a.path}.gone\n${send.path}\n"); setLastModified(System.currentTimeMillis() - 5_000) }
        File(send, "2.txt").writeText("bb\n${a.path}\n")
        File(send, "3.part").writeText("cc\n${a.path}\n")
        File(send, "4.txt").apply { writeText("dd\n${a.path}\n"); setLastModified(System.currentTimeMillis() - 600_000) }
        assertEquals(listOf("aa" to listOf(a, send), "bb" to listOf(a)), menu.take())
        assertTrue(menu.take().isEmpty())
        assertEquals(listOf("3.part"), send.list()!!.toList())
        // Who's on it, as the menu reads it.
        menu.show(listOf("aa" to "Liv's\tphone", "bb" to "Me & you"))
        assertEquals("aa\tLiv'sphone\nbb\tMe & you\nother\tSomeone else\n", File(home, "menu/devices.txt").readText())
        assertFalse("not on this kind of PC", menu.possible || menu.on || menu.set(true))
        val store = Store(home)
        assertTrue(store.onMenu("aa"))
        store.setOnMenu("aa", false)
        assertFalse(Store(home).onMenu("aa"))
        store.forgetAll()
        assertTrue(Store(home).onMenu("aa"))
    }

    // --- What the audit of December 2026 found -----------------------------------------------

    private fun Pair<Pc, Pc>.farAway(noAsk: Boolean = false) = also { (a, b) ->
        val secret = Random.nextBytes(32)
        for ((me, other) in listOf(a to b, b to a)) {
            me.store.remember(other.store.myId, secret)
            me.store.setComputer(other.store.myId, true)
            me.on { start(); setFar(other.store.myId, true); setNoAsk(other.store.myId, noAsk) }
        }
        until("connected far away", 30) { listOf(a, b).all { it.state.people.single().link is LinkState.Ready } }
    }

    @Test fun `when the one that was picked goes, nobody else gets the files`() {
        val (desktop, laptop) = twoPcs().pair()
        val phone = Phone(callPortHere = desktop.calls)
        phone.on { link.pairNew() }
        desktop.on { pairNew() }
        until("the phone's code") { phone.state is LinkState.Code && desktop.state.scene == Scene.CODE }
        phone.on { link.answerCode(true) }
        desktop.on { answerCode(true) }
        until("both are there") { desktop.state.connected.size == 2 }
        val data = desktop.choose("private.pdf", 50_000)
        desktop.on { aim(state.connected.first { it.computer }.id) }
        assertEquals(Scene.ARMED, desktop.state.scene)
        laptop.on { stop() }
        until("the laptop is gone") { desktop.state.connected.size == 1 }
        assertEquals("Who's it for?", desktop.state.words().first)
        desktop.on { send() }
        Thread.sleep(700)
        assertTrue(phone.saved.isEmpty())
        // It's back, and still the one that was picked, although it has another number now.
        val back = Pc(home = laptop.home, calls = DatagramSocket().use { it.localPort }, hears = desktop.calls)
        back.on { start() }
        until("the laptop is back", 30) { desktop.state.aim?.peer == back.store.myId }
        desktop.on { send() }
        until("the laptop has it") { back.got("private.pdf") != null && desktop.state.files.isEmpty() }
        assertArrayEquals(data, back.got("private.pdf"))
        assertTrue(phone.saved.isEmpty())
        // The next files are for whoever is still there.
        back.on { stop() }
        until("the laptop is gone again") { desktop.state.connected.size == 1 }
        desktop.choose("other.pdf", 10)
        assertEquals(phone.myId, desktop.state.aim?.peer)
    }

    @Test fun `with only one around, that's who the files stay with`() {
        val (a, b) = twoPcs().pair()
        a.choose("x.bin", 10)
        assertEquals(b.store.myId, a.state.aim?.peer)
        b.on { stop() }
        until("gone") { a.state.connected.isEmpty() }
        val phone = Phone(callPortHere = a.calls)
        phone.on { link.pairNew() }
        a.on { pairNew() }
        until("the phone's code") { phone.state is LinkState.Code && a.state.scene == Scene.CODE }
        phone.on { link.answerCode(true) }
        a.on { answerCode(true) }
        until("the phone is there") { a.state.connected.size == 1 }
        assertNull(a.state.aim)
        assertEquals(Scene.CHOSEN, a.state.scene)
    }

    @Test fun `a file that's edited after it was chosen goes the way it is now, with its date`() {
        val (a, b) = twoPcs().pair()
        for (size in listOf(20_500, 19_500)) {
            a.choose("essay $size.docx", 20_000)
            val f = a.state.files.single().ref as File
            f.writeBytes(Random.nextBytes(size))
            f.setLastModified(1_560_000_000_000)
            a.on { send() }
            until("sent") { a.state.progress?.finished == true && b.state.scene == Scene.GOT }
            assertEquals(Outcome.DONE to 0, a.state.progress!!.let { it.outcome to it.failedFiles })
            assertArrayEquals(f.readBytes(), b.got("essay $size.docx"))
            assertEquals(1_560_000_000_000, File(b.store.folder, "essay $size.docx").lastModified())
            a.on { finish() }
            b.on { finish() }
        }
    }

    @Test fun `both send at once, and both see all that came`() {
        val (a, b) = twoPcs().pair()
        val sent = listOf(a, b).map { p ->
            List(6) { File(tmp.newFolder(), "${p.store.myId.take(3)} $it.bin").apply { writeBytes(Random.nextBytes(4_000_000)) } }.also { p.on { add(it) } }
        }
        until("chosen") { a.state.files.size == 6 && b.state.files.size == 6 }
        // At the very same moment, or the second one would hear that something is coming, and has to wait.
        val both = java.util.concurrent.CyclicBarrier(2)
        listOf(a, b).map { p -> kotlin.concurrent.thread { p.on { both.await(); send() } } }.forEach { it.join() }
        for ((p, theirs) in listOf(a to sent[1], b to sent[0])) {
            until("the last word is what came in", 40) { p.state.scene == Scene.GOT && p.state.progress?.outcome == Outcome.DONE }
            assertEquals(6, p.state.received.size)
            theirs.forEach { assertArrayEquals(it.readBytes(), p.got(it.name)) }
            assertTrue(p.state.files.isEmpty())
        }
    }

    @Test fun `what a PC far away can't save is told, kept, and goes again`() {
        val net = Internet()
        val (laptop, desk) = twoPcs(deafA = true, deafB = true) { net.Way() }.farAway(noAsk = true)
        // Nothing can be saved below a file.
        val blocked = File(tmp.newFolder(), "drive").apply { writeText("not a folder") }
        desk.on { setFolder(File(blocked, "Filex")) }
        val essay = laptop.choose("essay.docx", 40_000)
        laptop.on { send() }
        until("over", 30) { laptop.state.scene == Scene.TROUBLE }
        assertEquals(1, laptop.state.people.single().waiting)
        assertEquals("1 file didn't make it" to "Try again and only that one goes.", laptop.state.words())
        assertEquals(listOf("1 file didn't make it"), laptop.told.toList())
        assertTrue("nothing to stay open for", !laptop.on { waits } && laptop.state.retry != null)
        desk.on { setFolder(File(desk.home, "Downloads/Filex")) }
        laptop.on { again(state.retry!!.id) }
        until("there") { desk.got("essay.docx") != null && laptop.state.people.single().waiting == 0 }
        assertArrayEquals(essay, desk.got("essay.docx"))
    }

    @Test fun `quitting asks first while files are on their way`() {
        val (a, b) = twoPcs().pair()
        assertTrue(a.on { mayQuit() } && !a.state.quitting)
        a.choose("film.bin", 200_000_000)
        a.on { send() }
        until("on its way") { (b.state.progress?.doneBytes ?: 0) > 1_000_000 }
        assertFalse(a.on { mayQuit() } || b.on { mayQuit() })
        assertTrue(a.state.quitting && b.state.quitting)
        a.on { keepGoing() }
        assertFalse(a.state.quitting)
        until("all there", 60) { a.state.progress?.outcome == Outcome.DONE && b.state.progress?.outcome == Outcome.DONE }
        assertTrue("nothing to ask any more", b.on { mayQuit() } && !b.state.quitting)
    }

    @Test fun `settings come through a power cut`() {
        val home = tmp.newFolder()
        val id = "b".repeat(16)
        Store(home).apply { remember(id, ByteArray(32)); rename(id, "Oppo"); staysOpen = false }
        val me = Store(home).myId
        val f = File(home, "settings.properties")
        for (damage in listOf<(File) -> Unit>({ it.writeBytes(ByteArray(it.length().toInt())) }, { it.writeText("") }, { it.delete() }, { it.writeBytes(it.readBytes().copyOf(20)) })) {
            damage(f)
            val s = Store(home)
            assertEquals(me, s.myId)
            assertTrue(s.secret(id) != null)
            // Writes a good one again, and the one before is good as well.
            repeat(2) { s.staysOpen = !s.staysOpen }
            assertTrue(Store(home).secret(id) != null)
        }
    }

    @Test fun `saving goes around a file with the folder's name, and leaves nothing half done`() {
        val home = tmp.newFolder()
        val store = Store(home).apply { folder = File(home, "save") }
        val got = ArrayList<Arrival>()
        val disk = FolderDisk(store, home) { got += it }
        disk.inbox.mkdirs()
        fun save(name: String, dir: String, size: Int = 10, said: Long = size.toLong()) =
            disk.save(File(disk.inbox, "x").apply { writeBytes(ByteArray(size)) }, Msg.Meta(1, name, "", said, Protocol.safePath(dir)))
        store.folder.mkdirs()
        File(store.folder, "Live").writeText("a file")
        assertTrue(save("1.flac", "Live/Disc 1") && save("2.flac", "Live/Disc 1", 2_000_000))
        assertEquals(setOf("Live", "Live (1)/Disc 1/1.flac", "Live (1)/Disc 1/2.flac"), store.folder.walkTopDown().filter { it.isFile }.map { it.relativeTo(store.folder).invariantSeparatorsPath }.toSet())
        assertEquals(File(store.folder, "Live (1)"), got.last().folder)
        assertFalse(save("short.bin", "", 10, 11))
        val deep = List(30) { "level $it" }.joinToString("/")
        assertTrue(save("deep.txt", deep) && File(store.folder, "$deep/deep.txt").isFile)
        // Left by a PC that went off, a day ago and just now on another one that saves in the same place.
        val old = File(store.folder, ".filex-00000000-1.part").apply { writeText("half"); setLastModified(System.currentTimeMillis() - 86_400_000) }
        val new = File(store.folder, ".filex-11111111-1.part").apply { writeText("half") }
        disk.tidy()
        assertTrue(!old.exists() && new.exists())
    }

    @Test fun `a new file takes the place of the old one, but never of one that came along with it`() {
        val home = tmp.newFolder()
        val store = Store(home).apply { folder = File(home, "save") }
        val got = ArrayList<Arrival>()
        val disk = FolderDisk(store, home) { got += it }
        disk.inbox.mkdirs()
        fun save(name: String, what: String, dir: String = "", said: Long = what.length.toLong()) =
            disk.save(File(disk.inbox, "x").apply { writeText(what) }, Msg.Meta(1, name, "", said, dir))
        fun there() = store.folder.walkTopDown().filter { it.isFile }.associate { it.relativeTo(store.folder).invariantSeparatorsPath to it.readText() }
        assertEquals("nothing gets replaced unless someone wants that", Twice.BOTH, store.twice)
        assertTrue(save("a.txt", "one") && save("a.txt", "two"))
        assertEquals(mapOf("a.txt" to "one", "a (1).txt" to "two"), there())
        store.twice = Twice.REPLACE
        assertEquals(Twice.REPLACE, Store(home).twice)
        disk.begins("")
        // The second one came along with the first one, so it isn't a newer version of it.
        assertTrue(save("a.txt", "three") && save("a.txt", "four") && save("b.txt", "new", "Trip"))
        assertEquals(mapOf("a.txt" to "three", "a (1).txt" to "two", "a (2).txt" to "four", "Trip/b.txt" to "new"), there())
        assertEquals(File(store.folder, "a.txt"), got[2].file)
        // Cut short and going on: still the same transfer.
        disk.begins("far"); assertTrue(save("c.txt", "one")); disk.begins("far"); assertTrue(save("c.txt", "two"))
        assertEquals("one" to "two", there().let { it["c.txt"]!! to it["c (1).txt"]!! })
        disk.begins("")
        assertFalse("the old one stays when the new one isn't all there", save("a.txt", "half", said = 9))
        assertEquals("three", there()["a.txt"])
        // What isn't a file is never replaced, not even an empty folder.
        File(store.folder, "d.txt").mkdirs()
        assertTrue(save("d.txt", "file"))
        assertTrue(File(store.folder, "d.txt").isDirectory)
        assertEquals("file", there()["d (1).txt"])
        if (onWindows) {
            // Something else has it open, and Windows doesn't let go of it. So both are kept.
            java.io.FileOutputStream(File(store.folder, "b.txt")).use { it.write("open".toByteArray()); assertTrue(save("b.txt", "closed")) }
            File(store.folder, "e.txt").apply { writeText("mine"); setReadOnly() }
            assertTrue(save("e.txt", "yours"))
            assertEquals(listOf("open", "closed", "mine", "yours"), there().let { listOf(it["b.txt"], it["b (1).txt"], it["e.txt"], it["e (1).txt"]) })
        }
        assertTrue("nothing half done is left", store.folder.list()!!.none { it.startsWith(".filex-") })
    }

    @Test fun `tens of thousands of files take no longer each than a few do`() {
        val (a, b) = twoPcs().pair()
        fun send(many: Int): Double {
            val world = File(tmp.newFolder(), "world $many")
            for (n in 0 until many) File(world, "region ${n % 25}/r.$n.mca").apply { if (n < 25) parentFile.mkdirs(); writeBytes(ByteArray(900) { (n + it).toByte() }) }
            b.on { finish() }
            a.on { finish(); clear(); add(listOf(world)) }
            until("$many chosen", 60) { a.state.files.size == many && !a.state.adding && a.state.aim != null }
            val start = System.nanoTime()
            a.on { send() }
            until("$many sent", 280) {
                // What the window does with it, many times a second.
                for (s in listOf(a.state, b.state)) { s.cards; s.stats; s.words(); s.stops }
                a.state.progress?.finished == true && b.state.scene == Scene.GOT
            }
            val each = (System.nanoTime() - start) / 1e6 / many
            assertEquals(many to 0, a.state.progress!!.run { doneFiles to failedFiles })
            assertEquals(many, b.state.received.size)
            // One by one, because all of them at once don't fit in memory.
            val there = File(b.store.folder, world.name)
            assertEquals(many, there.walkTopDown().count { it.isFile })
            for (f in world.walkTopDown()) if (f.isFile) assertArrayEquals(f.path, f.readBytes(), File(there, f.relativeTo(world).path).readBytes())
            println("S1 $many: $each ms each")
            return each
        }
        send(1_000)
        val few = send(3_000)
        val lots = send(30_000)
        assertTrue("$few ms each, and then $lots", lots < few * 2)
        // The same backup again, with only what's new.
        b.on { finish(); setTwice("", Twice.SKIP) }
        Thread.sleep(500)
        val world = tmp.root.walkTopDown().first { it.name == "world 30000" && File(it.parentFile, "Filex Data").exists().not() && it.parentFile != b.store.folder }
        File(world, "region 1/new.mca").writeText("new")
        a.sends(listOf(world), "again")
        assertEquals(1 to 30_000, a.state.progress!!.run { count to already })
    }

    @Test fun `someone who chose to skip before still does`() {
        val home = tmp.newFolder()
        Store(home).twice = Twice.BOTH
        val file = home.listFiles()!!.single { it.extension == "properties" }
        file.writeText(file.readLines().filter { "twice" !in it }.joinToString("\n") + "\nskips=true\n")
        assertEquals(Twice.SKIP, Store(home).twice)
    }

    @Test fun `every folder has its own way with files that are there already`() {
        val (a, b) = twoPcs().pair()
        val folders = listOf("FLACs", "Backups", "Games").map { File(tmp.newFolder(), it) }
        b.on { folders.forEach(::addPlace); setMayPick(a.store.myId, true) }
        val (flacs, backups, games) = b.state.places.map { it.spot.id }
        b.on { setTwice(flacs, Twice.SKIP); setTwice(backups, Twice.REPLACE) }
        assertEquals(listOf(Twice.SKIP, Twice.REPLACE, Twice.BOTH), b.state.places.map { it.twice })
        assertEquals(Twice.BOTH, b.state.twice)
        until("known there") { a.state.spots[b.store.myId]?.size == 4 }
        Thread.sleep(500)
        val same = tmp.newFile("same.bin").apply { writeText("same") }
        val new = tmp.newFile("new.bin").apply { writeText("one") }
        fun send(to: String, what: String) = a.run {
            on { finish(); clear(); add(listOf(same, new)) }
            until("$what: ready") { state.files.size == 2 && !state.adding && state.aim != null }
            on { putIn(state.files, to); settle(true); send() }
            until(what, 30) { state.progress?.finished == true && b.state.scene == Scene.GOT }
            b.on { finish() }
            state.progress!!.run { count to already }
        }
        for (to in listOf(flacs, backups, games, "")) assertEquals(2 to 0, send(to, "first to '$to'"))
        new.writeText("second")
        fun File.now() = listFiles()!!.filter { it.isFile }.associate { it.name to it.readText() }
        assertEquals(1 to 1, send(flacs, "songs"))
        assertEquals("beside each other", mapOf("same.bin" to "same", "new.bin" to "one", "new (1).bin" to "second"), folders[0].now())
        assertEquals(1 to 1, send(backups, "a backup"))
        assertEquals("only the newest", mapOf("same.bin" to "same", "new.bin" to "second"), folders[1].now())
        for ((to, at) in listOf(games to folders[2], "" to b.store.folder)) {
            assertEquals("nothing left out", 2 to 0, send(to, "both, to '$to'"))
            assertEquals(mapOf("same.bin" to "same", "same (1).bin" to "same", "new.bin" to "one", "new (1).bin" to "second"), at.now())
        }
    }

    @Test fun `a folder that isn't there goes by the one that's used in its place, and old choices are kept`() {
        val home = tmp.newFolder()
        val drive = File(home, "drive").apply { writeText("not a folder") }
        val store = Store(home).apply { folder = File(home, "save"); places = listOf(Place.of(File(drive, "Backups")).copy(twice = Twice.REPLACE), Place.of(File(home, "Uni"))) }
        val disk = FolderDisk(store, home) { }
        disk.inbox.mkdirs()
        fun save(what: String, place: Int) {
            disk.begins("")
            assertTrue(disk.save(File(disk.inbox, "x").apply { writeText(what) }, Msg.Meta(1, "a.txt", "", what.length.toLong(), place = store.places[place].spot.id)))
        }
        save("one", 0); save("two", 0)
        assertEquals(setOf("one", "two"), store.folder.listFiles()!!.map { it.readText() }.toSet())
        // With the drive back in.
        drive.delete()
        save("one", 0); save("two", 0)
        assertEquals("two", File(drive, "Backups").listFiles()!!.single().readText())
        // From before folders had their own: all of them did the same, and keep doing that when the usual one changes.
        val file = home.listFiles()!!.single { it.extension == "properties" }
        file.writeText(file.readLines().filter { "twice" !in it }.joinToString("\n") + "\ntwice=SKIP\n")
        val old = Store(home)
        assertEquals(listOf(Twice.SKIP, Twice.SKIP), old.places.map { it.twice })
        old.twice = Twice.BOTH
        assertEquals(listOf(Twice.SKIP, Twice.SKIP), Store(home).places.map { it.twice })
        assertEquals(Twice.BOTH, Store(home).twice)
        // Another name changes nothing else, and a new one replaces nothing until someone says so.
        old.twice = Twice.REPLACE
        old.places = old.places.map { it.copy(spot = it.spot.copy(name = "New name")) } + Place.of(File(home, "More"))
        assertEquals(listOf(Twice.SKIP, Twice.SKIP, Twice.BOTH), Store(home).places.map { it.twice })
    }

    @Test fun `replacing sends only what's different, and keeps two with the same name apart`() {
        val (a, b) = twoPcs().pair()
        val at = File(tmp.newFolder(), "Trip").apply { mkdirs() }
        for (n in 0 until 40) File(at, "$n.jpg").apply { writeBytes(Random.nextBytes(3_000)); setLastModified(1_600_000_000_000 + n * 10_000) }
        b.on { setTwice("", Twice.REPLACE) }
        Thread.sleep(500)
        a.sends(listOf(at), "the first time")
        val there = File(b.store.folder, "Trip")
        File(at, "3.jpg").writeBytes(Random.nextBytes(3_000))
        File(at, "4.jpg").writeBytes(Random.nextBytes(9_000))
        // One that's the same under a number doesn't count, because then the old one would stay.
        File(at, "5.jpg").run { writeBytes(Random.nextBytes(3_000)); copyTo(File(there, "5 (1).jpg")) }
        b.on { finish() }
        a.sends(listOf(at), "changed")
        assertEquals(3 to 37, a.state.progress!!.run { count to already })
        assertEquals(at.contents(), there.contents() - "5 (1).jpg")
        val two = List(2) { File(tmp.newFolder(), "same.jpg").apply { writeText("number $it") } }
        b.on { finish() }
        a.sends(two, "two with the same name")
        assertEquals(setOf("number 0", "number 1"), b.store.folder.listFiles { f -> f.name.startsWith("same") }!!.map { it.readText() }.toSet())
        for (f in two) f.writeText("newer ${two.indexOf(f)}")
        b.on { finish() }
        a.sends(two, "and again")
        assertEquals(setOf("newer 0", "newer 1"), b.store.folder.listFiles { f -> f.name.startsWith("same") }!!.map { it.readText() }.toSet())
    }

    @Test fun `copied text only goes where it should, and says when it's too much`() {
        val (phone, pc) = paired()
        pc.on { setSharesClips(true, false) }
        Thread.sleep(900)
        pc.clips.copy("one")
        until("copied") { "one" in phone.clipped }
        pc.on { setGetsClips(phone.myId, false) }
        assertFalse(pc.state.people.single().getsClips)
        pc.clips.copy("two")
        Thread.sleep(900)
        pc.on { setGetsClips(phone.myId, true) }
        pc.clips.copy("three")
        until("copied again") { "three" in phone.clipped }
        assertFalse("two" in phone.clipped)
        pc.clips.copy("x".repeat(1_000_000))
        until("said so") { pc.state.notice == "That's too much text to copy across" }
    }

    private fun File.all() = walkTopDown().filter(File::isFile).map { it.relativeTo(this).path.replace('\\', '/') }.sorted().toList()

    @Test fun `each file goes to the folder that was picked for it, and an album stays together`() {
        val (phone, pc) = paired()
        val at = tmp.newFolder("elsewhere")
        // A film's folder is on a drive that isn't there.
        val drive = File(at, "drive").apply { writeText("not a folder") }
        pc.on { for (f in listOf(File(at, "Pictures"), File(at, "Songs"), File(drive, "Films"))) addPlace(f); setMayPick(phone.myId, true) }
        val (pictures, songs, films) = pc.state.places.map { it.spot.id }
        fun f(name: String, place: String = "", dir: String = "", album: Boolean = false) = OutFile(name.toByteArray(), name, "", name.length.toLong(), dir, album, place = place)
        val all = listOf(
            f("a.jpg", pictures), f("b.heic", pictures), f("film.mkv", films), f("c.txt"), f("1.flac", songs, "Holocene/Disc 1", true), f("cover.jpg", songs, "Holocene", true),
            f("d.jpg", dir = "Trip"), f("e.jpg", "nonsense"),
        )
        phone.on { assertTrue(link.session!!.send(all)) }
        until("all there") { pc.state.scene == Scene.GOT && pc.state.received.size == all.size }
        assertEquals(listOf("Pictures/a.jpg", "Pictures/b.heic", "Songs/Holocene/Disc 1/1.flac", "Songs/Holocene/cover.jpg", "drive"), at.all())
        assertEquals(listOf("Trip/d.jpg", "c.txt", "e.jpg", "film.mkv"), pc.store.folder.all())
        assertEquals("Saved in Pictures, Filex and Songs.", pc.state.words().second)
        val parts = pc.state.progress!!.parts.groupBy({ it.place }, { it.doneFiles }).mapValues { it.value.sum() }
        assertEquals(mapOf(pictures to 2, films to 1, "" to 2, songs to 2, "nonsense" to 1), parts)
        // One that may not pick gets the usual folder.
        pc.on { finish(); setMayPick(phone.myId, false) }
        phone.on { assertTrue(link.session!!.send(listOf(f("z.jpg", pictures)))) }
        until("with the rest") { pc.got("z.jpg") != null }
    }

    @Test fun `a device goes by the name that it was given, here and on the others`() {
        val (phone, pc) = paired()
        pc.on { call(phone.myId, "Oppo") }
        until("another name for the phone") { pc.state.names == listOf("Oppo") && pc.state.people.single().name == "Oppo" }
        pc.on { call(null, "Desktop") }
        until("the phone hears about it") { (phone.state as? LinkState.Ready)?.name == "Desktop" }
        // The phone has another name now, but the person here has their own for it.
        phone.on { link.tellName() }
        Thread.sleep(300)
        assertEquals(listOf("Oppo"), pc.state.names)
        val s = Store(pc.home)
        assertEquals(listOf("Oppo", "Desktop"), listOf(s.name(phone.myId), s.myName))
        pc.on { call(phone.myId, "  "); call(null, "") }
        until("as they were") { pc.state.people.single().name == "Find X9 Ultra" && (phone.state as? LinkState.Ready)?.name != "Desktop" }
        assertTrue(pc.state.myName.isNotBlank())
    }

    @Test fun `the laptop picks a place on the desktop, but only if it may, and also while that's off`() {
        val net = Internet()
        val (laptop, desk) = twoPcs(deafA = true, deafB = true) { net.Way() }.farAway(noAsk = true)
        val at = tmp.newFolder("desktop")
        val memories = File(at, "Memories")
        desk.on { addPlace(memories); addPlace(File(at, "Uni")) }
        until("the laptop hears about them") { laptop.state.spots.values.singleOrNull()?.map { it.name } == listOf("Filex", "Memories", "Uni") }
        assertTrue("only the names", laptop.store.home().none { "desktop" in it })
        fun send(name: String, place: String): ByteArray {
            until("done with the one before") { !laptop.on { moving } }
            val data = laptop.choose(name, 60_000)
            laptop.on { aim(state.people.single().id); assertTrue(state.asksFolder); putIn(state.files, state.going.offered.first { it.name == place }.id); settle(true); send() }
            return data
        }
        val photo = send("photo.jpg", "Memories")
        until("in its place") { File(memories, "photo.jpg").exists() }
        assertArrayEquals(photo, File(memories, "photo.jpg").readBytes())
        assertEquals("the next one starts with the same folder", setOf("Memories"), laptop.state.went.values.single().values.map { id -> laptop.state.spots.values.single().first { it.id == id }.name }.toSet())
        send("other.jpg", "Filex")
        until("with the rest") { desk.got("other.jpg") != null }

        // While the desktop is off, the laptop still knows the places, and the choice waits with the files.
        desk.on { stop() }
        until("gone", 40) { laptop.state.people.single().link !is LinkState.Ready }
        assertEquals(listOf("Filex", "Memories", "Uni"), laptop.on { aim(state.people.single().id); state.spots.values.single().map { it.name } })
        send("essay.docx", "Uni")
        until("it waits") { laptop.state.people.single().waiting == 1 }
        desk.on { start() }
        until("there after all", 40) { File(at, "Uni/essay.docx").exists() }

        // A new name goes across. A place that's gone doesn't hold anything up, and neither does one that's no longer allowed.
        desk.on { renamePlace(state.places[0].spot.id, "Our memories"); removePlace(state.places[1].spot.id) }
        until("renamed") { laptop.state.spots.values.single().map { it.name } == listOf("Filex", "Our memories") }
        val id = desk.state.places.single().spot.id
        desk.on { setMayPick(laptop.store.myId, false) }
        until("no longer offered") { laptop.state.spots.values.single().isEmpty() }
        laptop.on { theirs(id) }
        until("done with the last one") { !laptop.on { moving } }
        val sneaky = laptop.choose("sneaky.jpg", 500)
        laptop.on { aim(state.people.single().id); putIn(state.files, id); send() }
        until("not where it wanted") { desk.got("sneaky.jpg") != null }
        assertArrayEquals(sneaky, desk.got("sneaky.jpg"))
        assertEquals(listOf("photo.jpg"), memories.all())
    }

    /** What's in the settings, line by line. */
    private fun Store.home() = File(folder.parentFile.parentFile, "settings.properties").readLines()
    /** Pretends that a place is still offered, like a device that isn't honest would. */
    private fun Desk.theirs(id: String) = Desk::class.java.getDeclaredMethod("onSpots", String::class.java, List::class.java).apply { isAccessible = true }
        .invoke(this, state.people.single().peer, listOf(app.filex.core.Spot(id, "Mine now")))

    @Test fun `what has arrived can be moved, and nothing is lost or replaced`() {
        val (phone, pc) = paired()
        val to = tmp.newFolder("Memories")
        File(to, "a.jpg").writeText("was here already")
        File(to, "Trip").apply { mkdirs() }.let { File(it, "1.jpg").writeText("this too") }
        fun f(name: String, dir: String = "") = OutFile("$dir $name".toByteArray(), name, "image/jpeg", "$dir $name".length.toLong(), dir)
        phone.on { assertTrue(link.session!!.send(listOf(f("a.jpg"), f("1.jpg", "Trip"), f("2.jpg", "Trip/Day 2")))) }
        until("arrived") { pc.state.scene == Scene.GOT && pc.state.received.size == 3 }
        pc.on { addPlace(to); move("Memories", to) }
        until("moved") { pc.state.movingTo == null && pc.state.received.all { it.file.startsWith(to) } }
        assertEquals(listOf("Trip/1 (1).jpg", "Trip/1.jpg", "Trip/Day 2/2.jpg", "a (1).jpg", "a.jpg"), to.all())
        assertEquals("was here already", File(to, "a.jpg").readText())
        assertEquals("Trip/Day 2 2.jpg", File(to, "Trip/Day 2/2.jpg").readText())
        assertEquals("nothing left behind", emptyList<String>(), pc.store.folder.walkTopDown().drop(1).map { it.name }.toList())
        assertEquals("Saved in the Memories folder in ${to.parentFile.name}.", pc.state.words().second)
        // The list of recent ones knows where they went, also after a restart.
        val recent = pc.state.recent.single()
        assertEquals(listOf("Find X9 Ultra", 3, to.path), listOf(recent.from, recent.count, File(recent.files[0].ref).parent))
        assertTrue(recent.files.all { File(it.ref).isFile })
        until("written") { app.filex.core.Recents(File(pc.store.folder.parentFile.parentFile, "recent.json")).all == listOf(recent) }
        // To a drive that isn't there: they stay.
        val blocked = File(to, "a.jpg/no")
        pc.on { move("no", blocked) }
        until("tried") { pc.state.movingTo == null && pc.state.notice != null }
        assertEquals(5, to.all().size)
        assertTrue(pc.state.received.all { it.file.isFile })
    }

    @Test fun `places are kept`() {
        val home = tmp.newFolder()
        val a = "a".repeat(16)
        Store(home).apply {
            remember(a, ByteArray(32))
            places = listOf(Place(app.filex.core.Spot("01", "Mémoires, 2026 = \u2728"), File("/x/y=z, w")), Place(app.filex.core.Spot("02", "Uni"), File("/u")))
            setMayPick(a, true)
            setSpotsOf(a, listOf(app.filex.core.Spot("9", "There")))
        }
        // As it was when a type of file could have a folder of its own.
        File(home, "settings.properties").appendText("folder.MUSIC=/m\n")
        val s = Store(home)
        assertEquals(listOf("Mémoires, 2026 = \u2728" to File("/x/y=z, w"), "Uni" to File("/u"), "m" to File("/m")), s.places.map { it.spot.name to it.folder })
        assertEquals("only once", s.places, Store(home).places)
        assertEquals(listOf("Filex", "Mémoires, 2026 = \u2728", "Uni", "m"), s.spots(a).map { it.name })
        assertEquals("nobody else", emptyList<Any>(), s.spots("b".repeat(16)))
        assertEquals("There", s.spotsOf(a).single().name)
        s.forgetAll()
        assertEquals("the places stay, and who could pick them doesn't", listOf(3, 0, 0), listOf(s.places.size, s.spots(a).size, s.spotsOf(a).size))
    }

    // --- Getting files ---------------------------------------------------------------------

    private fun Pc.has(folder: String, vararg files: Pair<String, ByteArray>): File = tmp.newFolder().let { File(it, folder) }.also { f ->
        for ((name, data) in files) File(f, name).apply { parentFile.mkdirs(); writeBytes(data) }
        on { share(f) }
    }

    @Test fun `files can be got from another computer, byte for byte, and only from what's shared with this one`() {
        val (a, b) = twoPcs().pair()
        val song = Random.nextBytes(2_000_000)
        val deep = Random.nextBytes(300_000)
        val from = b.has("Music", "Album/1.flac" to song, "Album/Disc 2/2.flac" to deep, "note.txt" to "hi".toByteArray())
        Thread.sleep(500)
        assertTrue("shared, but with nobody", a.state.offers.isEmpty())
        b.on { get.setMayGet(a.store.myId, true) }
        until("offered") { a.state.gets.size == 1 }
        a.on { get.open(b.store.myId) }
        until("the only folder is open") { a.state.browse?.entries != null }
        assertEquals(listOf("Album" to true, "note.txt" to false), a.state.browse!!.entries!!.map { it.name to it.folder })
        a.on { get.enter("Album") }
        until("inside") { a.state.browse?.run { path == listOf("Album") && entries != null } == true }
        assertEquals(listOf("Disc 2", "1.flac"), a.state.browse!!.entries!!.map { it.name })
        a.on { get.back() }
        until("back") { a.state.browse?.run { path.isEmpty() && entries != null } == true }
        a.on { get.pick("Album"); get.pick("note.txt"); get.get() }
        until("all of it", 40) { a.got("Album/Disc 2/2.flac") != null && a.got("note.txt") != null && a.got("Album/1.flac") != null }
        assertNull(a.state.browse)
        assertArrayEquals(song, a.got("Album/1.flac"))
        assertArrayEquals(deep, a.got("Album/Disc 2/2.flac"))
        assertArrayEquals("nothing has changed over there", song, File(from, "Album/1.flac").readBytes())
        until("done") { a.state.progress?.finished != false && b.state.progress?.finished != false }
        // Something else that's chosen there comes first, and then these.
        a.on { get.open(b.store.myId) }
        until("open") { a.state.browse?.entries != null }
        b.on { finish(); get.setMayGet(a.store.myId, false) }
        until("closed again") { a.state.offers.isEmpty() && a.state.browse?.problem != null }
        a.on { get.pick("note.txt"); get.get() }
        Thread.sleep(700)
        assertTrue(b.state.run { queue.isEmpty() && (progress == null || progress!!.finished) })
    }

    @Test fun `far away, what was asked for comes without a question, and nothing else does`() {
        val net = Internet()
        val (a, b) = twoPcs(deafA = true, deafB = true) { net.Way() }
        val secret = Random.nextBytes(32)
        for ((me, other) in listOf(a to b, b to a)) {
            me.store.remember(other.store.myId, secret)
            me.store.rename(other.store.myId, "Other")
            me.store.setComputer(other.store.myId, true)
            me.store.setFar(other.store.myId, true)
        }
        val data = Random.nextBytes(900_000)
        b.has("Work", "plan.pdf" to data)
        b.on { get.setMayGet(a.store.myId, true) }
        listOf(a, b).forEach { it.on { start() } }
        until("offered", 40) { a.state.gets.size == 1 }
        a.on { get.open(b.store.myId) }
        until("open", 30) { a.state.browse?.entries?.size == 1 }
        a.on { get.pick("plan.pdf"); get.get() }
        until("it's here", 40) { a.got("plan.pdf") != null }
        assertArrayEquals(data, a.got("plan.pdf"))
        until("done") { a.state.progress?.finished != false && b.state.people.single().waiting == 0 }
        a.on { finish() }
        b.choose("other.bin", 1_000)
        b.on { aim(state.away.single().id); settle(true); send() }
        until("that one has to be asked about", 30) { a.state.scene == Scene.ASKED }
    }

    @Test fun `someone who may not look gets nothing, whatever they say`() {
        val (phone, pc) = paired()
        val f = pc.has("Private", "a.txt" to "secret".toByteArray())
        val id = pc.store.shared.single().first.id
        fun ask(text: String): String? {
            phone.found.clear()
            phone.on { link.passFinds(text.toByteArray()) }
            for (i in 0..40) phone.found.firstOrNull()?.let { return it } ?: Thread.sleep(25)
            return null
        }
        val asks = listOf("""{"q":1,"l":["$id"]}""", """{"q":2,"g":["$id"],"w":["a.txt"]}""")
        for (q in asks) assertTrue(q, "secret" !in ask(q)!! && "a.txt" !in phone.found[0] && "\"no\"" in phone.found[0])
        pc.on { get.setMayGet(phone.myId, true) }
        until("told") { phone.found.any { "Private" in it } }
        assertTrue("a.txt" in ask(asks[0])!!)
        for (way in listOf("\"..\"", "\"../..\"", "\"a.txt\"", "\"C:\"", "\"\"", "\".\"", "null", "5", "[\"..\"]", "\"..\\\\..\"")) for (kind in listOf("l", "g")) {
            val said = ask("""{"q":3,"$kind":["$id",$way],"w":["a.txt"]}""")
            assertTrue("$kind $way: $said", said != null && "\"no\"" in said)
        }
        for (name in listOf("..", "../../a.txt", "", "nothing")) assertTrue(name, "\"no\"" in ask("""{"q":4,"g":["$id"],"w":["$name"]}""")!!)
        // Nonsense doesn't break anything.
        for (bad in listOf("", "x", "{", "[]", "{}", """{"l":5}""", """{"g":["$id"]}""", """{"q":"x","l":{}}""", """{"s":5}""", """{"s":[5,null,{"i":"","n":""}]}""", """{"r":1,"p":"0123456789abcdef"}""")) ask(bad).also { assertTrue(pc.ready()) }
        // Lots at once are turned away, not queued up without end.
        phone.on { repeat(500) { link.passFinds("""{"q":$it,"l":["$id"]}""".toByteArray()) } }
        Thread.sleep(1_500)
        assertTrue("a.txt" in ask(asks[0])!!)
        pc.on { forget(phone.myId) }
        until("cut off at once") { !pc.ready() }
        assertNull(pc.store.secret(phone.myId))
        assertFalse(pc.store.mayGet(phone.myId))
        Thread.sleep(2_000)
        assertFalse("and it can't come back", pc.ready())
        assertTrue(f.exists())
    }

    @Test fun `forgetting one device leaves the others alone`() {
        val (desktop, laptop, phone) = busyDesk(1)
        until("done") { desktop.state.progress?.finished == true }
        desktop.on { finish(); setFront(state.front.own(phone.myId, "Liv").own(laptop.store.myId, "Me")) }
        desktop.on { forget(phone.myId) }
        until("gone") { desktop.state.connected.size == 1 }
        assertEquals(listOf(laptop.store.myId), desktop.state.people.map { it.peer })
        assertEquals(mapOf(laptop.store.myId to "Me"), Store(desktop.home).front.owners)
        assertTrue(desktop.ready())
        val data = desktop.choose("still.bin", 50_000)
        desktop.on { aim(state.connected.single().id); settle(true); send() }
        until("the other one still works") { laptop.got("still.bin") != null }
        assertArrayEquals(data, laptop.got("still.bin"))
    }

    @Test fun `files that are asked for go where the person here wants them`() {
        val (a, b) = twoPcs().pair()
        b.has("Music", "Album/1.flac" to "one".toByteArray(), "note.txt" to "hi".toByteArray(), "plan.pdf" to "plan".toByteArray())
        b.on { get.setMayGet(a.store.myId, true) }
        val (trip, songs) = List(2) { File(a.home, listOf("Trip", "Songs")[it]).apply { mkdirs() } }
        a.on { addPlace(trip); addPlace(songs); setInto(store.places[0].spot.id) }
        assertFalse("nobody else may pick here", a.store.mayPick(b.store.myId))
        until("offered") { a.state.gets.size == 1 }
        a.on { get.open(b.store.myId) }
        until("open") { a.state.browse?.entries?.size == 3 }
        a.on { get.pick("Album"); get.pick("note.txt"); get.pick("plan.pdf") }
        val br = a.state.browse!!
        assertEquals("all into the usual one", setOf(a.store.places[0].spot.id), br.going.spots(br.files))
        // Only for this time, and one of them into the folder that has no name.
        a.on { get.put(br.files.filter { it.name == "Album" }, store.places[1].spot.id); get.put(br.files.filter { it.name == "plan.pdf" }, ""); get.get() }
        until("all there", 30) { File(songs, "Album/1.flac").isFile && File(trip, "note.txt").isFile && a.got("plan.pdf") != null }
        until("done") { a.state.progress?.finished != false }
        a.on { finish(); get.open(b.store.myId) }
        until("open again") { a.state.browse?.entries?.size == 3 }
        a.on { get.pick("plan.pdf"); get.get() }
        until("the usual one again", 30) { File(trip, "plan.pdf").isFile }
    }

    @Test fun `new files in a watched folder go to the other computer, and nothing comes back`() {
        val (a, b) = twoPcs().pair()
        val here = File(a.home, "In").apply { mkdirs() }
        val there = File(b.home, "Backup").apply { mkdirs() }
        File(here, "old.txt").writeText("old")
        b.on { addPlace(there); setMayPick(a.store.myId, true) }
        until("told") { a.state.spots[b.store.myId]?.size == 2 }
        a.on { watch(here) }
        until("the only one there is", 5) { a.state.watches.singleOrNull()?.peer == b.store.myId }
        a.on { watch.set(state.watches[0].copy(spot = b.store.places[0].spot.id)) }
        // And the other way too, which mustn't go round in a circle.
        b.on { watch(there) }
        Thread.sleep(600)
        val data = Random.nextBytes(1_500_000)
        File(here, "Work/Deep").mkdirs()
        File(here, "Work/Deep/plan.pdf").writeBytes(data)
        until("there", 30) { File(there, "Work/Deep/plan.pdf").let { it.isFile && it.length() == data.size.toLong() } }
        assertArrayEquals(data, File(there, "Work/Deep/plan.pdf").readBytes())
        until("done") { a.state.progress?.finished != false }
        // It waits for as long as the person here has chosen something else.
        val mine = a.choose("mine.bin", 100)
        File(here, "later.txt").writeText("later")
        Thread.sleep(1_500)
        assertFalse(File(there, "later.txt").exists())
        a.on { clear() }
        until("later", 30) { File(there, "later.txt").exists() }
        Thread.sleep(2_000)
        assertFalse("not what was there before", File(there, "old.txt").exists())
        assertNull(a.got("later.txt"))
        assertEquals("everything once", 3, there.walk().count { it.isFile } + here.walk().count { it.isFile } - 2)
        assertEquals("nothing is left to ask about", false, a.on { queue; waits })
        // Forgetting the device leaves the folder, with nobody to send to.
        a.on { forget(b.store.myId) }
        until("nobody") { a.state.watches.single().peer == "" }
        assertEquals(100, mine.size)
    }

    @Test fun `far away, a watched folder only sends when it may, and all of it gets there after a cut`() {
        val net = Internet()
        val (a, b) = twoPcs(deafA = true, deafB = true) { net.Way() }
        val secret = Random.nextBytes(32)
        for ((me, other) in listOf(a to b, b to a)) {
            me.store.remember(other.store.myId, secret)
            me.store.rename(other.store.myId, "Other")
            me.store.setComputer(other.store.myId, true)
            me.store.setFar(other.store.myId, true)
        }
        b.store.setNoAsk(a.store.myId, true)
        val here = File(a.home, "In").apply { mkdirs() }
        listOf(a, b).forEach { it.on { start() } }
        until("connected", 40) { a.state.people.single().link is LinkState.Ready }
        a.on { watch(here) }
        Thread.sleep(600)
        File(here, "one.txt").writeText("one")
        Thread.sleep(2_000)
        assertNull("not without a word", b.got("one.txt"))
        assertEquals("one waits", 1, a.state.watched.values.single().waiting)
        a.on { watch.set(state.watches[0].copy(far = true)) }
        until("one", 30) { b.got("one.txt") != null }
        val data = Random.nextBytes(3_000_000)
        File(here, "two.bin").writeBytes(data)
        until("two", 60) { b.got("two.bin")?.size == data.size }
        assertArrayEquals(data, b.got("two.bin"))
        until("up to date") { a.state.watched.values.single().run { waiting == 0 && !sending } }
        assertEquals(2, a.state.watched.values.single().sent)
        assertFalse(a.on { waits })
    }
}

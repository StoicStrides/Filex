package app.filex

import android.content.pm.ProviderInfo
import android.os.Looper
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import app.filex.core.Disk
import app.filex.core.Invite
import app.filex.core.Link
import app.filex.core.LinkState
import app.filex.core.Msg
import app.filex.core.Net
import app.filex.core.OutFile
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.random.Random

/** The whole app, sending to several friends at once. The antennas and the friends' screens are pretend. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FriendsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<FilexApp>()
    private val loop = InetAddress.getLoopbackAddress()
    private val pals = ArrayList<Pal>()
    private lateinit var ears: Ears
    private val network = object : Net {
        override fun open(quick: Boolean, keep: Boolean, onOpen: (String, String) -> Unit, onFail: () -> Unit) = onOpen("DIRECT-all", "x")
        override fun door(onOpen: (Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit): () -> Unit {
            val s = ServerSocket(0, 1, loop).apply { soTimeout = 10_000 }
            onOpen(s.localPort)
            thread(isDaemon = true) { runCatching { s.accept() }.onSuccess { c -> post { onJoined(c.streams()) } }; s.close() }
            return { s.close() }
        }
        override fun close() = Unit
    }
    private object NoWifi : Wifi {
        override fun host(quick: Boolean, onOpen: (String, String, Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit) = onFail()
        override fun join(invite: Invite, onJoined: (Streams) -> Unit, onFail: () -> Unit) = onFail()
        override fun close() = Unit
    }

    private fun Socket.streams() = Streams(getInputStream(), getOutputStream(), ::close)
    private fun post(f: () -> Unit) { android.os.Handler(Looper.getMainLooper()).post(f) }

    private inner class Ears(val onStreams: (Streams, Boolean, Boolean) -> Unit) : Nearby {
        @Volatile var searching = false
        override var gathers = false
        override fun renew() = Unit
        override fun watch(on: Boolean) = Unit
        override fun search() { searching = true; pals.forEach(::meet) }
        override fun rest() { searching = false }
        override fun avoidLast(ms: Long) = Unit
    }

    @Synchronized private fun meet(p: Pal) {
        if (!ears.searching || !ears.gathers || !p.searching) return
        p.searching = false
        val (x, y) = ServerSocket(0, 1, loop).use { s -> Socket(loop, s.localPort).let { it to s.accept() } }
        p.bluetooth = x
        p.main { p.link.attach(x.streams(), true, stranger = true) }
        post { ears.onStreams(y.streams(), false, false) }
    }

    private inner class Pal(id: Char, override val myName: String, known: Boolean = true) : Peers, Disk, Radio, Wifi, Link.Events {
        override val myId = id.toString().repeat(16)
        private val exec = Executors.newSingleThreadExecutor()
        val main: (() -> Unit) -> Unit = { exec.execute(it) }
        fun <R> on(f: () -> R): R = exec.submit(Callable { f() }).get()
        val secrets = ConcurrentHashMap<String, ByteArray>()
        override val hasPeers get() = secrets.isNotEmpty()
        override fun secret(id: String) = secrets[id]
        override fun name(id: String): String? = null
        override fun remember(id: String, secret: ByteArray) { secrets[id] = secret }
        override fun rename(id: String, name: String) = Unit
        override val room = 10_000_000_000L
        override val inbox = tmp.newFolder()
        @Volatile var saved: ByteArray? = null
        @Volatile var slow = 0L
        override fun open(ref: Any) = null
        override fun save(file: File, meta: Msg.Meta): Boolean { saved = file.readBytes(); return true }
        @Volatile var searching = false
        @Volatile var bluetooth: Socket? = null
        @Volatile var wifi: Socket? = null
        override fun search() { searching = true; meet(this) }
        override fun rest() { searching = false }
        override fun avoidLast(ms: Long) = Unit
        override fun host(quick: Boolean, onOpen: (String, String, Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit) = onFail()
        override fun join(invite: Invite, onJoined: (Streams) -> Unit, onFail: () -> Unit) {
            thread(isDaemon = true) { runCatching { Socket(loop, invite.port) }.onSuccess { wifi = it; main { onJoined(it.streams()) } }.onFailure { main(onFail) } }
        }
        override fun close() = Unit
        @Volatile var state: LinkState = LinkState.Off
        @Volatile var stage: Stage? = null
        override fun onLink(state: LinkState) { this.state = state }
        override fun onBump() = Unit
        override fun onProgress(progress: Progress) = Unit
        override fun onUnsent(unsent: List<OutFile>) = Unit
        override fun onPeerStage(stage: Stage?) { this.stage = stage }
        override fun onPeerPreview(index: Int, image: ByteArray) = Unit
        override fun onPeerDrag(position: Float) = Unit
        val link = Link(this, this, this, this, main, { System.nanoTime() / 1_000_000 }, this)
        init {
            pals += this
            if (known) Random.nextBytes(32).let { secrets[Prefs(app).myId] = it; Prefs(app).remember(myId, it) }
        }
        fun start() = apply { on { link.start() } }
        fun leave() { bluetooth?.close(); wifi?.close() }
        fun stop() { on { link.stop() }; exec.shutdown() }
    }

    private val game = Random.nextBytes(6_000_000)
    private val engine by lazy { Engine(app, nearby = { streams, _, _ -> Ears(streams).also { ears = it } }, wifi = NoWifi, net = network) }
    private val s get() = engine.state.value
    private fun names(f: (Friend) -> Boolean) = s.friends.filter(f).map { it.name }.toSet()

    private fun until(what: String, f: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000
        while (!f()) {
            if (System.nanoTime() > end) throw AssertionError("never happened: $what. ${s.scene} ${s.notice} ${s.friends} ${pals.map { "${it.myName} ${it.state}" }}")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(5)
        }
    }

    @Before fun chooseGame() {
        FakeStorage.home = tmp.newFolder("phone")
        Robolectric.buildContentProvider(FakeStorage::class.java).create(ProviderInfo().apply {
            authority = FakeStorage.AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
            writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
        })
        File(FakeStorage.home, "Game").mkdir()
        File(FakeStorage.home, "Game/game.apk").writeBytes(game)
        engine.onVisible(true)
        engine.addFolder(DocumentsContract.buildTreeDocumentUri(FakeStorage.AUTHORITY, "primary:Game"))
        until("chosen") { s.files.size == 1 && !s.adding }
    }

    @After fun stop() {
        engine.disperse()
        pals.forEach { it.stop() }
    }

    @Test fun `one swipe sends to everyone who isn't left out, and a tap to who was`() {
        val (liv, nick, sam) = listOf("Liv", "Nick", "Sam").mapIndexed { i, n -> Pal('a' + i, n).start() }
        engine.gather()
        until("all three") { names { (it.link as? LinkState.Ready)?.fast == true }.size == 3 && pals.all { it.stage?.count == 1 } }
        assertEquals(Scene.GATHERING, s.scene)
        assertEquals("To 3 phones", s.words().first)
        engine.tap(sam.myId)
        until("Sam sees that it's gone") { sam.stage == null }
        engine.send()
        until("sent") { s.scene == Scene.SHARED }
        // In the order in which they came.
        assertTrue(s.words().second, s.words().second in listOf("Liv and Nick have it.", "Nick and Liv have it."))
        listOf(liv, nick).forEach { assertArrayEquals(game, it.saved) }
        assertEquals(null, sam.saved)
        engine.tap(sam.myId)
        until("Sam too") { s.scene == Scene.SHARED && names { it.done }.size == 3 }
        assertArrayEquals(game, sam.saved)
        engine.disperse()
        assertTrue("nothing is left to send", !s.gathering && s.files.isEmpty() && s.friends.isEmpty())
        until("back to one phone at a time") { ears.searching && !ears.gathers }
    }

    @Test fun `who drops out can have it again, and the files stay chosen until then`() {
        val (liv, nick) = listOf("Liv", "Nick").mapIndexed { i, n -> Pal('a' + i, n).start() }
        engine.gather()
        until("both") { names { it.there }.size == 2 }
        engine.send()
        nick.leave()
        until("over") { s.scene == Scene.SHARED }
        assertArrayEquals(game, liv.saved)
        assertEquals("Sent to 1 of 2" to "Nick lost the connection.", s.words())
        until("Nick is back") { s.friends.any { it.name == "Nick" && it.open && (it.link as LinkState.Ready).fast } }
        engine.shareAgain()
        until("both have it") { s.scene == Scene.SHARED && names { it.done } == setOf("Liv", "Nick") }
        assertArrayEquals(game, nick.saved)
        assertFalse(s.friends.any { it.moving })
    }

    @Test fun `a new friend shows a code first`() {
        val jo = Pal('d', "Jo", known = false).start()
        engine.gather()
        until("the code") { s.scene == Scene.CODE && jo.state is LinkState.Code }
        assertEquals(s.code!!.code, (jo.state as LinkState.Code).code)
        engine.answerCode(true)
        until("waiting for Jo") { s.scene == Scene.GATHERING && s.friends.single().words() == "Waiting for a yes" }
        jo.on { jo.link.answerCode(true) }
        until("in") { s.friends.single().let { it.there && it.name == "Jo" } && jo.stage != null }
        assertTrue(Prefs(app).everyone.contains(jo.myId))
    }
}

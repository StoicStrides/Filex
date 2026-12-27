package app.filex

import android.app.job.JobScheduler
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import app.filex.core.OutFile
import app.filex.core.Stage
import app.filex.core.Streams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File
import java.io.IOException
import java.time.Duration

/** When Filex may use the internet, and when it may not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FarAwayTest {
    private val app get() = ApplicationProvider.getApplicationContext<FilexApp>()
    private val network get() = app.getSystemService(ConnectivityManager::class.java)
    private val mum = "0123456789abcdef"

    private class Pretend : Node {
        @Volatile var opened = 0
        @Volatile var isOpen = false
        override fun open(onProgress: (Int) -> Unit) { opened++; isOpen = true; onProgress(45) }
        override fun close() { isOpen = false }
        override fun host(seed: ByteArray, onStreams: (Streams) -> Unit) = throw IOException()
        override fun dial(address: String, seconds: Long, lane: Int) = throw IOException()
    }

    private fun settle() = repeat(5) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(40)
    }

    private fun wifi(free: Boolean) {
        val c = ShadowNetworkCapabilities.newInstance()
        if (free) shadowOf(c).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) else shadowOf(c).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        shadowOf(network).networkCallbacks.toList().forEach { it.onCapabilitiesChanged(network.activeNetwork!!, c) }
        settle()
    }

    @Test fun `nothing goes online before someone is turned on`() {
        val node = Pretend()
        val engine = Engine(app, node)
        engine.setFarMobile(true)
        engine.setFarAlways(true)
        settle()
        Prefs(app).remember(mum, ByteArray(32))
        Prefs(app).rename(mum, "Mum")
        engine.onWokenUp()
        wifi(true)
        assertEquals(0, node.opened)
        assertEquals("there is nothing to listen for either", 0, shadowOf(network).networkCallbacks.size)
        assertFalse(engine.state.value.people.single().on)

        engine.setFar(mum, true)
        wifi(true)
        assertTrue(node.isOpen && engine.state.value.people.single().on)
        engine.setFar(mum, false)
        settle()
        assertFalse(node.isOpen)
        assertEquals(0, shadowOf(network).networkCallbacks.size)
    }

    @Test fun `mobile data is left alone unless it's allowed`() {
        Prefs(app).remember(mum, ByteArray(32))
        val node = Pretend()
        val engine = Engine(app, node)
        engine.setFarAlways(true)
        engine.setFar(mum, true)
        wifi(false)
        assertFalse(node.isOpen)
        assertTrue(engine.state.value.farPaused)
        wifi(true)
        assertTrue(node.isOpen && !engine.state.value.farPaused)
        assertEquals("Connecting to Tor, 45%", engine.state.value.let { it.standing(it.people.single()) })
        wifi(false)
        assertFalse("and it stops when the Wi-Fi goes", node.isOpen)
        engine.setFarMobile(true)
        settle()
        assertTrue(node.isOpen)
    }

    @Test fun `a computer can be far away like a phone`() {
        val pcs = Prefs(app, computers = true)
        val desk = "fedcba9876543210"
        assertEquals("the computer knows this phone by the same number", Prefs(app).myId, pcs.myId)
        Prefs(app).remember(mum, ByteArray(32))
        pcs.remember(desk, ByteArray(32) { 1 })
        pcs.rename(desk, "Desktop")
        val node = Pretend()
        val engine = Engine(app, node)
        engine.setFarAlways(true)
        engine.setFar(desk, true)
        wifi(true)
        assertEquals(setOf("Desktop"), engine.state.value.people.filter { it.computer }.map { it.name }.toSet())
        assertTrue(node.isOpen)
        assertEquals(listOf("Desktop"), engine.state.value.away.map { it.name })
        // Forgetting the phones leaves it alone, and forgetting the computers ends it.
        engine.forgetAll()
        settle()
        assertTrue(node.isOpen)
        engine.forgetPcs()
        settle()
        assertFalse(node.isOpen)
        assertTrue(engine.state.value.people.isEmpty())
    }

    @Test fun `pairing with someone far away goes online for as long as that takes, on any network`() {
        val node = Pretend()
        val engine = Engine(app, node)
        engine.onVisible(true)
        settle()
        assertEquals(0, node.opened)
        engine.meet()
        wifi(false)
        val s = engine.state.value
        assertEquals(Scene.MEET, s.scene)
        assertTrue("mobile data will do", node.isOpen && s.tor == 45)
        assertEquals("Pairing far away", LinkService.standby.value?.text)
        assertFalse(engine.enter("hello"))
        assertTrue(engine.enter("Here you go: " + MeetCode.make().text))
        assertEquals("Looking for them", engine.state.value.words().first)
        engine.stopMeeting()
        settle()
        assertFalse(node.isOpen)
        assertTrue(engine.state.value.meet == null && LinkService.standby.value == null)
        assertEquals("nothing left to listen for", 0, shadowOf(network).networkCallbacks.size)
    }

    @Test fun `what waits for someone keeps Filex going, through closing it and through a restart`() {
        Prefs(app).remember(mum, ByteArray(32))
        Prefs(app).rename(mum, "Mum")
        val picked = Uri.parse("content://somewhere/picked")
        val shared = Uri.parse("content://somewhere/shared")
        val resolver = shadowOf(app.contentResolver)
        for (u in listOf(picked, shared)) resolver.registerInputStreamSupplier(u) { "hello".byteInputStream() }
        val node = Pretend()
        val engine = Engine(app, node)
        engine.onVisible(true)
        engine.setFar(mum, true)
        wifi(true)
        assertFalse(engine.asksToStay())
        engine.wait(OutFile(picked, "picked.jpg", "image/jpeg", 5), OutFile(shared, "shared.jpg", "image/jpeg", 5))
        until("on the shelf") { File(app.filesDir, "waiting/$mum.json").exists() }
        assertEquals(2, engine.state.value.people.single().waiting)
        assertEquals("2 files waiting for Mum", LinkService.standby.value?.text)
        assertTrue("asked once", engine.asksToStay() && !engine.asksToStay())
        assertEquals(1, app.getSystemService(JobScheduler::class.java).allPendingJobs.size)
        // The screen goes away, and later the minute is over.
        engine.onHidden()
        engine.onClosed()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(70))
        settle()
        assertTrue("still there for her", node.isOpen && engine.waits)
        assertEquals(2, engine.state.value.people.single().waiting)

        // Android starts it again after a restart.
        LinkService.standby.value = null
        val later = Pretend()
        val again = Engine(app, later)
        again.onWokenUp()
        assertEquals("Files are waiting", LinkService.standby.value?.text)
        wifi(true)
        until("back") { again.state.value.people.single().waiting == 2 }
        assertTrue(later.isOpen)
        assertEquals("2 files waiting for Mum", LinkService.standby.value?.text)
        // Taken back, so there's no reason to stay.
        again.takeBack(again.state.value.people.single().id)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        settle()
        assertFalse(later.isOpen || again.waits)
        assertEquals(null, LinkService.standby.value)
        assertTrue(app.getSystemService(JobScheduler::class.java).allPendingJobs.isEmpty())
        until("nothing left") { File(app.filesDir, "waiting").listFiles().orEmpty().isEmpty() }
    }

    private fun Engine.wait(vararg files: OutFile) {
        val far = Engine::class.java.getDeclaredField("far").apply { isAccessible = true }.get(this) as Far
        far.person(mum)!!.send(Parcel(files.toList(), Stage(files.size, 10, emptyList())))
        settle()
    }

    private fun until(what: String, test: () -> Boolean) {
        repeat(100) { if (test()) return else settle() }
        throw AssertionError("still waiting: $what")
    }

    @Test fun `lasting access is asked for and given back, but never that of a folder to save in`() {
        val resolver = app.contentResolver
        val taken = { resolver.persistedUriPermissions.map { it.uri }.toSet() }
        fun doc(tree: String, name: String) = DocumentsContract.buildDocumentUriUsingTree(DocumentsContract.buildTreeDocumentUri("docs", tree), "$tree/$name")
        val album = DocumentsContract.buildTreeDocumentUri("docs", "Album")
        val music = DocumentsContract.buildTreeDocumentUri("docs", "Music")
        val photo = Uri.parse("content://media/picker/0/1")
        val held = HeldUris(resolver) { listOf(music) }
        resolver.takePersistableUriPermission(music, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val own = File(app.cacheDir, "own")
        val all = listOf(doc("Album", "1.flac"), doc("Album", "2.flac"), doc("Music", "3.flac"), photo, own)
        assertEquals("only its own file has to be copied", listOf<Any>(own), held.hold(all))
        assertEquals(setOf(music, album, photo), taken())
        held.letGo(listOf(all[0], photo), setOf(all[1]))
        assertEquals("someone else still needs the album", setOf(music, album), taken())
        held.letGo(all, emptySet())
        assertEquals(setOf(music), taken())
        for (ref in all) assertEquals(ref, held.read(held.write(ref)))
        // Android would throw out the oldest ones, so there's a limit.
        val many = List(600) { Uri.parse("content://media/picker/0/${it + 10}") }
        assertEquals(151, held.hold(many).size)
        assertTrue(music in taken())
    }

    @Test fun `not asking ends when someone is turned off or forgotten`() {
        for (id in listOf(mum, "fedcba9876543210")) Prefs(app).remember(id, ByteArray(32))
        val engine = Engine(app, Pretend())
        val quiet = { engine.state.value.people.filter { it.noAsk }.map { it.peer } }
        engine.setNoAsk(mum, true)
        assertTrue("only for those who are on", quiet().isEmpty() && Prefs(app).noAsk.isEmpty())
        engine.setFar(mum, true)
        assertTrue("off to begin with", quiet().isEmpty())
        engine.setNoAsk(mum, true)
        assertEquals(listOf(mum), quiet())
        engine.setFar("fedcba9876543210", true)
        assertEquals("only her", listOf(mum), quiet())
        engine.setFar(mum, false)
        engine.setFar(mum, true)
        assertTrue(quiet().isEmpty())
        engine.setNoAsk(mum, true)
        engine.forgetAll()
        assertTrue(Prefs(app).noAsk.isEmpty())
    }

    @Test fun `forgetting the phones ends it`() {
        Prefs(app).remember(mum, ByteArray(32))
        val node = Pretend()
        val engine = Engine(app, node)
        engine.setFarAlways(true)
        engine.setFar(mum, true)
        wifi(true)
        assertTrue(node.isOpen)
        Prefs(app).forgetAll()
        engine.setFar("someone else", true)
        settle()
        assertFalse(node.isOpen)
        assertTrue(engine.state.value.people.isEmpty())
    }
}

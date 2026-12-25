package app.filex

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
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
import java.io.IOException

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

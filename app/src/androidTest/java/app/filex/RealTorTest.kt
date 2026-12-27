package app.filex

import android.app.Application
import android.Manifest
import android.net.ConnectivityManager
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.filex.core.LinkState
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Streams
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/**
 * Filex as it is, on Android, over the public Tor network. The other phone is a second Filex in the same
 * process, so everything goes out to the internet and comes back in. GitHub runs this for every pull request.
 */
@RunWith(AndroidJUnit4::class)
class RealTorTest {
    @get:Rule val allowed: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS,
    )
    private val app = ApplicationProvider.getApplicationContext<FilexApp>()

    /** One Tor for both. */
    private class Shared(private val tor: Tor) : Node {
        private val all = CopyOnWriteArrayList<(Int) -> Unit>()
        private var last = 0
        private var open = 0
        @Volatile var starts = 0

        @Synchronized override fun open(onProgress: (Int) -> Unit) {
            all += onProgress
            if (open++ == 0) starts++
            if (open == 1) tor.open { p -> last = p; say("Tor is at $p%"); all.forEach { it(p) } } else onProgress(last)
        }
        @Synchronized override fun close() {
            if (--open == 0) {
                all.clear()
                last = 0
                tor.close()
            }
        }
        override fun forget() = tor.forget()
        override fun host(seed: ByteArray, onStreams: (Streams) -> Unit) = runCatching { tor.host(seed) { say("a visitor"); onStreams(it) } }.also { say("door: ${it.exceptionOrNull() ?: "open"}") }.getOrThrow()
        override fun dial(address: String, seconds: Long, lane: Int) = runCatching { tor.dial(address, seconds, lane) }.also { say("call: ${it.exceptionOrNull() ?: "through"}") }.getOrThrow()
    }

    /** With settings of its own. Another test can have opened the app itself, and that would answer in its place. */
    private val apart = object : Application() {
        init { attachBaseContext(app) }
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("test-$name", mode)
    }

    private fun <R> main(block: () -> R): R {
        var r: Result<R>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { r = runCatching(block) }
        return r!!.getOrThrow()
    }

    private fun timed(what: String, block: () -> Unit) {
        val t = System.nanoTime()
        block()
        say("$what: ${(System.nanoTime() - t) / 100_000_000 / 10.0} s")
    }

    @Test fun filesGoOutThroughTorAndComeBackIn() {
        say("Android ${android.os.Build.VERSION.SDK_INT}, which calls itself ${InetAddress.getLoopbackAddress()}")
        val tor = Tor(app)
        val node = Shared(tor)
        val secret = Random.nextBytes(32)
        val prefs = Prefs(apart)
        val mum = FarPhone("b".repeat(16), "Mum", File(app.cacheDir, "mum"), node, quietMs = 60_000, waitMs = 4_000L..60_000L)
        prefs.remember(mum.myId, secret)
        prefs.rename(mum.myId, "Mum")
        mum.secrets[prefs.myId] = secret
        val engine = main { Engine(apart, node).also { it.setFarMobile(true); it.setFarAlways(true); it.setFar(mum.myId, true) } }
        val now = { engine.state.value }
        mum.on { far.set(listOf(prefs.myId)); far.open() }
        timed("connected to Tor") { until("Tor", 240) { now().tor == 100 } }
        // Why the first version never got through.
        val port = Tor::class.java.getDeclaredField("port").apply { isAccessible = true }.getInt(tor)
        say("calling Tor at ${InetAddress.getLoopbackAddress()}: ${runCatching { Socket(InetAddress.getLoopbackAddress(), port).close() }.exceptionOrNull() ?: "answers"}")
        say("calling Tor at ${TorNode.HERE}: ${runCatching { Socket(TorNode.HERE, port).close() }.exceptionOrNull() ?: "answers"}")
        timed("found each other") { until("each other, ${now().people}", 400) { mum.ready && now().people.single().link is LinkState.Ready } }

        for ((round, mb) in listOf(4, 25).withIndex()) {
            // From Mum to the real app, which asks first and then saves it where Android keeps files.
            val photo = OutFile(Random.nextBytes(mb * 1_000_000), "from mum $mb.bin", "application/octet-stream", mb * 1_000_000L)
            mum.send(prefs.myId, photo)
            until("asked", 90) { now().guest != null }
            assertEquals(Scene.ASKED, now().copy(allowed = true).scene)
            main { engine.answer(true) }
            timed("$mb MB in") { until("got it", 400) { now().progress?.outcome == Outcome.DONE && now().received.size == 1 } }
            val saved = now().received.single()
            assertArrayEquals(photo.ref as ByteArray, app.contentResolver.openInputStream(saved.uri)!!.use { it.readBytes() })

            // And the same file back, the way a person would send it.
            main { engine.finish(); engine.add(listOf(saved.uri)) }
            until("chosen", 20) { now().files.size == 1 && !now().adding }
            main { engine.arm(now().people.single().id); engine.send() }
            until("Mum is asked", 90) { mum.ask != null }
            mum.answer(true)
            timed("$mb MB out") { until("Mum has it", 400) { mum.saved.size == round + 1 && now().people.single().waiting == 0 } }
            assertArrayEquals(photo.ref as ByteArray, mum.saved.last().second)
            main { engine.finish() }
        }

        // From Wi-Fi to mobile data, and back. Android only tells Filex, and Tor would never notice.
        val networks = app.getSystemService(ConnectivityManager::class.java)
        for (wifi in listOf("disable", "enable")) {
            // They share Tor here, and only this phone moves.
            mum.on { far.close() }
            Thread.sleep(3_000)
            val before = networks.activeNetwork
            val starts = node.starts
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("svc wifi $wifi").close()
            timed("Wi-Fi $wifi, until Android has another network") { until("another network", 90) { networks.activeNetwork.let { it != null && it != before } } }
            until("a new start for Tor", 20) { node.starts > starts }
            mum.on { far.open() }
            timed("found each other on the other network") { until("each other there", 400) { mum.ready && now().people.single().link is LinkState.Ready } }
            val note = OutFile(Random.nextBytes(500_000), "$wifi.bin", "application/octet-stream", 500_000)
            mum.send(prefs.myId, note)
            until("asked there", 90) { now().guest != null }
            main { engine.answer(true) }
            until("got it there", 200) { now().progress?.outcome == Outcome.DONE && now().received.size == 1 }
            assertArrayEquals(note.ref as ByteArray, app.contentResolver.openInputStream(now().received.single().uri)!!.use { it.readBytes() })
            main { engine.finish() }
        }

        // Closed and opened again, like switching to another app for a while.
        main { engine.setFar(mum.myId, false) }
        mum.on { far.close() }
        Thread.sleep(5_000)
        assertTrue(now().tor == 0)
        main { engine.setFar(mum.myId, true) }
        mum.on { far.open() }
        timed("found each other again") { until("each other again", 400) { mum.ready && now().people.single().link is LinkState.Ready } }
    }

    private companion object {
        fun say(text: String) = Log.i("FilexTest", text).let { }
    }
}

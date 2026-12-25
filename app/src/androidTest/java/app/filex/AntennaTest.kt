package app.filex

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.filex.core.Streams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/** What Filex asks of a real Android to reach several phones at once. There's only one phone here, so nobody else comes. */
class AntennaTest {
    @get:Rule val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.NEARBY_WIFI_DEVICES,
    )
    private val app get() = ApplicationProvider.getApplicationContext<Context>()
    private fun say(what: String) { Log.i("FilexTest", what) }
    private fun main(f: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(f)

    private fun until(seconds: Int, f: () -> Boolean): Boolean {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!f()) if (System.nanoTime() > end) return false else Thread.sleep(50)
        return true
    }

    private fun log() = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-s", "Filex:W")).inputStream.bufferedReader().readText()

    @Test fun oneWifiNetworkLetsSeveralIn() {
        val wifi = WifiDirect(app)
        val names = CopyOnWriteArrayList<String>()
        val ports = CopyOnWriteArrayList<Int>()
        val came = CopyOnWriteArrayList<Streams>()
        var failed = 0
        for (quick in listOf(true, false)) {
            if (names.isEmpty()) main { wifi.open(quick, false, { name, _ -> names += name }, { failed++ }) }
            until(20) { names.isNotEmpty() || failed > if (quick) 0 else 1 }
        }
        if (names.isEmpty()) return say("Wi-Fi Direct: this Android can't open a network")
        main { wifi.open(true, true, { name, _ -> names += name }, { failed++ }) }
        assertTrue("used again", until(10) { names.size == 2 })
        assertEquals(names[0], names[1])
        repeat(3) { main { wifi.door({ ports += it }, { came += it }, { failed++ }) } }
        assertTrue("three doors", until(10) { ports.size == 3 })
        val mine = NetworkInterface.getNetworkInterfaces().toList().filter { it.name.startsWith("p2p") }.flatMap { it.inetAddresses.toList() }.first { it is Inet4Address }
        val sockets = ports.map { p -> Socket().apply { connect(InetSocketAddress(mine, p), 5_000) } }
        assertTrue("all three came in", until(10) { came.size == 3 })
        sockets.forEach { it.close() }
        main { wifi.close() }
        say("Wi-Fi Direct: one network, used twice, and three came in")
    }

    @Test fun askingOthersToComeFitsInTheAnnouncement() {
        if (app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled != true) return say("Bluetooth: none here")
        val problems = CopyOnWriteArrayList<String>()
        val before = log()
        val radio = BleRadio(app, { _, _, _ -> }, { it?.let(problems::add) })
        main {
            radio.gathers = true
            radio.search()
        }
        Thread.sleep(4_000)
        main { radio.rest() }
        val log = log().removePrefix(before)
        assertFalse(log, "failed" in log || "can't search" in log)
        assertTrue("$problems", problems.isEmpty())
        say("Bluetooth: announcing and looking at the same time works")
    }
}

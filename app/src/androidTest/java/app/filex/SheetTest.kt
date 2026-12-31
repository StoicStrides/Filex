package app.filex

import android.Manifest
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The settings come to rest wherever they're thrown. */
class SheetTest {
    @get:Rule val allowed: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACCESS_MEDIA_LOCATION,
    )
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app = tools.targetContext.applicationContext as FilexApp
    private val prefs = Prefs(app)
    private val people = List(9) { "%016x".format(it + 1) }
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(command)).bufferedReader().readText()

    private fun find(text: String): Rect? {
        fun look(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? = if (n == null || n.text?.toString() == text) n else (0 until n.childCount).firstNotNullOfOrNull { look(n.getChild(it)) }
        return look(tools.uiAutomation.rootInActiveWindow)?.let { n -> Rect().also(n::getBoundsInScreen) }
    }
    private fun wait(text: String): Rect {
        val end = System.nanoTime() + 40_000_000_000
        while (true) find(text)?.let { return it } ?: if (System.nanoTime() > end) throw AssertionError("no $text") else Thread.sleep(200)
    }
    private fun tap(r: Rect) = shell("input tap ${r.centerX()} ${r.centerY()}")

    @Before fun open() {
        for (id in people) { prefs.remember(id, ByteArray(32) { 1 }); prefs.rename(id, "Phone ${id.last()}") }
        tools.runOnMainSync { app.engine.setLook(app.engine.state.value.look.copy(glass = false)); app.engine.call(null, "") }
    }
    @After fun close() { tools.runOnMainSync { app.engine.forgetAll() } }

    @Test fun settingsComeToRest() {
        shell("am start -n ${app.packageName}/.MainActivity")
        tap(wait("Settings"))
        val done = wait("Done")
        Thread.sleep(1_500)
        val rest = find("Done")!!.top
        // A list that's longer than the screen.
        tap(wait("Devices"))
        wait("Back")
        Thread.sleep(800)
        val (w, h) = tools.targetContext.resources.displayMetrics.run { widthPixels to heightPixels }
        val seen = ArrayList<List<Int>>()
        for (n in 0 until 4) {
            shell("input swipe ${w / 2} ${h * 3 / 4} ${w / 2} ${h / 4} 60")
            shell("input swipe ${w / 2} ${h * 3 / 4} ${w / 2} ${h / 5} 40")
            Thread.sleep(1_200)
            seen += List(12) { Thread.sleep(80); find("Done")?.top ?: -1 }
        }
        android.util.Log.w("Filex", "SHEET rest $rest first ${done.top} then $seen")
        assertTrue("it's at $rest, and then $seen", seen.flatten().all { it == rest })
        assertEquals(rest, find("Done")!!.top)
        assertTrue("all the way down", find("Pair another device") != null)
    }
}

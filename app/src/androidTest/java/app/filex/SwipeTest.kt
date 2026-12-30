package app.filex

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.filex.core.Lan
import app.filex.core.OutFile
import app.filex.core.Outcome
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.random.Random

/** Photos shared from another app go to the computer that was picked in Android's share menu, and keep going when Filex is swiped away. */
class SwipeTest {
    @get:Rule val allowed: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACCESS_MEDIA_LOCATION,
    )
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app = tools.targetContext.applicationContext as FilexApp
    private val pc = NearbyPc(app)
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(command)).bufferedReader().readText()
    private fun main(f: Engine.() -> Unit) = tools.runOnMainSync { app.engine.f() }
    private fun until(what: String, seconds: Int = 30, f: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!f()) if (System.nanoTime() > end) throw AssertionError("never happened: $what, with ${app.engine.state.value.words()}") else Thread.sleep(50)
    }

    @Before fun open() {
        Lan.allowLoopback = true
        // The emulator draws glass without a graphics chip, and falls over now and then.
        main { setLook(state.value.look.copy(glass = false)) }
    }
    @After fun close() {
        pc.on { hub.stop() }
        main { finish(); clearFiles(); forgetPcs() }
        Lan.allowLoopback = false
        shell("rm -r /sdcard/DCIM/Swipe")
    }

    private fun photos(count: Int): Map<String, Pair<String, ByteArray>> {
        val all = List(count) { "swipe${System.nanoTime()}.jpg" to Random.nextBytes(9_000_000 + it) }
        shell("mkdir -p /sdcard/DCIM/Swipe")
        for ((name, bytes) in all) {
            File(app.getExternalFilesDir(null)!!, name).writeBytes(bytes)
            shell("cp /sdcard/Android/data/${app.packageName}/files/$name /sdcard/DCIM/Swipe/$name")
            File(app.getExternalFilesDir(null)!!, name).delete()
        }
        shell("content call --uri content://media/ --method scan_volume --arg external_primary")
        val list = shell("content query --uri content://media/external/images/media --projection _id:_display_name")
        return all.associate { (name, bytes) -> name to ("content://media/external/images/media/" + Regex("_id=(\\d+), _display_name=$name").find(list)!!.groupValues[1] to bytes) }
    }

    private fun share(uri: String, to: String? = null) = shell(
        "am start -n ${app.packageName}/.MainActivity -a android.intent.action.SEND -t image/jpeg -d $uri --eu android.intent.extra.STREAM $uri --grant-read-uri-permission" +
            if (to == null) "" else " --es ${Intent.EXTRA_SHORTCUT_ID} $to",
    )

    @Test fun sendingGoesOnWithoutTheScreen() {
        shell("am start -n ${app.packageName}/.MainActivity")
        until("the screen is there") { app.engine.state.value.allowed }
        main { pairPc() }
        pc.on { hub.start(); hub.pair(true) }
        until("the code") { app.engine.state.value.scene == Scene.CODE }
        main { answerCode(true) }
        until("paired") { app.engine.state.value.computers.singleOrNull()?.name == "Desk" }
        val menu = app.getSystemService(ShortcutManager::class.java)
        until("in the share menu") { menu.dynamicShortcuts.any { it.id == pc.myId && it.shortLabel == "Desk" } }

        // Both can go by another name.
        main { call(null, "Oppo") }
        until("the computer hears about it") { pc.phone == "Oppo" }
        main { call(pc.myId, "Big PC") }
        until("another name here") { app.engine.state.value.computers.single().name == "Big PC" && menu.dynamicShortcuts.any { it.shortLabel == "Big PC" } }
        main { call(null, ""); call(pc.myId, "") }
        until("as it was") { app.engine.state.value.computers.single().name == "Desk" && pc.phone == app.engine.state.value.myName }

        // What it sends is in the list of recent ones, also once it's off the screen.
        pc.on { hub.ready.single().link.session!!.send(listOf("one", "two").map { OutFile(it.toByteArray(), "$it.txt", "text/plain", 3) }) }
        until("arrived") { app.engine.state.value.scene == Scene.GOT }
        main { finish() }
        val recent = app.engine.state.value.recent.first()
        assertEquals(listOf("Desk", "one.txt", "two.txt"), listOf(recent.from) + recent.files.map { it.name })
        for (f in recent.files) {
            val uri = Uri.parse(f.ref)
            assertTrue(app.engine.has(uri))
            assertEquals("primary:Download/Filex", app.engine.folderOf(uri)!!.lastPathSegment)
            app.contentResolver.delete(uri, null, null)
            assertTrue("it knows when one is gone", !app.engine.has(uri))
        }
        main { clearRecent() }
        assertEquals(0, app.engine.state.value.recent.size)

        // The computer isn't there yet when it's picked. The files go to it once it is.
        pc.on { hub.stop() }
        until("gone") { app.engine.state.value.computers.isEmpty() }
        val photos = photos(4)
        val uris = photos.values.map { Uri.parse(it.first) }
        share(photos.values.first().first, pc.myId)
        until("chosen") { app.engine.state.value.files.size == 1 }
        pc.on { hub.start() }
        until("ready to go to the computer") { app.engine.state.value.let { s -> s.armed && s.computers.any { it.id == s.via && it.peer == pc.myId } } }
        // It asks which folder, and what's added later goes along.
        until("it asks where") { app.engine.state.value.asksFolder }
        main { putIn(state.value.files, "m"); settle(true) }
        photos.values.drop(1).forEach { share(it.first) }
        until("all chosen") { app.engine.state.value.files.size == 4 && !app.engine.state.value.adding }

        main { send() }
        until("on their way") { (app.engine.state.value.progress?.doneBytes ?: 0) > 1_000_000 }
        assertEquals(listOf("Memories"), app.engine.state.value.stops.map { it.name })
        val task = app.getSystemService(ActivityManager::class.java).appTasks.single().taskInfo!!.taskId
        // The same as swiping it away.
        shell("am stack remove $task")
        until("the screen is gone") { app.getSystemService(ActivityManager::class.java).appTasks.isEmpty() }
        assertTrue("not over yet", pc.saved.size < 4)
        until("over", 90) { app.engine.state.value.progress?.finished != false }
        until("all there") { pc.saved.size == 4 }
        assertEquals(0, app.engine.state.value.progress?.failedFiles ?: 0)
        assertEquals(Outcome.DONE, app.engine.state.value.progress?.outcome ?: Outcome.DONE)
        for ((name, photo) in photos) assertArrayEquals(name, photo.second, pc.saved[name])
        assertEquals(setOf("m"), photos.keys.map { pc.places[it] }.toSet())
        // Filex doesn't hold on to what it no longer needs.
        until("not readable any more") { uris.none { app.checkUriPermission(it, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED } }
    }
}

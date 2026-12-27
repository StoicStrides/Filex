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
import app.filex.core.Disk
import app.filex.core.Hub
import app.filex.core.Lan
import app.filex.core.LanCaller
import app.filex.core.Link
import app.filex.core.LinkState
import app.filex.core.Msg
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Peers
import app.filex.core.Progress
import app.filex.core.Spot
import app.filex.core.Stage
import app.filex.core.Streams
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.net.DatagramSocket
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.random.Random

/** Photos shared from another app go to the computer that was picked in Android's share menu, and keep going when Filex is swiped away. */
class SwipeTest {
    @get:Rule val allowed: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACCESS_MEDIA_LOCATION,
    )
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app = tools.targetContext.applicationContext as FilexApp
    private val pc = Pc()
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(command)).bufferedReader().readText()
    private fun main(f: Engine.() -> Unit) = tools.runOnMainSync { app.engine.f() }
    private fun until(what: String, seconds: Int = 30, f: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!f()) if (System.nanoTime() > end) throw AssertionError("never happened: $what, with ${app.engine.state.value.words()}") else Thread.sleep(50)
    }

    /** A computer in the same process, which only reads a few MB per second. */
    private inner class Pc : Peers, Disk {
        private val exec = Executors.newSingleThreadExecutor()
        fun <R> on(f: Pc.() -> R): R = exec.submit(Callable { f() }).get()
        override val myId = "c0c0c0c0c0c0c0c0"
        override val myName = "Desk"
        private val secrets = ConcurrentHashMap<String, ByteArray>()
        override val hasPeers get() = secrets.isNotEmpty()
        override fun secret(id: String) = secrets[id]
        override fun name(id: String): String? = null
        override fun remember(id: String, secret: ByteArray) { secrets[id] = secret }
        /** What the phone calls itself. */
        @Volatile var phone: String? = null
        override fun rename(id: String, name: String) { phone = name }
        override fun spots(id: String) = listOf(Spot("", "Filex"), Spot("m", "Memories"))
        val places = ConcurrentHashMap<String, String>()
        override val inbox = File(app.cacheDir, "desk")
        override val room = 10_000_000_000L
        override fun open(ref: Any): InputStream = (ref as ByteArray).inputStream()
        val saved = ConcurrentHashMap<String, ByteArray>()
        override fun save(file: File, meta: Msg.Meta): Boolean {
            places[meta.name] = meta.place
            saved[meta.name] = file.readBytes()
            return file.length() == meta.size
        }

        private fun slow(s: Streams): Streams = Streams(object : InputStream() {
            override fun read() = s.input.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = s.input.read(b, off, minOf(len, 64 * 1024))
                synchronized(secrets) { Thread.sleep(n.coerceAtLeast(0) / 6_000L) }
                return n
            }
        }, s.output, s.close).apply { again = s.again?.let { make -> { slow(make()) } } }

        val caller: LanCaller = LanCaller(
            { exec.execute(it) }, taken = { hub.has(it) }, hearPort = DatagramSocket().use { it.localPort }, onLane = { id, s -> hub.lane(id, s) },
        ) { s, first, computer -> hub.attach(slow(s), first, computer) }
        val hub: Hub = Hub(this, caller, { exec.execute(it) }, { System.nanoTime() / 1_000_000 }, { this }, { true }, { id ->
            object : Link.Events {
                override fun onLink(state: LinkState) { if (state is LinkState.Code && !state.waiting) exec.execute { hub[id]?.answerCode(true) } }
                override fun onBump() = Unit
                override fun onProgress(progress: Progress) = Unit
                override fun onUnsent(unsent: List<OutFile>) = Unit
                override fun onPeerStage(stage: Stage?) = Unit
                override fun onPeerPreview(index: Int, image: ByteArray) = Unit
                override fun onPeerDrag(position: Float) = Unit
            }
        })
    }

    @Before fun open() { Lan.allowLoopback = true }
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

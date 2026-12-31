package app.filex

import app.filex.core.Grounds
import app.filex.core.Found
import app.filex.core.Watch
import app.filex.core.Entry
import app.filex.core.Shared
import app.filex.core.Shelves
import android.Manifest
import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.filex.core.Carrier
import app.filex.core.Itself
import app.filex.core.Lan
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Twice
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random

/** The phone app on a real Android, with a computer nearby: the queue, the clipboard and passing on a new version. */
class TogetherTest {
    @get:Rule val allowed: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACCESS_MEDIA_LOCATION,
    )
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app = tools.targetContext.applicationContext as FilexApp
    private val pc = NearbyPc(app)
    private val s get() = app.engine.state.value
    private val board = app.getSystemService(ClipboardManager::class.java)
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(command)).bufferedReader().readText()
    private fun main(f: Engine.() -> Unit) = tools.runOnMainSync { app.engine.f() }
    private fun until(what: String, seconds: Int = 30, f: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!f()) if (System.nanoTime() > end) throw AssertionError("never happened: $what, with ${s.words()} ${s.queue} ${s.notice}") else Thread.sleep(50)
    }
    private fun show() = shell("am start -n ${app.packageName}/.MainActivity")

    @Before fun open() {
        Lan.allowLoopback = true
        // The emulator draws glass without a graphics chip, and falls over now and then.
        main { setLook(state.value.look.copy(glass = false)) }
        show()
        until("the screen is there") { s.allowed }
        main { readNewsIfAny(); pairPc() }
        pc.on { hub.start(); hub.pair(true) }
        until("the code") { s.scene == Scene.CODE }
        main { answerCode(true) }
        until("paired") { s.computers.singleOrNull()?.name == "Desk" }
    }
    private fun Engine.readNewsIfAny() { if (state.value.news.isNotEmpty()) readNews() }

    @After fun close() {
        pc.on { hub.stop() }
        main { cancel(); finish(); clearFiles(); setSendsClips(false); forgetPcs() }
        Lan.allowLoopback = false
    }

    private fun file(name: String, size: Int): Pair<android.net.Uri, ByteArray> {
        val bytes = Random.nextBytes(size)
        val f = File(app.cacheDir, "clip/$name").apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        return FileProvider.getUriForFile(app, "${app.packageName}.files", f) to bytes
    }

    @Test fun whatIsPickedMeanwhileGoesNext() {
        val desk = s.computers.single().id
        val (movie, first) = file("movie.mp4", 40_000_000)
        val rest = List(3) { file("$it.jpg", 2_000_000) }
        main { add(listOf(movie)) }
        until("chosen") { s.files.size == 1 && !s.adding }
        main { arm(desk); settle(true); send() }
        until("on its way") { (s.progress?.doneBytes ?: 0) > 1_000_000 }
        for ((uri, _) in rest) {
            main { add(listOf(uri)) }
            until("picked") { s.next != null }
            main { queue.pick(state.value.targets.first { it.id == desk }) }
            // It asks which folder, like it always does for a computer.
            until("where") { s.nextGoing != null }
            main { queue.putIn(state.value.next!!.files, "m"); queue.settle() }
        }
        assertEquals(3, s.queue.size)
        main { queue.take(state.value.queue[1].id) }
        // It goes on without the screen.
        shell("am stack remove ${app.getSystemService(ActivityManager::class.java).appTasks.single().taskInfo!!.taskId}")
        until("both of the others", 60) { pc.saved.size == 3 }
        assertArrayEquals(first, pc.saved["movie.mp4"])
        assertArrayEquals(rest[0].second, pc.saved["0.jpg"])
        assertArrayEquals(rest[2].second, pc.saved["2.jpg"])
        assertEquals("m", pc.places["2.jpg"])
        until("nothing left") { s.queue.isEmpty() && s.files.isEmpty() && s.progress?.finished != false }
        show()
    }

    @Test fun picturesAndFilesGoFromClipboardToClipboard() {
        pc.pace = 1_000_000
        val picture = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).apply { for (x in 0 until 300) for (y in 0 until 200) setPixel(x, y, Random.nextInt() or (0xFF shl 24)) }
        val png = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        pc.on { carrier.send(Carrier.picture(png, "Picture.png"), hub.ready.map { it.link }) }
        // The clipboard can only be read while Filex is on the screen.
        fun clip(): ClipData? { var c: ClipData? = null; tools.runOnMainSync { c = board.primaryClip }; return c }
        until("a picture on this clipboard") { clip()?.getItemAt(0)?.uri != null }
        val uri = clip()!!.getItemAt(0).uri
        assertEquals("image/png", app.contentResolver.getType(uri))
        val got = app.contentResolver.openInputStream(uri)!!.use(BitmapFactory::decodeStream)
        assertTrue(picture.sameAs(got))

        // Files are saved, in the folder they came in.
        val song = Random.nextBytes(500_000)
        val folder = File(app.cacheDir, "Together").apply { deleteRecursively(); mkdirs() }
        File(folder, "a.pdf").writeBytes(song)
        File(folder, "b.txt").writeText("hello")
        pc.on { carrier.send(Carrier.files(listOf(folder))!!, hub.ready.map { it.link }) }
        until("saved") { s.recent.firstOrNull()?.files?.size == 2 }
        val recent = s.recent.first()
        assertEquals("Desk", recent.from)
        assertEquals(setOf("a.pdf", "b.txt"), recent.files.map { it.name }.toSet())
        val saved = android.net.Uri.parse(recent.files.first { it.name == "a.pdf" }.ref)
        assertArrayEquals(song, app.contentResolver.openInputStream(saved)!!.use { it.readBytes() })
        assertTrue("it isn't a transfer", s.received.isEmpty() && s.progress == null)
        recent.files.forEach { app.contentResolver.delete(android.net.Uri.parse(it.ref), null, null) }

        // What's copied here goes when Filex opens, once, and only if that's turned on.
        fun leave() { shell("input keyevent HOME"); Thread.sleep(1_500) }
        fun back() { show(); Thread.sleep(2_500) }
        tools.runOnMainSync { board.setPrimaryClip(ClipData.newPlainText("x", "not yet")) }
        leave(); back()
        assertEquals(null, pc.copied)
        main { setSendsClips(true) }
        leave(); back()
        assertEquals("what was there before stays here", null, pc.copied)
        Thread.sleep(50)
        tools.runOnMainSync { board.setPrimaryClip(ClipData.newPlainText("x", "from the phone")) }
        leave(); show()
        until("copied") { pc.copied == "from the phone" }
        pc.copied = null
        leave(); back()
        assertEquals("only once", null, pc.copied)
        val (photo, bytes) = file("photo.jpg", 300_000)
        tools.runOnMainSync { board.setPrimaryClip(ClipData.newUri(app.contentResolver, "x", photo)) }
        leave(); show()
        until("a picture on the computer") { pc.goods?.singleOrNull()?.name == "photo.jpg" }
        assertArrayEquals(bytes, pc.goods!!.single().readBytes())
        // What a computer put there doesn't go back.
        pc.goods = null
        pc.on { hub.clip("from the desk") }
        until("text here") { clip()?.getItemAt(0)?.text == "from the desk" }
        pc.copied = null
        leave(); back()
        assertEquals(null, pc.copied)
    }

    @Test fun whatIsHereAlreadyIsLeftOut() {
        pc.pace = 1_000_000
        pc.date = 1_600_000_000_000
        val day = System.nanoTime().toString()
        fun f(name: String, mime: String, dir: String = "", album: Boolean = false) = OutFile(Random.nextBytes(40_000), name, mime, 40_000, dir, album)
        val files = listOf(
            f("photo $day.jpg", "image/jpeg"), f("film $day.mp4", "video/mp4"), f("letter $day.pdf", "application/pdf"),
            f("1.txt", "text/plain", "Folder $day/In side"), f("song.mp3", "audio/mpeg", "Album $day", true), f("cover.jpg", "image/jpeg", "Album $day", true),
        )
        fun send(all: List<OutFile>, what: String): app.filex.core.Progress {
            pc.progress = null
            pc.on { check(hub.ready.single().link.session!!.send(all)) }
            until(what) { pc.progress?.finished == true }
            val p = pc.progress!!
            assertEquals(what, Outcome.DONE to 0, p.outcome to p.failedFiles)
            until("$what, here") { s.progress?.finished == true && s.progress!!.already == p.already && s.progress!!.count == p.count }
            main { finish() }
            return p
        }
        assertEquals(6, send(files, "first").doneFiles)
        main { Kind.entries.forEach { setTwice(it, Twice.SKIP) } }
        Thread.sleep(500)
        try {
            assertEquals("by the date", 0 to 6, send(files, "again").let { it.count to it.already })
            pc.date = 1_600_000_500_000
            assertEquals("by what's inside", 0 to 6, send(files, "another date").let { it.count to it.already })
            pc.date = 1_600_000_900_000
            val new = files.mapIndexed { i, x -> if (i % 2 == 0) x else x.copy(ref = Random.nextBytes(40_000)) }
            assertEquals("changed inside", 3 to 3, send(new, "changed").let { it.count to it.already })
            assertEquals("found under its number", 0 to 6, send(new, "changed again").let { it.count to it.already })
        } finally {
            main { Kind.entries.forEach { setTwice(it, Twice.BOTH) } }
            for (r in s.recent.flatMap { it.files }) runCatching { app.contentResolver.delete(android.net.Uri.parse(r.ref), null, null) }
        }
    }

    @Test fun aNewVersionComesFromTheComputer() {
        pc.pace = 1_000_000
        val me = itself(app)
        val own = me.own()!!
        assertTrue("this phone can pass its own version on", own.length() > 1_000_000 && me.real(own, me.build))
        assertFalse(me.real(own, me.build + 1))
        // The same but damaged, and an app that isn't Filex.
        val broken = File(app.cacheDir, "broken.apk").apply { writeBytes(own.readBytes().also { it[it.size / 2]++; it[it.size / 3]++ }) }
        val other = File(app.packageManager.getApplicationInfo("com.android.settings", 0).sourceDir)
        assertFalse(me.real(other, app.packageManager.getPackageInfo("com.android.settings", 0).longVersionCode.toInt()))
        // One that says it's newer, but isn't what it says, never gets as far as Android's installer.
        val updates = File(app.filesDir, "updates")
        pc.on { offers(Itself("android", me.build + 5, { broken }, { _, _ -> true }, {})) }
        until("it's offered") { s.update?.build == me.build + 5 }
        main { update() }
        until("thrown away") { s.notice?.contains("damaged") == true }
        assertEquals(emptyList<String>(), updates.list()!!.toList())
        assertEquals(null, s.update)
        // A real one opens Android's own question.
        me.install(File(updates, "android-${me.build + 1}.apk").also { own.copyTo(it, overwrite = true) })
        until("Android asks") { "packageinstaller" in shell("dumpsys activity activities | grep -i resumedactivity").lowercase() }
        shell("input keyevent BACK")
        updates.listFiles()!!.forEach { it.delete() }
        show()
    }

    @Test fun filesAreGotBothWaysAndPutOnAPage() {
        val desk = s.computers.single().peer!!
        val plan = Random.nextBytes(3_000_000)
        val name = "plan ${System.nanoTime()}.pdf"
        pc.shares = mapOf(name to plan)
        pc.on { finder.tell() }
        until("offered") { s.gets.map { it.first } == listOf(desk) }
        main { get.open(desk) }
        until("open") { s.browse?.entries?.singleOrNull()?.name == name }
        main { get.pick(name); get.get() }
        until("here") { s.recent.firstOrNull()?.files?.singleOrNull()?.name == name && s.progress?.finished != false }
        val saved = android.net.Uri.parse(s.recent.first().files.single().ref)
        assertArrayEquals(plan, app.contentResolver.openInputStream(saved)!!.use { it.readBytes() })
        app.contentResolver.delete(saved, null, null)
        main { finish() }

        // The other way round, and nothing before the person here says so.
        val (photo, bytes) = file("photo.jpg", 700_000)
        val before = app.engine.shelves
        app.engine.shelves = object : Shelves {
            override fun shared(peer: String) = if (Prefs(app).mayGet(peer)) listOf(Shared("c", "Camera")) else emptyList()
            override fun list(id: String, path: List<String>) = listOf(Entry("photo.jpg", bytes.size.toLong()))
            override fun collect(id: String, path: List<String>, names: Set<String>) = listOf(OutFile(photo, "photo.jpg", "image/jpeg", bytes.size.toLong()))
        }
        try {
            Thread.sleep(500)
            assertTrue(pc.offered.isEmpty())
            main { get.setMayGet(desk, true) }
            until("offered there") { pc.offered.isNotEmpty() }
            // Also while Filex isn't on the screen.
            shell("input keyevent HOME")
            pc.on { finder.open(offered.keys.single()) }
            until("open there") { pc.browse?.entries?.size == 1 }
            pc.on { finder.pick("photo.jpg"); finder.get {} }
            until("there") { pc.saved["photo.jpg"]?.size == bytes.size }
            assertArrayEquals(bytes, pc.saved["photo.jpg"])
            assertEquals("no folder over there, whatever was picked before", "", pc.places["photo.jpg"])
            until("done") { s.progress?.finished != false && s.queue.isEmpty() }
        } finally {
            app.engine.shelves = before
        }
        show()
        until("on the screen") { s.allowed }
        main { finish(); add(listOf(photo)) }
        until("chosen") { s.files.size == 1 && !s.adding }
        main { disarm(); hand() }
        until("a page") { s.hand?.url != null }
        val url = java.net.URI(s.hand!!.url!!)
        fun get(path: String) = java.net.Socket(url.host, url.port).use { it.getOutputStream().write("GET $path HTTP/1.1\r\n\r\n".toByteArray()); it.getInputStream().readBytes() }
        val got = get(url.path + "/0")
        assertTrue(String(got, 0, 12) == "HTTP/1.1 200")
        assertArrayEquals(bytes, got.copyOfRange(got.size - bytes.size, got.size))
        assertTrue(String(get("/x/0")).startsWith("HTTP/1.1 404"))
        until("it says so") { s.hand?.taken?.files == 1 }
        main { unhand() }
        assertTrue("gone", runCatching { get(url.path) }.isFailure)
    }

    @Test fun aWatchedFolderSendsWhatsNew() {
        val desk = s.computers.single().peer!!
        val (old, _) = file("old.jpg", 1_000)
        val (photo, bytes) = file("new.jpg", 900_000)
        val there = java.util.concurrent.ConcurrentHashMap<String, Found>()
        fun found(uri: Any, name: String, size: Int) { there[name] = Found(OutFile(uri, name, "image/jpeg", size.toLong()), name, 1_000) }
        val before = app.engine.grounds
        app.engine.watchMs = 500
        app.engine.grounds = object : Grounds { override fun look(folder: String) = there.values.toList() }
        try {
            found(old, "old.jpg", 1_000)
            main { adopt(Watch("w", "Camera", "content://x/tree/y", desk)) }
            Thread.sleep(1_500)
            shell("input keyevent HOME")
            found(photo, "new.jpg", bytes.size)
            until("it got there by itself") { pc.saved["new.jpg"]?.size == bytes.size }
            assertArrayEquals(bytes, pc.saved["new.jpg"])
            assertFalse("what was there before stays", pc.saved.containsKey("old.jpg"))
            until("it says so") { s.watched["w"]?.sent == 1 && s.watched["w"]?.waiting == 0 }
        } finally {
            main { watch.stop("w") }
            app.engine.grounds = before
        }
        show()
        until("on the screen") { s.allowed }
    }
}

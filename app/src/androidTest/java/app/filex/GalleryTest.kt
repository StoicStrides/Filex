package app.filex

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Photos that other apps have made, picked in Filex, and what was copied in them. */
class GalleryTest {
    @get:Rule val allowed: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACCESS_MEDIA_LOCATION,
        Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
    )
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app = tools.targetContext.applicationContext as FilexApp
    private val s get() = app.engine.state.value
    private val mark = "g${System.nanoTime()}"
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(command)).bufferedReader().readText()
    private fun main(f: Engine.() -> Unit) = tools.runOnMainSync { app.engine.f() }
    private fun until(what: String, seconds: Int = 30, f: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!f()) if (System.nanoTime() > end) throw AssertionError("never happened: $what, with ${s.words()} ${s.files.map { it.name }} ${s.notice}") else Thread.sleep(50)
    }

    @After fun close() {
        main { closeGallery(); clearFiles() }
        for (d in listOf("DCIM/Camera", "Pictures/$mark")) shell("rm -r /sdcard/$d")
        shell("content call --uri content://media/ --method scan_volume --arg external_primary")
    }

    private fun photo(name: String, folder: String): ByteArray {
        val file = File(app.getExternalFilesDir(null)!!, name)
        val picture = android.graphics.Bitmap.createBitmap(1200, 900, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xff336699.toInt()) }
        file.outputStream().use { picture.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
        ExifInterface(file.path).run {
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "53/1,13/1,4812/100")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "0/1,32/1,2612/100")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "W")
            saveAttributes()
        }
        return other(name, folder, file.readBytes())
    }

    /** Now it belongs to somebody else, like what the camera took. */
    private fun other(name: String, folder: String, bytes: ByteArray): ByteArray {
        val file = File(app.getExternalFilesDir(null)!!, name).apply { writeBytes(bytes) }
        shell("mkdir -p /sdcard/$folder")
        shell("cp ${file.path.replace(Regex("^/storage/emulated/\\d+"), "/sdcard")} /sdcard/$folder/$name")
        file.delete()
        return bytes
    }

    @Test fun photosGoWholeWithTheirNames() {
        val made = mapOf("$mark-1.jpg" to photo("$mark-1.jpg", "DCIM/Camera"), "$mark-2.jpg" to photo("$mark-2.jpg", "Pictures/$mark"))
        other("$mark-3.mp4", "Pictures/$mark", ByteArray(50_000) { 7 })
        shell("content call --uri content://media/ --method scan_volume --arg external_primary")
        shell("am start -n ${app.packageName}/.MainActivity")
        until("the screen is there") { s.allowed }
        main { if (state.value.news.isNotEmpty()) readNews(); clearFiles() }
        assertEquals(Sees.ALL, app.sees())
        main { openGallery() }
        until("the photos") { s.gallery?.shots != null }
        val g = s.gallery!!
        assertEquals("Camera", g.albums.first().first)
        assertTrue(g.albums.any { it.first == mark })
        val mine = g.shots!!.filter { it.albumName == mark || it.albumName == "Camera" && app.engine.name(it.uri).startsWith(mark) }
        assertEquals(3, mine.size)
        assertEquals(1, mine.count { it.length != null })
        val photos = mine.filter { it.length == null }
        for (p in photos) {
            val small = runBlocking { app.engine.thumbs.get(p, 300) }
            assertNotNull("a small picture", small)
            assertTrue(small!!.width in 100..600)
            assertEquals(small, app.engine.thumbs.now(p))
        }
        main { addShots(photos.map { it.uri }) }
        until("chosen") { s.files.size == 2 && !s.adding }
        assertEquals(null, s.gallery)
        assertEquals(made.keys, s.files.map { it.name }.toSet())
        val storage = Storage(app, { null }) {}
        for (f in s.files) assertArrayEquals("every byte, with the place", made.getValue(f.name), storage.open(f.ref)!!.use { it.readBytes() })
        // They can wait for someone far away without a copy.
        val held = HeldUris(app.contentResolver, app::mayRead) { emptyList() }
        assertEquals(emptyList<Any>(), held.hold(s.files.map { it.ref }))
        assertEquals("not for anything else", 1, held.hold(listOf(Uri.parse("content://media/picker/0/com.android.providers.media.photopicker/media/1"))).size)
    }

    private fun Engine.name(uri: Uri) = app.contentResolver.query(uri, arrayOf("_display_name"), null, null, null)!!.use { it.moveToFirst(); it.getString(0) }

    @Test fun whatWasCopiedCanBePasted() {
        val board = app.getSystemService(ClipboardManager::class.java)
        shell("am start -n ${app.packageName}/.MainActivity")
        until("the screen is there") { s.allowed }
        main { if (state.value.news.isNotEmpty()) readNews(); clearFiles() }
        Thread.sleep(1_500)
        fun copy(clip: ClipData) { tools.runOnMainSync { board.setPrimaryClip(clip) }; main { onFocus() } }
        copy(ClipData.newPlainText("", "https://www.example.com/a?b=ü\nsecond line"))
        assertTrue(s.pastes)
        main { paste() }
        until("the text") { s.files.singleOrNull()?.name == "example.com a b=ü.txt" }
        val storage = Storage(app, { null }) {}
        assertEquals("https://www.example.com/a?b=ü\nsecond line", String(storage.open(s.files[0].ref)!!.use { it.readBytes() }))
        // Still there when something else is copied after it.
        val bytes = ByteArray(3_000_000) { (it * 31).toByte() }
        val f = File(app.cacheDir, "clip/song.flac").apply { parentFile!!.mkdirs(); writeBytes(bytes); setLastModified(1_600_000_000_000) }
        copy(ClipData.newUri(app.contentResolver, "", FileProvider.getUriForFile(app, "${app.packageName}.files", f)))
        main { paste() }
        until("the file") { s.files.size == 2 }
        val song = s.files.last()
        f.delete()
        copy(ClipData.newPlainText("", "   "))
        assertEquals("song.flac", song.name)
        storage.open(song.ref)!!.use { i -> assertEquals(1_600_000_000_000, storage.look(song.ref, i)!!.changed) }
        assertArrayEquals(bytes, storage.open(song.ref)!!.use { it.readBytes() })
        main { paste() }
        until("nothing to paste") { s.notice == "There's nothing to paste" }
        copy(ClipData.newPlainText("", "hunter2").apply { description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) } })
        assertTrue("not offered", !s.pastes)
        // Text that's shared goes the same way when there's no computer.
        if (!s.hasPc) {
            shell("am start -n ${app.packageName}/.MainActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT Tomorrow")
            until("shared text") { s.files.any { it.name == "Tomorrow.txt" } }
        }
        // And back onto the clipboard where it arrives.
        val note = File(app.cacheDir, "clip/note.txt").apply { writeText("Tomorrow at six") }
        val got = Received(FileProvider.getUriForFile(app, "${app.packageName}.files", note), "note.txt", "text/plain")
        tools.runOnMainSync { assertTrue(app.engine.copyText(got)); assertEquals("Tomorrow at six", board.primaryClip!!.getItemAt(0).text.toString()) }
        note.writeText("a".repeat(300_001))
        tools.runOnMainSync { assertTrue(!app.engine.copyText(got)) }
    }
}

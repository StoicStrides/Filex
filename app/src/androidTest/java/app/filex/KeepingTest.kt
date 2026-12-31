package app.filex

import android.Manifest
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import app.filex.core.Msg
import app.filex.core.Twice
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/** What Android could take away from a file on its way through Filex: its date, and where a photo was taken. */
class KeepingTest {
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app = tools.targetContext
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(command)).bufferedReader().readText()

    @Test fun filesKeepTheirDate() {
        val got = ArrayList<Received>()
        val storage = Storage(app, { null }) { got += it }
        storage.inbox.mkdirs()
        val then = 1_560_000_000_000
        for ((name, mime) in listOf("old.jpg" to "image/jpeg", "old.flac" to "audio/flac", "old.mp4" to "video/mp4", "old.txt" to "text/plain")) {
            val bytes = Random.nextBytes(5_000)
            got.clear()
            assertTrue(name, storage.save(File(storage.inbox, "1.part").apply { writeBytes(bytes) }, Msg.Meta(1, name, mime, 5_000, time = then)))
            val uri = got.single().uri
            try {
                assertArrayEquals(name, bytes, storage.open(uri)!!.use { it.readBytes() })
                assertEquals(name, then, storage.open(uri)!!.use { storage.look(uri, it) }!!.changed)
                val shown = app.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATE_MODIFIED), null, null, null)!!.use { it.moveToFirst(); it.getLong(0) }
                assertEquals("$name in the gallery", then / 1000, shown)
            } finally {
                app.contentResolver.delete(uri, null, null)
            }
        }
    }

    @Test fun aNewFileTakesThePlaceOfTheOldOne() {
        val prefs = Prefs(app)
        val before = Kind.entries.map(prefs::twice)
        fun every(twice: Twice) = Kind.entries.forEach { prefs.setTwice(it, twice) }
        val got = ArrayList<Received>()
        val storage = Storage(app, { null }) { got += it }
        storage.inbox.mkdirs()
        val mark = System.nanoTime()
        try {
            for ((end, mime) in listOf("jpg" to "image/jpeg", "flac" to "audio/flac", "mp4" to "video/mp4", "txt" to "text/plain")) {
                val name = "again$mark.$end"
                fun save(what: String): Received {
                    assertTrue("$name $what", storage.save(File(storage.inbox, "1.part").apply { writeText(what) }, Msg.Meta(1, name, mime, what.length.toLong(), time = 1_560_000_000_000)))
                    return got.last()
                }
                fun all() = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY).let { files ->
                    app.contentResolver.query(files, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATA), "_display_name LIKE 'again$mark%.$end'", null, null)!!
                        .use { c -> generateSequence { if (c.moveToNext()) c.getString(0) to File(c.getString(1)).readText() else null }.toMap() }
                }
                fun number(n: Int) = "again$mark ($n).$end"
                every(Twice.BOTH)
                storage.begins("")
                save("one"); save("two")
                assertEquals(mapOf(name to "one", number(1) to "two"), all())
                every(Twice.REPLACE)
                storage.begins("")
                val new = save("three")
                assertEquals("replaced", mapOf(name to "three", number(1) to "two"), all())
                assertEquals("three", storage.open(new.uri)!!.reader().use { it.readText() })
                save("four")
                assertEquals("came along with it", mapOf(name to "three", number(1) to "two", number(2) to "four"), all())
                storage.begins("")
                save("five")
                assertEquals(mapOf(name to "five", number(1) to "two", number(2) to "four"), all())
            }
        } finally {
            Kind.entries.forEachIndexed { n, kind -> prefs.setTwice(kind, before[n]) }
            got.forEach { runCatching { app.contentResolver.delete(it.uri, null, null) } }
        }
    }

    @Test fun photosKeepTheirPlace() {
        val name = "place${System.nanoTime()}.jpg"
        val file = File(app.getExternalFilesDir(null)!!, name)
        val picture = android.graphics.Bitmap.createBitmap(400, 300, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xff336699.toInt()) }
        file.outputStream().use { picture.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
        ExifInterface(file.path).run {
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "53/1,13/1,4812/100")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "0/1,32/1,2612/100")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "W")
            saveAttributes()
        }
        val original = file.readBytes()
        // Now it belongs to somebody else, like what the camera took.
        shell("mkdir -p /sdcard/DCIM/Camera")
        shell("cp /sdcard/Android/data/${app.packageName}/files/$name /sdcard/DCIM/Camera/$name")
        shell("content call --uri content://media/ --method scan_volume --arg external_primary")
        val list = shell("content query --uri content://media/external/images/media --projection _id:_display_name")
        val uri = "content://media/external/images/media/" + Regex("_id=(\\d+), _display_name=$name").find(list)!!.groupValues[1]
        tools.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.ACCESS_MEDIA_LOCATION)
        shell("am start -n ${app.packageName}/.MainActivity -a android.intent.action.SEND -t image/jpeg -d $uri --eu android.intent.extra.STREAM $uri --grant-read-uri-permission")
        val engine = (app.applicationContext as FilexApp).engine
        val end = System.currentTimeMillis() + 20_000
        while (engine.state.value.files.none { it.name == name } && System.currentTimeMillis() < end) Thread.sleep(100)
        val chosen = engine.state.value.files.single { it.name == name }
        val sent = Storage(app, { null }) {}.open(chosen.ref as Uri)!!.use { it.readBytes() }
        assertArrayEquals("every byte, with the place", original, sent)
        shell("rm /sdcard/DCIM/Camera/$name")
    }
}

package app.filex

import android.app.job.JobScheduler
import android.content.ContentValues
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import app.filex.core.OutFile
import app.filex.core.Stage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/** Files that wait, on a real Android, with its own rules about who may open what for how long. */
class WaitingTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun somethingSharedWaitsThroughARestart() {
        val resolver = app.contentResolver
        val bytes = Random.nextBytes(2_000_000)
        val uri = resolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, "waiting.jpg"); put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg") },
        )!!
        val dir = File(app.cacheDir, "shelf-test").apply { deleteRecursively() }
        try {
            resolver.openOutputStream(uri)!!.use { it.write(bytes) }
            val peer = "0123456789abcdef"
            val parcel = Parcel(listOf(OutFile(uri, "waiting.jpg", "image/jpeg", bytes.size.toLong())), Stage(1, bytes.size.toLong(), listOf(Stage.Item("waiting.jpg", "image/jpeg"))), mapOf(0 to byteArrayOf(1, 2, 3)))
            val refs = HeldUris(resolver) { emptyList() }
            Shelf(dir, refs).run {
                // Nobody picked this one, so Android gives no lasting access to it.
                val kept = keep(parcel.id, parcel.files, parcel.previews)!!
                assertTrue(kept.single().ref is File)
                save(peer, listOf(Parcel(kept, parcel.stage, parcel.previews, parcel.id)))
            }
            resolver.delete(uri, null, null)
            val after = Shelf(dir, refs)
            assertTrue(after.has(peer))
            val back = after.load(peer).single()
            after.tidy(listOf(peer))
            assertEquals(parcel.id to parcel.stage, back.id to back.stage)
            assertEquals(parcel.files.single().tag, back.files.single().tag)
            assertArrayEquals(bytes, refs.open(back.files.single().ref)!!.readBytes())
            assertArrayEquals(byteArrayOf(1, 2, 3), back.previews[0])
            after.drop(back.id)
            after.save(peer, emptyList())
            assertTrue(dir.listFiles()!!.isEmpty())
        } finally {
            runCatching { resolver.delete(uri, null, null) }
            dir.deleteRecursively()
        }
    }

    @Test fun androidTakesTheSafetyNet() {
        val jobs = app.getSystemService(JobScheduler::class.java)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            WaitingJob.set(app, true)
            assertTrue(jobs.allPendingJobs.single().isPersisted)
            WaitingJob.set(app, false)
            assertTrue(jobs.allPendingJobs.isEmpty())
        }
    }
}

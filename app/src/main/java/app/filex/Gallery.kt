package app.filex

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.util.LruCache
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** A photo or a video on this phone. */
class Shot(
    val id: Long, val uri: Uri,
    /** The folder that it's in, and what that's called. */
    val album: String, val albumName: String,
    /** When it was taken, in milliseconds since 1970. */
    val time: Long,
    /** How long a video is, in milliseconds, and null for a photo. */
    val length: Long? = null,
)

/** The photos and videos here, with the latest first. There are none yet while they're being looked up. */
class Gallery(
    val shots: List<Shot>?,
    /** Whether the person only lets Filex see some of them. */
    val some: Boolean = false,
) {
    /** The camera's album goes first, and then the one with the latest photo. */
    val albums = shots.orEmpty().filter { it.albumName.isNotEmpty() }.distinctBy(Shot::album).map { it.albumName to it.album }.sortedBy { it.first != "Camera" }
}

enum class Sees { NOTHING, SOME, ALL }

private fun Context.may(what: String) = checkSelfPermission(what) == PackageManager.PERMISSION_GRANTED

/** What Android lets Filex see of the photos here. */
fun Context.sees() = when {
    may(Manifest.permission.READ_MEDIA_IMAGES) && may(Manifest.permission.READ_MEDIA_VIDEO) -> Sees.ALL
    Build.VERSION.SDK_INT >= 34 && may(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> Sees.SOME
    else -> Sees.NOTHING
}

/** Whether Filex may read this photo by itself, so nobody has to lend it the permission. */
fun Context.mayRead(uri: Uri) = uri.authority == MediaStore.AUTHORITY && when (uri.pathSegments.getOrNull(1)) {
    "images" -> may(Manifest.permission.READ_MEDIA_IMAGES)
    "video" -> may(Manifest.permission.READ_MEDIA_VIDEO)
    else -> false
}

/** Every photo and video that Filex may see. Call this off the main thread. */
fun ContentResolver.shots(): List<Shot> {
    val columns = arrayOf(
        FileColumns._ID, FileColumns.MEDIA_TYPE, FileColumns.VOLUME_NAME, FileColumns.BUCKET_ID, FileColumns.BUCKET_DISPLAY_NAME,
        FileColumns.DATE_TAKEN, FileColumns.DATE_MODIFIED, FileColumns.DURATION,
    )
    val kinds = "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})"
    return query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), columns, kinds, null, null)?.use { c ->
        val all = ArrayList<Shot>(c.count)
        while (c.moveToNext()) {
            val video = c.getInt(1) == FileColumns.MEDIA_TYPE_VIDEO
            val disk = c.getString(2)
            val root = if (video) MediaStore.Video.Media.getContentUri(disk) else MediaStore.Images.Media.getContentUri(disk)
            all += Shot(
                c.getLong(0), ContentUris.withAppendedId(root, c.getLong(0)), c.getString(3).orEmpty(), c.getString(4).orEmpty(),
                // Not every app says when something was taken.
                c.getLong(5).takeIf { it > 0 } ?: (c.getLong(6) * 1000), if (video) c.getLong(7) else null,
            )
        }
        all.sortedWith(compareByDescending(Shot::time).thenByDescending(Shot::id))
    }.orEmpty()
}

/** Small pictures of the photos. */
interface Thumbs {
    /** Only if it's ready. */
    fun now(shot: Shot): ImageBitmap? = null
    suspend fun get(shot: Shot, side: Int): ImageBitmap? = null
}

class PhoneThumbs(private val resolver: ContentResolver) : Thumbs {
    private val ready = LruCache<Long, ImageBitmap>(240)
    // More of them at once would only get in each other's way.
    private val lane = Dispatchers.IO.limitedParallelism(4)

    override fun now(shot: Shot): ImageBitmap? = ready[shot.id]

    override suspend fun get(shot: Shot, side: Int) = now(shot) ?: withContext(lane) {
        suspendCancellableCoroutine { wait ->
            // It has been scrolled away again.
            val stop = CancellationSignal()
            wait.invokeOnCancellation { stop.cancel() }
            wait.resume(
                runCatching {
                    val picture = resolver.loadThumbnail(shot.uri, Size(side, side), stop)
                    // Straight to where the screen gets it from, so that drawing it for the first time doesn't take a moment.
                    (picture.copy(Bitmap.Config.HARDWARE, false) ?: picture).asImageBitmap()
                }.getOrNull(),
            )
        }?.also { ready.put(shot.id, it) }
    }
}

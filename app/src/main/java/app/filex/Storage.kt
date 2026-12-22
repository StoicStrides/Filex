package app.filex

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Size
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import app.filex.core.Disk
import app.filex.core.Msg
import app.filex.core.OutFile
import app.filex.core.Protocol
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Reads the files being sent and stores the ones that arrive. Call these off the main thread. */
class Storage(private val context: Context, private val onReceived: (Received) -> Unit) : Disk {
    private val resolver get() = context.contentResolver
    private val outbox get() = File(context.cacheDir, "outbox")
    override val room get() = context.cacheDir.usableSpace
    override val inbox get() = File(context.cacheDir, "inbox")

    /** Removes what an earlier run left half finished. */
    fun clearInboxes() {
        context.cacheDir.listFiles { f -> f.name.startsWith("inbox") }?.forEach { it.deleteRecursively() }
    }

    /** The same storage with a room of its own for arriving files, for a second connection. */
    fun inboxFor(name: String): Disk = object : Disk by this {
        override val inbox get() = File(context.cacheDir, "inbox-$name")
    }

    override fun open(ref: Any): InputStream? = when (ref) {
        is Uri -> resolver.openInputStream(ref)
        is File -> ref.inputStream()
        else -> null
    }

    fun describe(uri: Uri): OutFile? = runCatching {
        // Sharing apps can hand over file:// links to anything; only accept proper shared content.
        if (uri.scheme != "content") return null
        var name = "file"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) name = c.getString(0)
        }
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val size = resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: return null
        if (size >= 0) return OutFile(uri, name, mime, size)
        // Some apps stream a document rather than giving a real file, so make one.
        outbox.mkdirs()
        val copy = File.createTempFile("out", null, outbox)
        resolver.openInputStream(uri)!!.use { i -> copy.outputStream().use { i.copyTo(it) } }
        OutFile(copy, name, mime, copy.length())
    }.getOrNull()

    /** A picture of the file for its card, or null. The file itself is only read. */
    fun picture(f: OutFile): Bitmap? {
        val uri = f.ref as? Uri ?: Uri.fromFile(f.ref as File)
        val picture = runCatching { resolver.loadThumbnail(uri, Size(SIDE, SIDE), null) }.getOrNull() ?: runCatching {
            when {
                f.mime.startsWith("audio/") -> MediaMetadataRetriever().use { r ->
                    r.setDataSource(context, uri)
                    r.embeddedPicture?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                }
                f.mime == "application/pdf" -> resolver.openFileDescriptor(uri, "r")?.let(::PdfRenderer)?.use { pdf ->
                    pdf.openPage(0).use { page ->
                        createBitmap(SIDE, SIDE * page.height / page.width.coerceAtLeast(1)).also {
                            it.eraseColor(Color.WHITE)
                            page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                }
                f.mime.startsWith("image/") -> ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { d, info, _ ->
                    val s = SIDE.toFloat() / maxOf(info.size.width, info.size.height)
                    if (s < 1) d.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
                }
                else -> null
            }
        }.getOrNull() ?: return null
        val s = SIDE.toFloat() / maxOf(picture.width, picture.height)
        return if (s >= 1) picture else picture.scale((picture.width * s).toInt().coerceAtLeast(1), (picture.height * s).toInt().coerceAtLeast(1))
    }

    /** A preview for the other phone's screen, about 20 KB. */
    fun small(picture: Bitmap): ByteArray {
        val s = (320f / maxOf(picture.width, picture.height)).coerceAtMost(1f)
        val soft = picture.copy(Bitmap.Config.ARGB_8888, false)
            .scale((picture.width * s).toInt().coerceAtLeast(1), (picture.height * s).toInt().coerceAtLeast(1))
        return ByteArrayOutputStream().also { soft.compress(Bitmap.CompressFormat.JPEG, 72, it) }.toByteArray()
    }

    fun clearOutbox() {
        outbox.deleteRecursively()
    }

    /** Copies an arrived file to the gallery or Downloads. */
    override fun save(file: File, meta: Msg.Meta): Boolean {
        val top = meta.mime.substringBefore('/')
        val result = when (top) {
            "image" -> store(file, meta, MediaStore.Images.Media.getContentUri(VOLUME), Environment.DIRECTORY_PICTURES)
            "video" -> store(file, meta, MediaStore.Video.Media.getContentUri(VOLUME), Environment.DIRECTORY_MOVIES)
            "audio" -> store(file, meta, MediaStore.Audio.Media.getContentUri(VOLUME), Environment.DIRECTORY_MUSIC)
            else -> null
        } ?: store(file, meta, MediaStore.Downloads.getContentUri(VOLUME), Environment.DIRECTORY_DOWNLOADS)
        result?.let(onReceived)
        return result != null
    }

    private fun store(source: File, meta: Msg.Meta, collection: Uri, folder: String): Received? {
        var target: Uri? = null
        return try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, Protocol.safeName(meta.name))
                put(MediaStore.MediaColumns.MIME_TYPE, meta.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Filex")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: throw IOException("no entry")
            target = uri
            val copied = source.inputStream().use { i ->
                (resolver.openOutputStream(uri) ?: throw IOException("no target")).use { i.copyTo(it, 1 shl 18) }
            }
            if (meta.size >= 0 && copied != meta.size) throw IOException("size differs")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            Received(uri, meta.name, meta.mime)
        } catch (e: Exception) {
            target?.let { runCatching { resolver.delete(it, null, null) } }
            null
        }
    }

    private companion object {
        const val SIDE = 640
        const val VOLUME = MediaStore.VOLUME_EXTERNAL_PRIMARY
    }
}

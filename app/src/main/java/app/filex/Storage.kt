package app.filex

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import app.filex.core.Disk
import app.filex.core.Msg
import app.filex.core.OutFile
import app.filex.core.Protocol
import java.io.File
import java.io.IOException
import java.io.InputStream

data class Received(val uri: Uri, val name: String, val mime: String)

/** Reads the files being sent and stores the ones that arrive. Call these off the main thread. */
class Storage(private val context: Context, private val onReceived: (Received) -> Unit) : Disk {
    private val resolver get() = context.contentResolver
    private val outbox get() = File(context.cacheDir, "outbox")
    override val inbox get() = File(context.cacheDir, "inbox")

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

    fun clearOutbox() {
        outbox.deleteRecursively()
    }

    /** Copies an arrived file to the gallery or Downloads. */
    override fun save(file: File, meta: Msg.Meta): Boolean {
        val top = meta.mime.substringBefore('/')
        val result = when (top) {
            "image" -> store(file, meta, MediaStore.Images.Media.getContentUri(VOLUME), Environment.DIRECTORY_PICTURES)
            "video" -> store(file, meta, MediaStore.Video.Media.getContentUri(VOLUME), Environment.DIRECTORY_MOVIES)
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
        const val VOLUME = MediaStore.VOLUME_EXTERNAL_PRIMARY
    }
}

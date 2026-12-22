package app.filex.desktop

import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import java.io.DataInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/** Pictures for the cards. Files are only read, never changed. */
object Pictures {
    private const val SIDE = 640
    private const val BIGGEST = 80_000_000L

    private val MIMES = mapOf(
        "flac" to "audio/flac", "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "ogg" to "audio/ogg", "opus" to "audio/ogg", "wav" to "audio/x-wav",
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp", "gif" to "image/gif", "heic" to "image/heic",
        "heif" to "image/heif", "avif" to "image/avif", "dng" to "image/x-adobe-dng", "bmp" to "image/bmp",
        "mp4" to "video/mp4", "mov" to "video/quicktime", "mkv" to "video/x-matroska", "webm" to "video/webm", "avi" to "video/x-msvideo",
        "pdf" to "application/pdf", "txt" to "text/plain", "zip" to "application/zip", "apk" to "application/vnd.android.package-archive",
    )

    /** The phone picks the folder by this: pictures, music and so on. */
    fun mime(f: File) = MIMES[f.extension.lowercase()]
        ?: runCatching { Files.probeContentType(Path.of(f.name)) }.getOrNull() ?: "application/octet-stream"

    fun of(f: File): Image? = runCatching {
        val bytes = when {
            f.length() > BIGGEST && f.extension.lowercase() != "flac" -> null
            f.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp") -> f.readBytes()
            f.extension.lowercase() == "flac" -> flacCover(f)
            else -> null
        } ?: return null
        Image.makeFromEncoded(bytes).use { fit(it, SIDE) }
    }.getOrNull()

    /** A preview for the phone's screen, about 20 KB. */
    fun small(image: Image): ByteArray? = runCatching {
        fit(image, 320).use { it.encodeToData(EncodedImageFormat.JPEG, 72)?.bytes }
    }.getOrNull()

    private fun fit(image: Image, side: Int): Image {
        val s = (side.toFloat() / maxOf(image.width, image.height)).coerceAtMost(1f)
        val w = (image.width * s).toInt().coerceAtLeast(1)
        val h = (image.height * s).toInt().coerceAtLeast(1)
        return Surface.makeRasterN32Premul(w, h).use { surface ->
            surface.canvas.drawImageRect(
                image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), Rect.makeWH(w.toFloat(), h.toFloat()),
                SamplingMode.MITCHELL, Paint(), true,
            )
            surface.makeImageSnapshot()
        }
    }

    /** The album cover inside a FLAC file. It's in one of the blocks before the music starts. */
    fun flacCover(f: File): ByteArray? = DataInputStream(f.inputStream().buffered()).use { d ->
        if (d.readInt() != 0x664C6143) return null // "fLaC"
        while (true) {
            val head = d.readInt()
            val size = head and 0xFFFFFF
            if (head ushr 24 and 0x7F == 6) {
                d.readInt()
                repeat(2) { d.skipNBytes(d.readInt().toLong()) } // What kind of picture it is, and a description.
                d.skipNBytes(16)
                val length = d.readInt()
                return if (length in 1..size) d.readNBytes(length) else null
            }
            if (head < 0) return null // That was the last block.
            d.skipNBytes(size.toLong())
        }
        @Suppress("UNREACHABLE_CODE") null
    }
}

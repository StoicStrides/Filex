package app.filex.core

import java.io.File
import java.security.MessageDigest

/** A name for text that was pasted, made of how it starts. */
fun noteName(text: String): String {
    val start = text.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty).orEmpty()
        .removePrefix("https://").removePrefix("http://").removePrefix("www.")
        .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}\\p{Cf}]+"), " ").replace(Regex("\\s+"), " ").trim(' ', '.')
    var cut = minOf(start.length, 40)
    // Not in the middle of an emoji.
    if (cut < start.length && start[cut - 1].isHighSurrogate()) cut--
    return start.take(cut).trim(' ', '.').ifEmpty { "Text" } + ".txt"
}

/** Makes a file of what was pasted. The same thing always ends up in the same place, so pasting it twice doesn't send it twice. */
fun pastedFile(folder: File, name: String, bytes: ByteArray): File {
    val mark = MessageDigest.getInstance("SHA-256").digest(bytes).take(12).joinToString("") { "%02x".format(it) }
    return File(folder, "$mark/$name").apply { parentFile!!.mkdirs(); writeBytes(bytes) }
}

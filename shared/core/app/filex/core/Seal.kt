package app.filex.core

import java.io.File
import java.io.RandomAccessFile
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Proof that a version of Filex is a real one: what it's for, its number and its checksum, signed with the key that
 * only the build has. A Windows installer has it at the very end, which Windows doesn't mind. See .github/Seal.java.
 */
data class Seal(val kind: String, val build: Int, val size: Long, val sum: String) {
    /** Whether [file] is exactly what this is for. */
    fun fits(file: File) = file.length() >= size && sum(file, size) == sum

    companion object {
        /** How long one is, in bytes. */
        const val LENGTH = 4096
        private const val MARK = "FILEX SEAL 1"

        /** Reads one, and gives nothing at all unless it was signed with [key]. */
        fun read(bytes: ByteArray, key: PublicKey = FILEX): Seal? = runCatching {
            val lines = String(bytes, 0, minOf(bytes.size, LENGTH), Charsets.US_ASCII).trimEnd('\u0000').split('\n')
            check(lines.size == 6 && lines[0] == MARK)
            val signed = Signature.getInstance("SHA256withRSA").apply {
                initVerify(key)
                update(lines.take(5).joinToString("\n").toByteArray(Charsets.US_ASCII))
            }.verify(Base64.getDecoder().decode(lines[5]))
            Seal(lines[1], lines[2].toInt(), lines[3].toLong(), lines[4]).takeIf { signed && it.size > 0 && it.build > 0 }
        }.getOrNull()

        /** The one at the end of a Windows installer, if it's real and nothing in there was changed. */
        fun of(file: File, key: PublicKey = FILEX): Seal? = runCatching {
            val end = ByteArray(LENGTH)
            RandomAccessFile(file, "r").use {
                it.seek(it.length() - LENGTH)
                it.readFully(end)
            }
            read(end, key)?.takeIf { it.size + LENGTH == file.length() && it.fits(file) }
        }.getOrNull()

        private fun sum(file: File, size: Long): String {
            val sum = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { from ->
                val buffer = ByteArray(1 shl 18)
                var left = size
                while (left > 0) {
                    val n = from.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                    if (n <= 0) return ""
                    sum.update(buffer, 0, n)
                    left -= n
                }
            }
            return Protocol.hex(sum.digest())
        }

        /** The public half of the key that every version of Filex is signed with. It can only check, not sign. */
        val FILEX: PublicKey by lazy {
            KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(
                "MIICIjANBgkqhkiG9w0BAQEFAAOCAg8AMIICCgKCAgEAkQPcgdpzecz3vgvZKZHYmh37i5yjsxUgxNk4dbxhYtGPeR1Zo5tDZVgCCl9OdFBzAD" +
                "8OoQSLzfSjrV8kvxdoFa3edSB0fIBmq4z8uQn6fUbTl++VKmQINChtrpsnFfuAYAgKxSD0qmUaxZbxR7bX37gh4zkAIX/KVIML3wRJc+utoLsB" +
                "Plh2Fe/ua1O8zvCo7RtzJ5jBPOTbRikGeCznKiyy/iKVXRkBrlPwZThRspMo6gNyiNR0TURD7S0mymSlI3eDrP/IlxQxOWUYzsHj2LUfW0LjAE" +
                "oGZZnyxKuM+7NL2snGzdIWyOKo2fsxTnO+dsa4yFSqpaX1ucRfD84o1RS0dJNZje2LXGtMST8+w5UEXrkiLDFLhCDhAij/fv9O4+lI1dA/X9Tj" +
                "yjuGmGsNPpD8aKJxDN12MN3D6kRyfoTf3DPxxNrLYTNwWPmzNd/BZEYjslpq2fq4kA/vb3lfXjK7o/JPY+kiLnIr9tPnO3trNbE53q2BhSbp6m" +
                "aom4Xf/IfEBgAUbY304Db21AJWUrDJMrlTO5zakt8lzdO9VD75KlhvTZoSp+MXGiJwm/Geh/JFKb6dgYLZJ8A85RTJnaBtDKaxlnas6TZtDGl6" +
                "GSmS+yBXvjOdwpfcDXdgC702cbTl7GWHK+wpe1hsMRYKtRY83PfetHVvzIkHK/oyJJsCAwEAAQ=="
            )))
        }
    }
}

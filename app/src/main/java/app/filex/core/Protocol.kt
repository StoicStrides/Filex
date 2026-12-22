package app.filex.core

import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The small control messages that travel beside the files. */
sealed interface Msg {
    /** First message. [mac] proves that the sender holds the secret made when the phones were paired. */
    data class Hello(val mac: String?) : Msg
    data class Pair(val nonce: String) : Msg
    data class Ping(val sentAt: Long) : Msg
    data class Pong(val sentAt: Long, val at: Long) : Msg
    data class Bump(val at: Long) : Msg
    data class Offer(val count: Int, val bytes: Long) : Msg
    data class Meta(val id: Long, val name: String, val mime: String, val size: Long) : Msg
    data class Saved(val id: Long, val ok: Boolean) : Msg
}

object Protocol {
    fun encode(msg: Msg): ByteArray {
        val j = JSONObject()
        when (msg) {
            is Msg.Hello -> j.put("t", "hello").apply { msg.mac?.let { put("mac", it) } }
            is Msg.Pair -> j.put("t", "pair").put("n", msg.nonce)
            is Msg.Ping -> j.put("t", "ping").put("s", msg.sentAt)
            is Msg.Pong -> j.put("t", "pong").put("s", msg.sentAt).put("a", msg.at)
            is Msg.Bump -> j.put("t", "bump").put("a", msg.at)
            is Msg.Offer -> j.put("t", "offer").put("c", msg.count).put("b", msg.bytes)
            is Msg.Meta -> j.put("t", "meta").put("id", msg.id).put("n", msg.name)
                .put("m", msg.mime).put("z", msg.size)
            is Msg.Saved -> j.put("t", "saved").put("id", msg.id).put("ok", msg.ok)
        }
        return j.toString().toByteArray()
    }

    /** Null for anything malformed or from a newer version. */
    fun decode(bytes: ByteArray): Msg? = runCatching {
        val j = JSONObject(String(bytes))
        when (j.getString("t")) {
            "hello" -> Msg.Hello(if (j.has("mac")) j.getString("mac") else null)
            "pair" -> Msg.Pair(j.getString("n"))
            "ping" -> Msg.Ping(j.getLong("s"))
            "pong" -> Msg.Pong(j.getLong("s"), j.getLong("a"))
            "bump" -> Msg.Bump(j.getLong("a"))
            "offer" -> Msg.Offer(j.getInt("c"), j.getLong("b"))
            "meta" -> Msg.Meta(j.getLong("id"), j.getString("n"), j.getString("m"), j.getLong("z"))
            "saved" -> Msg.Saved(j.getLong("id"), j.getBoolean("ok"))
            else -> null
        }
    }.getOrNull()

    /**
     * Tied to [token], which is unique to one encrypted connection, so a captured proof can't be
     * replayed and a phone sitting in the middle can't pass one along.
     */
    fun mac(secret: ByteArray, from: String, to: String, token: ByteArray): String =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(secret, "HmacSHA256"))
            update("filex1|$from|$to|".toByteArray())
            hex(doFinal(token))
        }

    fun secret(nonceA: String, nonceB: String, token: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").run {
            listOf(nonceA, nonceB).sorted().forEach { update(it.toByteArray()) }
            digest(token)
        }

    fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** A name from the other phone must never be able to point at another folder. */
    fun safeName(raw: String): String {
        val name = raw.map { if (it in "/\\:*?\"<>|" || it.isISOControl()) '_' else it }
            .joinToString("").trim().trimStart('.')
        if (name.isBlank()) return "file"
        if (name.length <= 120) return name
        val ext = name.substringAfterLast('.', "").take(10)
        return name.take(105) + if (ext.isEmpty()) "" else ".$ext"
    }
}

package app.filex.core

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The small control messages that travel beside the files. */
sealed interface Msg {
    /** First message. [mac] proves that the sender holds the secret made when the phones were paired. */
    data class Hello(val mac: String?, val version: Int = Protocol.VERSION) : Msg
    data class Pair(val nonce: String) : Msg
    data class Ping(val sentAt: Long) : Msg
    data class Pong(val sentAt: Long, val at: Long) : Msg
    data class Bump(val at: Long) : Msg
    /**
     * Asks to send files numbered from [first]. [largest] is the size of the biggest one. [parcel] marks files from far
     * away, which the person is asked about first. [parts] is how much goes where. Older versions leave that out, and ignore it.
     * [already] is how many more there are that the other device turned out to have, and [count] can be 0 then.
     */
    data class Offer(val first: Long, val count: Int, val bytes: Long, val largest: Long, val parcel: String = "", val parts: List<Part> = emptyList(), val already: Int = 0) : Msg
    data class Accept(val first: Long) : Msg
    /** There isn't enough room. [needed] is how much space would be. */
    data class Refuse(val first: Long, val needed: Long) : Msg
    data class Cancel(val first: Long, val bySender: Boolean) : Msg
    data class Meta(
        val id: Long, val name: String, val mime: String, val size: Long,
        /** The folder that it belongs in, and whether that's music. Older versions leave these out, and ignore them. */
        val dir: String = "", val album: Boolean = false,
        /** When it was last changed, in milliseconds since 1970, and what marks this one sending of it. The same goes for these. */
        val time: Long = 0, val tag: Long = 0,
        /** The [Spot] that the sender picked for it, if any. */
        val place: String = "",
    ) : Msg
    data class Saved(val id: Long, val ok: Boolean) : Msg
}

object Protocol {
    /** Phones need the same version to understand each other. */
    const val VERSION = 2

    fun encode(msg: Msg): ByteArray {
        val j = JSONObject()
        when (msg) {
            is Msg.Hello -> j.put("t", "hello").put("v", msg.version).apply { msg.mac?.let { put("mac", it) } }
            is Msg.Pair -> j.put("t", "pair").put("n", msg.nonce)
            is Msg.Ping -> j.put("t", "ping").put("s", msg.sentAt)
            is Msg.Pong -> j.put("t", "pong").put("s", msg.sentAt).put("a", msg.at)
            is Msg.Bump -> j.put("t", "bump").put("a", msg.at)
            is Msg.Offer -> j.put("t", "offer").put("f", msg.first).put("c", msg.count).put("b", msg.bytes)
                .put("l", msg.largest).apply { if (msg.parcel.isNotEmpty()) put("p", msg.parcel); if (msg.already > 0) put("h", msg.already) }
                .put("w", JSONArray(msg.parts.take(MOST_PARTS).map { JSONArray(listOf(it.place, it.kind, it.files, it.bytes)) }))
            is Msg.Accept -> j.put("t", "accept").put("f", msg.first)
            is Msg.Refuse -> j.put("t", "refuse").put("f", msg.first).put("n", msg.needed)
            is Msg.Cancel -> j.put("t", "cancel").put("f", msg.first).put("s", msg.bySender)
            is Msg.Meta -> j.put("t", "meta").put("id", msg.id).put("n", msg.name)
                .put("m", msg.mime).put("z", msg.size).apply {
                    if (msg.dir.isNotEmpty()) put("d", msg.dir).put("al", msg.album)
                    if (msg.time > 0) put("mt", msg.time)
                    if (msg.tag != 0L) put("tg", msg.tag)
                    if (msg.place.isNotEmpty()) put("pl", msg.place)
                }
            is Msg.Saved -> j.put("t", "saved").put("id", msg.id).put("ok", msg.ok)
        }
        return j.toString().toByteArray()
    }

    /** Null for anything malformed or from a newer version. */
    fun decode(bytes: ByteArray): Msg? = runCatching {
        val j = JSONObject(String(bytes))
        when (j.getString("t")) {
            "hello" -> Msg.Hello(if (j.has("mac")) j.getString("mac") else null, j.optInt("v", 1))
            "pair" -> Msg.Pair(j.getString("n"))
            "ping" -> Msg.Ping(j.getLong("s"))
            "pong" -> Msg.Pong(j.getLong("s"), j.getLong("a"))
            "bump" -> Msg.Bump(j.getLong("a"))
            "offer" -> Msg.Offer(j.getLong("f"), j.getInt("c"), j.getLong("b"), j.getLong("l"), j.optString("p").take(40), parts(j.optJSONArray("w")), j.optInt("h").coerceIn(0, 100_000))
            "accept" -> Msg.Accept(j.getLong("f"))
            "refuse" -> Msg.Refuse(j.getLong("f"), j.getLong("n"))
            "cancel" -> Msg.Cancel(j.getLong("f"), j.getBoolean("s"))
            "meta" -> Msg.Meta(j.getLong("id"), j.getString("n"), j.getString("m"), j.getLong("z"), j.optString("d"), j.optBoolean("al"), j.optLong("mt"), j.optLong("tg"), j.optString("pl"))
            "saved" -> Msg.Saved(j.getLong("id"), j.getBoolean("ok"))
            else -> null
        }
    }.getOrNull()

    private fun parts(a: JSONArray?) = a?.let { all ->
        List(all.length().coerceAtMost(MOST_PARTS)) { all.getJSONArray(it) }.map {
            Part(it.getString(0).take(20), it.getString(1).take(20), it.getInt(2).coerceAtLeast(0), it.getLong(3).coerceAtLeast(0))
        }
    }.orEmpty()

    private const val MOST_PARTS = 200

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

    /** The same for a folder: every step of the path has to be a plain name, so none can lead out of it. */
    fun safePath(raw: String): String =
        raw.split('/').filter { it.isNotBlank() && it != "." }.take(60).joinToString("/", transform = ::safeName)

    /** A name from the other phone must never be able to point at another folder. */
    fun safeName(raw: String): String {
        val name = raw.map { if (it in "/\\:*?\"<>|" || it.isISOControl()) '_' else it }
            .joinToString("").trim().trimStart('.')
        if (name.isBlank()) return "file"
        if (name.length <= 120) return name
        val ext = name.substringAfterLast('.', "").cut(10)
        return name.cut(105) + if (ext.isEmpty()) "" else ".$ext"
    }

    /** Never through the middle of an emoji, which would leave something that can't be a name. */
    private fun String.cut(n: Int) = take(n).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
}

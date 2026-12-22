package app.filex

import android.content.Context
import android.provider.Settings
import androidx.core.content.edit
import app.filex.core.BumpDetector
import app.filex.core.Protocol
import java.security.SecureRandom

/** This phone's identity, the phones it is paired with, and settings. */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("filex", Context.MODE_PRIVATE)

    val myId: String = p.getString("id", null)
        ?: Protocol.hex(ByteArray(8).also { SecureRandom().nextBytes(it) }).also { id -> p.edit { putString("id", id) } }

    val myName: String =
        (Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) ?: android.os.Build.MODEL)
            .take(40)

    var threshold: Float
        get() = p.getFloat("threshold", BumpDetector.NORMAL)
        set(v) = p.edit { putFloat("threshold", v) }

    val hasPeers get() = p.all.keys.any { it.startsWith(PEER) }

    fun secret(peerId: String): ByteArray? = p.getString(PEER + peerId, null)?.let(Protocol::unhex)

    fun remember(peerId: String, secret: ByteArray) = p.edit { putString(PEER + peerId, Protocol.hex(secret)) }

    fun forgetAll() = p.edit { p.all.keys.filter { it.startsWith(PEER) }.forEach(::remove) }

    private companion object {
        const val PEER = "peer:"
    }
}

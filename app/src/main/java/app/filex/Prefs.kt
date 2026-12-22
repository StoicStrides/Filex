package app.filex

import android.content.Context
import android.provider.Settings
import androidx.core.content.edit
import app.filex.core.BumpDetector
import app.filex.core.Peers
import app.filex.core.Protocol
import java.security.SecureRandom

/** This phone's identity, the phones it is paired with, and settings. */
class Prefs(context: Context) : Peers {
    private val p = context.getSharedPreferences("filex", Context.MODE_PRIVATE)

    override val myId: String = p.getString("id", null)
        ?: Protocol.hex(ByteArray(8).also { SecureRandom().nextBytes(it) }).also { id -> p.edit { putString("id", id) } }

    override val myName: String =
        (Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) ?: android.os.Build.MODEL)
            .take(40)

    var threshold: Float
        get() = p.getFloat("threshold", BumpDetector.NORMAL)
        set(v) = p.edit { putFloat("threshold", v) }

    var look: Look
        get() {
            val d = Look()
            return Look(
                p.getString("glow", d.glow)!!, p.getFloat("hue", d.hue), p.getFloat("thickness", d.thickness),
                p.getInt("haptics", d.haptics), Mode.entries.getOrElse(p.getInt("mode", 0)) { Mode.AUTO },
            )
        }
        set(v) = p.edit {
            putString("glow", v.glow)
            putFloat("hue", v.hue)
            putFloat("thickness", v.thickness)
            putInt("haptics", v.haptics)
            putInt("mode", v.mode.ordinal)
        }

    override val hasPeers: Boolean get() = p.all.keys.any { it.startsWith(PEER) }

    override fun secret(id: String): ByteArray? = p.getString(PEER + id, null)?.let(Protocol::unhex)

    override fun remember(id: String, secret: ByteArray) = p.edit { putString(PEER + id, Protocol.hex(secret)) }

    override fun name(id: String): String? = p.getString(NAME + id, null)

    override fun rename(id: String, name: String) = p.edit { putString(NAME + id, name) }

    fun forgetAll() = p.edit { p.all.keys.filter { it.startsWith(PEER) || it.startsWith(NAME) }.forEach(::remove) }

    private companion object {
        const val PEER = "peer:"
        const val NAME = "name:"
    }
}

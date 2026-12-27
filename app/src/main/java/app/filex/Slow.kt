package app.filex

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager

/** Says why files are going much slower than they did, if this phone can tell. */
class Slow(context: Context) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val wifi = context.getSystemService(WifiManager::class.java)
    private var best = 0L
    private var since = 0L

    fun start() {
        best = 0
        since = 0
    }

    /** [bytes] is the speed per second. [home] is whether they go over the home network. */
    fun why(bytes: Long, now: Long, home: Boolean): String? {
        best = maxOf(best, bytes)
        if (best == 0L || bytes >= maxOf(best / 3, SLOW)) {
            since = 0
            return null
        }
        if (since == 0L) since = now
        if (now - since < PATIENCE_MS) return null
        @Suppress("DEPRECATION") // The new way needs a request that stays open, for the same numbers.
        val link = if (home) runCatching { wifi.connectionInfo }.getOrNull() else null
        return reason(runCatching { power.currentThermalStatus }.getOrDefault(0), link?.frequency ?: 0, link?.txLinkSpeedMbps ?: 0)
    }

    companion object {
        private const val SLOW = 8_000_000L
        private const val PATIENCE_MS = 5_000

        fun reason(heat: Int, mhz: Int, mbit: Int) = when {
            heat >= PowerManager.THERMAL_STATUS_MODERATE -> "Your phone is hot, which slows it down"
            mhz in 2_400..2_500 -> "Your phone is on 2.4 GHz Wi-Fi, which is slow"
            mbit in 1..200 -> "Your phone's Wi-Fi signal is weak here"
            else -> null
        }
    }
}

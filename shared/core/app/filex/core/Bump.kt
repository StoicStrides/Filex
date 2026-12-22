package app.filex.core

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Finds the sharp knock of a bump in accelerometer readings. A bump changes the acceleration a lot
 * between two readings a few milliseconds apart; walking, turning and lifting change it slowly.
 */
class BumpDetector(var threshold: Float = NORMAL) {
    private var last: FloatArray? = null
    private var lastAt = 0L
    private var firedAt = -REFRACTORY_MS

    /** True when this reading is a knock. [at] is in milliseconds. */
    fun onReading(x: Float, y: Float, z: Float, at: Long): Boolean {
        val p = last
        val gap = at - lastAt
        last = floatArrayOf(x, y, z)
        lastAt = at
        if (p == null || gap > 100) return false
        val dx = x - p[0]
        val dy = y - p[1]
        val dz = z - p[2]
        if (sqrt(dx * dx + dy * dy + dz * dz) < threshold) return false
        if (at - firedAt < REFRACTORY_MS) return false
        firedAt = at
        return true
    }

    companion object {
        /** In m/s², from one reading to the next. */
        const val GENTLE = 3.5f
        const val NORMAL = 6f
        const val FIRM = 11f
        const val REFRACTORY_MS = 120L
    }
}

/**
 * Decides whether both phones felt the same knock. Their clocks differ, so [offset] (the other
 * clock minus this one) is measured first by bouncing messages back and forth.
 */
class BumpMatcher(private val windowMs: Long = 300) {
    private val local = ArrayDeque<Long>()
    private val remote = ArrayDeque<Long>()
    private var matchedAt = Long.MIN_VALUE / 2

    var offset: Long? = null
        private set
    private var bestTrip = Long.MAX_VALUE

    /** The quickest round trip gives the least room for error, so it wins. */
    fun onPong(sentAt: Long, remoteAt: Long, now: Long) {
        val trip = now - sentAt
        if (trip < 0 || trip > bestTrip) return
        bestTrip = trip
        offset = remoteAt - (sentAt + now) / 2
    }

    fun startSync() {
        bestTrip = Long.MAX_VALUE
    }

    fun onLocal(at: Long, now: Long): Boolean {
        local.addLast(at)
        return check(now)
    }

    fun onRemote(remoteAt: Long, now: Long): Boolean {
        val o = offset ?: return false
        remote.addLast(remoteAt - o)
        return check(now)
    }

    private fun check(now: Long): Boolean {
        local.removeAll { now - it > KEEP_MS }
        remote.removeAll { now - it > KEEP_MS }
        val hit = local.any { l -> remote.any { r -> abs(l - r) <= windowMs } }
        if (!hit) return false
        local.clear()
        remote.clear()
        // One bump makes several knocks; count them once.
        if (now - matchedAt < COOLDOWN_MS) return false
        matchedAt = now
        return true
    }

    companion object {
        const val KEEP_MS = 2_000L
        const val COOLDOWN_MS = 1_500L
    }
}

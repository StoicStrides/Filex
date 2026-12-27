package app.filex.core

import java.net.Inet4Address
import java.net.InetAddress

/**
 * The shortest way between two devices that are far away: from one home straight to the other, which shows both of them
 * where the other one is on the internet. Only used when both people have turned it on for each other.
 */
interface Straight {
    /** A way in to this device, for as long as it isn't closed. */
    interface Door {
        /** Where it is on the internet. */
        val address: String
        fun close()
    }

    /** Asks the router for a way in, or gives null where that isn't possible. Takes a few seconds. [onStreams] is called on any thread. */
    fun open(onStreams: (Streams) -> Unit): Door?

    /** Connects to a [Door] somewhere else. */
    fun dial(address: String): Streams

    companion object {
        /** Whether [a] can be somebody's place on the internet. Everything else is inside a home, or nowhere. */
        fun isPublic(a: InetAddress): Boolean {
            if (a !is Inet4Address) return false
            val (b, c, d) = a.address.map { it.toInt() and 255 }
            return !(a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress || b == 0 || b >= 240 ||
                // Providers that share one address between many homes, and addresses that are only for examples and tests.
                b == 100 && c in 64..127 || b == 192 && c == 0 && (d == 0 || d == 2) || b == 198 && (c in 18..19 || c == 51 && d == 100) || b == 203 && c == 0 && d == 113)
        }

        /** Reads "1.2.3.4:5678", and nothing that would have to be looked up. */
        fun parse(address: String): Pair<InetAddress, Int>? {
            val m = Regex("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3}):(\\d{1,5})").matchEntire(address) ?: return null
            val n = m.groupValues.drop(1).map(String::toInt)
            if (n.take(4).any { it > 255 } || n[4] !in 1..65535) return null
            return InetAddress.getByAddress(ByteArray(4) { n[it].toByte() }) to n[4]
        }
    }
}

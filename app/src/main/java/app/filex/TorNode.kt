package app.filex

import app.filex.core.Pipe
import app.filex.core.Streams
import net.freehaven.tor.control.TorControlConnection
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Talks to Tor, which runs inside Filex. Filex itself only ever connects to it on this phone, and Tor
 * is set to refuse everything but private addresses. Nothing else can go out this way.
 */
abstract class TorNode : Node {
    /** Starts Tor if it isn't running yet. Takes a few seconds. */
    protected abstract fun control(): TorControlConnection

    /** Where Tor takes calls to private addresses. */
    protected abstract val port: Int

    /** Opens a door on this phone for Tor to hand connections to, and says how Tor can find it. */
    protected abstract fun door(onStreams: (Streams) -> Unit): Pair<String, AutoCloseable>

    @Volatile private var turn = 0

    override fun open(onProgress: (Int) -> Unit) {
        val mine = ++turn
        thread(name = "filex-tor", isDaemon = true) {
            var told = -1
            while (mine == turn) {
                val now = runCatching {
                    val c = control()
                    if (mine == turn && c.getConf("DisableNetwork").firstOrNull()?.value != "0") {
                        c.setConf("DisableNetwork", "0")
                        // Forget the ways to others from last time. They're often out of date by now.
                        c.signal("NEWNYM")
                    }
                    val percent = Regex("PROGRESS=(\\d+)").find(c.getInfo("status/bootstrap-phase"))?.groupValues?.get(1)?.toInt() ?: 0
                    if (percent == 100 && c.getInfo("status/circuit-established") != "1") 99 else percent
                }.getOrDefault(0)
                // Tor finds a new way by itself after a hiccup. What's connected is still connected.
                if (now > told && mine == turn) {
                    told = now
                    onProgress(now)
                }
                Thread.sleep(if (told == 100) 30_000 else 500)
            }
        }
    }

    /** Tor stays in memory without a connection, which costs nothing and makes the next start quick. */
    override fun close() {
        turn++
        runCatching { control().setConf("DisableNetwork", "1") }
    }

    override fun forget() {
        runCatching { control().signal("NEWNYM") }
    }

    override fun host(seed: ByteArray, onStreams: (Streams) -> Unit): AutoCloseable {
        val (where, door) = door(onStreams)
        val name = Onion.address(seed).removeSuffix(".onion")
        try {
            // Left over, if Filex lost track of it.
            runCatching { control().delOnion(name) }
            control().addOnion(Onion.key(seed), mapOf(PORT to where))
        } catch (e: Exception) {
            door.close()
            throw e
        }
        return AutoCloseable {
            runCatching { control().delOnion(name) }
            door.close()
        }
    }

    override fun dial(address: String, seconds: Long, lane: Int): Streams {
        require(address.endsWith(".onion"))
        val s = Socket()
        // Tor gives up by itself, but not always.
        val tooLong = Pipe.timer.schedule({ thread(isDaemon = true) { runCatching { s.close() } } }, seconds, TimeUnit.SECONDS)
        try {
            s.connect(InetSocketAddress(HERE, port), 5_000)
            s.tcpNoDelay = true
            ask(s, address, lane)
            return Streams(s.getInputStream(), s.getOutputStream(), s::close)
        } catch (e: Exception) {
            runCatching { s.close() }
            // What Tor remembers about the way there may be out of date, and it would hold on to that for
            // a while. This makes it look again. Whoever is connected already stays connected.
            if (s.isConnected) runCatching { control().signal("NEWNYM") }
            throw e
        } finally {
            tooLong.cancel(false)
        }
    }

    /**
     * SOCKS5, the way that Tor takes requests (RFC 1928 and 1929). It ignores the name and password, except
     * that it never uses the same route for two different ones.
     */
    private fun ask(s: Socket, address: String, lane: Int) {
        val inp = DataInputStream(s.getInputStream())
        val name = address.toByteArray()
        val user = "lane$lane".toByteArray()
        s.getOutputStream().write(byteArrayOf(5, 1, 2))
        if (inp.readUnsignedByte() != 5 || inp.readUnsignedByte() != 2) throw IOException("not Tor")
        s.getOutputStream().write(byteArrayOf(1, user.size.toByte()) + user + byteArrayOf(1, 'x'.code.toByte()))
        if (inp.readUnsignedByte() != 1 || inp.readUnsignedByte() != 0) throw IOException("Tor wants something else")
        s.getOutputStream().write(byteArrayOf(5, 1, 0, 3, name.size.toByte()) + name + byteArrayOf((PORT shr 8).toByte(), PORT.toByte()))
        val answer = ByteArray(4).also(inp::readFully)
        if (answer[1].toInt() != 0) throw IOException("no way there: ${answer[1]}")
        // The address that follows means nothing here.
        inp.readFully(ByteArray(2 + when (answer[3].toInt()) { 1 -> 4; 4 -> 16; else -> inp.readUnsignedByte() }))
    }

    companion object {
        /** This phone, where Tor listens. Not getLoopbackAddress(), which is ::1 on Android, and nobody answers there. */
        val HERE: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

        /** On the private address, so it can't clash with anything. */
        const val PORT = 47_802
    }
}

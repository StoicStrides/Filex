package app.filex

import app.filex.core.Pipe
import app.filex.core.Streams
import net.freehaven.tor.control.TorControlConnection
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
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
    @Volatile final override var trouble: Trouble? = null
        private set
    /** The latest door for each address. */
    private val doors = ConcurrentHashMap<String, AutoCloseable>()
    private val forgetting = Forgetting { runCatching { control().signal("NEWNYM") } }

    override fun open(onProgress: (Int) -> Unit) {
        val mine = ++turn
        thread(name = "filex-tor", isDaemon = true) {
            var told = -1
            var toldAt = System.nanoTime()
            while (mine == turn) {
                var clock = false
                val now = runCatching {
                    val c = control()
                    if (mine == turn && c.getConf("DisableNetwork").firstOrNull()?.value != "0") {
                        c.setConf("DisableNetwork", "0")
                        // Forget the ways to others from last time. They're often out of date by now.
                        forgetting.now()
                    }
                    val line = c.getInfo("status/bootstrap-phase")
                    clock = line.contains("clock skew", ignoreCase = true) || line.contains("CLOCK_SKEW")
                    val percent = Regex("PROGRESS=(\\d+)").find(line)?.groupValues?.get(1)?.toInt() ?: 0
                    if (percent == 100 && c.getInfo("status/circuit-established") != "1") 99 else percent
                }.getOrDefault(0)
                // Tor finds a new way by itself after a hiccup. What's connected is still connected.
                val why = if (maxOf(now, told) == 100) null else if (clock) Trouble.CLOCK else if (now <= told && System.nanoTime() - toldAt > STUCK_NS) Trouble.BLOCKED else null
                if ((now > told || why != trouble) && mine == turn) {
                    if (now > told) {
                        told = now
                        toldAt = System.nanoTime()
                    }
                    trouble = why
                    onProgress(told)
                }
                Thread.sleep(if (told == 100) 30_000 else 500)
            }
        }
    }

    /** Tor stays in memory without a connection, which costs nothing and makes the next start quick. */
    override fun close() {
        turn++
        trouble = null
        runCatching { control().setConf("DisableNetwork", "1") }
    }

    override fun forget() = forgetting.soon()
    override fun await() = forgetting.await()

    override fun host(seed: ByteArray, onStreams: (Streams) -> Unit): AutoCloseable {
        val (where, door) = door(onStreams)
        val name = Onion.address(seed).removeSuffix(".onion")
        try {
            // Left over, if Filex lost track of it.
            runCatching { control().delOnion(name) }
            control().addOnion(Onion.key(seed), mapOf(PORT to where))
            doors[name] = door
        } catch (e: Exception) {
            door.close()
            throw e
        }
        return AutoCloseable {
            // A newer door can have the same address by now, and that one stays.
            if (doors.remove(name, door)) runCatching { control().delOnion(name) }
            door.close()
        }
    }

    override fun dial(address: String, seconds: Long, lane: Int): Streams {
        require(address.endsWith(".onion"))
        val s = Socket()
        forgetting.begin()
        var through = false
        // Tor gives up by itself, but not always.
        val tooLong = Pipe.timer.schedule({ thread(isDaemon = true) { runCatching { s.close() } } }, seconds, TimeUnit.SECONDS)
        try {
            s.connect(InetSocketAddress(HERE, port), 5_000)
            s.tcpNoDelay = true
            ask(s, address, lane)
            through = true
            return Streams(s.getInputStream(), s.getOutputStream(), s::close)
        } catch (e: Exception) {
            runCatching { s.close() }
            throw e
        } finally {
            // Whoever is connected already stays connected.
            forgetting.end(failed = !through && s.isConnected)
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

        /** Getting no further for this long means that something is in the way. */
        private const val STUCK_NS = 45_000_000_000

        /** On the private address, so it can't clash with anything. */
        const val PORT = 47_802
    }
}

/**
 * What Tor remembers about the way to someone may be out of date, and it won't look again for a quarter of an hour
 * unless it's told to forget. It does that once in 10 seconds at most. Told sooner, it does it later, and that
 * cuts off whoever is just being called. So it's only told when it can do it at once, and between calls.
 */
internal class Forgetting(private val everyMs: Long = 10_500, private val lateMs: Long = 15_000, private val forget: () -> Unit) {
    private val lock = Object()
    private var at = clock() - everyMs
    private var needed = false
    private var calls = 0

    private fun clock() = System.nanoTime() / 1_000_000

    /** Before anyone is called. */
    fun now() = synchronized(lock) {
        needed = false
        at = clock()
        forget()
    }

    fun soon() = synchronized(lock) {
        needed = true
        ifPossible()
    }

    fun begin() = synchronized(lock) {
        ifPossible()
        calls++
    }

    fun end(failed: Boolean) = synchronized(lock) {
        calls--
        if (failed) needed = true
        ifPossible()
        lock.notifyAll()
    }

    /** Until a new call has a chance. Doesn't wait forever for other calls, because they can take a minute. */
    fun await() = synchronized(lock) {
        val late = clock() + lateMs
        while (needed) {
            ifPossible(anyway = clock() > late)
            if (needed) lock.wait((everyMs / 50).coerceAtLeast(1))
        }
    }

    private fun ifPossible(anyway: Boolean = false) {
        if (needed && clock() - at >= everyMs && (calls == 0 || anyway)) now()
    }
}

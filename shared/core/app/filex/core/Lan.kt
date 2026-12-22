package app.filex.core

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.InterfaceAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * How a phone and a computer on the same home network find each other.
 *
 * The computer calls out to the whole network, the phone answers it alone, and then the computer
 * connects to the phone. Done this way round, nothing has to be let in through the Windows firewall.
 * The calls hold a random number and nothing else. Who is there, and every file, is only exchanged
 * once the connection is encrypted.
 */
object Lan {
    /** Where phones listen for a computer calling. */
    const val CALL_PORT = 47_800
    /** Where phones take the connection, unless something else already uses it. */
    const val LINK_PORT = 47_801
    internal const val CALL = "FILEX CALL "
    internal const val ANSWER = "FILEX HERE "

    /** Only ever true in tests, where both ends are on one machine. */
    @Volatile var allowLoopback = false

    /** Filex talks to addresses that only exist inside a home, never to one on the internet. */
    fun isPrivate(a: InetAddress) =
        a is Inet4Address && (a.isSiteLocalAddress || a.isLinkLocalAddress || allowLoopback && a.isLoopbackAddress)

    /** This device's addresses on the home network, leaving out mobile data, VPNs and Wi-Fi Direct. */
    fun addresses(): List<InterfaceAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { n -> n.isUp && (allowLoopback || !n.isLoopback) && NOT_HOME.none { n.name.startsWith(it) } }
            .flatMap { it.interfaceAddresses }.filter { it.address != null && isPrivate(it.address) }
    }.getOrDefault(emptyList())

    private val NOT_HOME = listOf("p2p", "rmnet", "ccmni", "tun", "ppp", "v4-", "dummy", "docker", "wg", "ipsec")

    internal fun streams(s: Socket): Streams {
        s.tcpNoDelay = true
        return Streams(s.getInputStream(), s.getOutputStream(), s::close)
    }
}

/** The phone's side: waits for a computer to call. [main] runs things on the main thread. */
class LanDoor(
    private val main: (() -> Unit) -> Unit,
    private val callPort: Int = Lan.CALL_PORT,
    private val linkPort: Int = Lan.LINK_PORT,
    /** Android needs asking before it lets calls to the whole network through. */
    private val listening: (Boolean) -> Unit = {},
    /** Keeps taking connections after the first, for a phone with several computers. */
    private val stays: Boolean = false,
    private val onStreams: (Streams, first: Boolean) -> Unit,
) : Radio {
    @Volatile private var round = 0
    private val open = HashSet<AutoCloseable>()
    private val avoid = ConcurrentHashMap<InetAddress, Long>()

    /** Where the latest connection came from. */
    var last: InetAddress? = null
        private set

    /** Out of sight: only computers that already know the address get through, which saves battery. */
    @Volatile private var calm = false
    private var searching = false

    fun calm(on: Boolean) {
        calm = on
        if (searching) listening(!on)
    }

    override fun search() {
        rest()
        val mine = round
        searching = true
        listening(!calm)
        thread(name = "filex-door", isDaemon = true) {
            val me = Protocol.hex(Handshake.random(8))
            var known: List<InetAddress>? = null
            var doors = emptyList<ServerSocket>()
            while (mine == round) {
                // Wi-Fi comes and goes, and brings a new address each time.
                val now = Lan.addresses().map { it.address }.distinct()
                if (now != known) {
                    known = now
                    doors.forEach { runCatching { it.close() } }
                    doors = now.mapNotNull { door(it, mine) }
                }
                val call = keep(mine) { DatagramSocket(null).apply { reuseAddress = true; soTimeout = 3_000; bind(InetSocketAddress(callPort)) } }
                if (call == null) {
                    Thread.sleep(3_000)
                    continue
                }
                call.use { answer(it, me, doors, mine) }
            }
            doors.forEach { runCatching { it.close() } }
        }
    }

    private fun door(at: InetAddress, mine: Int): ServerSocket? {
        // On one address, so nothing on mobile data can reach it.
        val s = keep(mine) { ServerSocket(linkPort, 4, at) } ?: keep(mine) { ServerSocket(0, 4, at) } ?: return null
        thread(name = "filex-door-accept", isDaemon = true) {
            while (mine == round) {
                val socket = runCatching { s.accept() }.getOrNull() ?: break
                val from = socket.inetAddress
                if (!Lan.isPrivate(from) || System.currentTimeMillis() < (avoid[from] ?: 0)) {
                    runCatching { socket.close() }
                    continue
                }
                main {
                    if (mine == round) {
                        last = from
                        if (!stays) rest()
                        onStreams(Lan.streams(socket), false)
                    } else {
                        runCatching { socket.close() }
                    }
                }
            }
        }
        return s
    }

    private fun answer(call: DatagramSocket, me: String, doors: List<ServerSocket>, mine: Int) {
        val buffer = ByteArray(200)
        val until = System.nanoTime() + (if (calm) 30 else 6) * 1_000_000_000L
        while (mine == round && System.nanoTime() < until) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                call.receive(packet)
            } catch (_: java.net.SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                return
            }
            if (!Lan.isPrivate(packet.address) || !String(buffer, 0, packet.length).startsWith(Lan.CALL)) continue
            // Several doors only when this phone is on several networks. Each answer names its own.
            for (d in doors) {
                val text = "${Lan.ANSWER}$me ${d.inetAddress.hostAddress} ${d.localPort}".toByteArray()
                runCatching { call.send(DatagramPacket(text, text.size, packet.address, packet.port)) }
            }
        }
    }

    private fun <T : AutoCloseable> keep(mine: Int, make: () -> T): T? {
        val made = runCatching(make).getOrNull() ?: return null
        synchronized(open) {
            if (mine == round) {
                open += made
                return made
            }
        }
        runCatching { made.close() }
        return null
    }

    override fun rest() {
        val old = synchronized(open) {
            round++
            open.toList().also { open.clear() }
        }
        searching = false
        listening(false)
        if (old.isNotEmpty()) thread(isDaemon = true) { old.forEach { runCatching { it.close() } } }
    }

    override fun avoidLast(ms: Long) {
        last?.let { avoid(it, ms) }
    }

    fun avoid(who: InetAddress, ms: Long) {
        avoid[who] = System.currentTimeMillis() + ms
    }

    /** Gives everyone another chance, for example because the person wants to pair. */
    fun forgive() = avoid.clear()
}

/** The computer's side: calls out until a phone answers, then connects to it. */
class LanCaller(
    private val main: (() -> Unit) -> Unit,
    private val callPort: Int = Lan.CALL_PORT,
    private val linkPort: Int = Lan.LINK_PORT,
    private val onStreams: (Streams, first: Boolean) -> Unit,
) : Radio {
    @Volatile private var round = 0
    private val avoid = ConcurrentHashMap<String, Long>()

    /** Phones to try directly, for networks that don't pass calls on. */
    @Volatile var known: List<InetAddress> = emptyList()

    /** The phone that this computer last connected to. */
    @Volatile var last: InetAddress? = null
        private set
    private var lastId: String? = null

    override fun search() {
        val mine = ++round
        thread(name = "filex-call", isDaemon = true) {
            val me = Protocol.hex(Handshake.random(8))
            val text = (Lan.CALL + me).toByteArray()
            var turn = 0
            while (mine == round) {
                try {
                    DatagramSocket().use { s ->
                        s.broadcast = true
                        s.soTimeout = 250
                        for (n in 0 until 10) {
                            if (mine != round) return@thread
                            for (to in everyone()) runCatching { s.send(DatagramPacket(text, text.size, to, callPort)) }
                            if (listen(s, mine)) return@thread
                            if (turn++ % 3 == 0) for (a in known) {
                                if (mine == round && nearby(a) && connect(a, linkPort, a.hostAddress, mine)) return@thread
                            }
                        }
                    }
                } catch (_: IOException) {
                    Thread.sleep(1_500)
                }
            }
        }
    }

    private fun everyone(): Set<InetAddress> =
        (Lan.addresses().mapNotNull { it.broadcast ?: it.address.takeIf { _ -> Lan.allowLoopback } } + InetAddress.getByName("255.255.255.255")).toSet()

    /** Whether an address belongs to a network that this computer is on now. */
    private fun nearby(a: InetAddress) = Lan.isPrivate(a) && Lan.addresses().any { mine ->
        val bits = mine.networkPrefixLength.toInt().coerceIn(0, 32)
        val mask = if (bits == 0) 0 else -1 shl (32 - bits)
        number(a) and mask == number(mine.address) and mask
    }

    private fun number(a: InetAddress) = a.address.fold(0) { n, b -> n shl 8 or (b.toInt() and 0xff) }

    private fun listen(s: DatagramSocket, mine: Int): Boolean {
        val buffer = ByteArray(200)
        val until = System.nanoTime() + 1_200_000_000L
        while (mine == round && System.nanoTime() < until) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                s.receive(packet)
            } catch (_: java.net.SocketTimeoutException) {
                continue
            }
            if (!Lan.isPrivate(packet.address)) continue
            val words = String(buffer, 0, packet.length).takeIf { it.startsWith(Lan.ANSWER) }?.removePrefix(Lan.ANSWER)?.split(' ') ?: continue
            val port = words.getOrNull(2)?.toIntOrNull()?.takeIf { it in 1..65535 } ?: continue
            // The answer came from there, so that is where the phone can be reached.
            if (connect(packet.address, port, words[0], mine)) return true
        }
        return false
    }

    private fun connect(to: InetAddress, port: Int, id: String, mine: Int): Boolean {
        if (System.currentTimeMillis() < (avoid[id] ?: 0) || System.currentTimeMillis() < (avoid[to.hostAddress] ?: 0)) return false
        val socket = Socket()
        try {
            if (!Lan.isPrivate(to)) throw IOException("not a home address")
            socket.connect(InetSocketAddress(to, port), 2_500)
        } catch (_: IOException) {
            runCatching { socket.close() }
            return false
        }
        main {
            if (mine == round) {
                last = to
                lastId = id
                rest()
                onStreams(Lan.streams(socket), true)
            } else {
                runCatching { socket.close() }
            }
        }
        return true
    }

    override fun rest() {
        round++
    }

    override fun avoidLast(ms: Long) {
        val until = System.currentTimeMillis() + ms
        lastId?.let { avoid[it] = until }
        last?.let { avoid[it.hostAddress] = until }
    }
}

/** For connections that have no second, faster one to switch to. */
object NoWifi : Wifi {
    override fun host(quick: Boolean, onOpen: (String, String, Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit) = onFail()
    override fun join(invite: Invite, onJoined: (Streams) -> Unit, onFail: () -> Unit) = onFail()
    override fun close() = Unit
}

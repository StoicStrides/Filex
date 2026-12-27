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
 * Two computers both call, and both answer if the person lets them, so one that Windows lets through is enough.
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
    /** At the end of both, when it comes from a computer. Phones take no notice. */
    internal const val COMPUTER = " computer"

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

    fun call(to: InetAddress, port: Int): Streams {
        val s = Socket()
        try {
            s.connect(InetSocketAddress(to, port), 2_500)
        } catch (e: IOException) {
            runCatching { s.close() }
            throw e
        }
        return streams(s)
    }

    internal fun streams(s: Socket): Streams {
        s.tcpNoDelay = true
        return Streams(s.getInputStream(), s.getOutputStream(), s::close)
    }
}

/** Where a [Hub] gets its connections from. */
interface Door {
    /** Where the latest connection came from. */
    val last: InetAddress?
    fun search()
    fun rest()
    /** Out of sight: only those who already know the address get through, which saves battery. */
    fun calm(on: Boolean) = Unit
    fun avoid(who: InetAddress, ms: Long)
    /** Leaves it to them to connect. They're still welcome. */
    fun letThemCall(who: InetAddress, ms: Long) = Unit
    /** Gives everyone another chance, for example because the person wants to pair. */
    fun forgive()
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
    /** On a computer: answers only to other computers, and not to the one with this number, which is itself. */
    private val computer: String? = null,
    /** One more connection for one that's there already. */
    private val onLane: (id: String, Streams) -> Unit = { _, s -> Pipe.timer.execute { runCatching { s.close() } } },
    private val onStreams: (Streams, first: Boolean) -> Unit,
) : Radio, Door {
    @Volatile private var round = 0
    private val open = HashSet<AutoCloseable>()
    private val avoid = ConcurrentHashMap<InetAddress, Long>()

    override var last: InetAddress? = null
        private set

    @Volatile private var calm = false
    private var searching = false
    @Volatile internal var ports = emptyList<Int>()
        private set

    override fun calm(on: Boolean) {
        calm = on
        if (searching) listening(!on)
    }

    override fun search() {
        rest()
        val mine = round
        searching = true
        listening(!calm)
        thread(name = "filex-door", isDaemon = true) {
            val me = computer ?: Protocol.hex(Handshake.random(8))
            var known: List<InetAddress>? = null
            var doors = emptyList<ServerSocket>()
            while (mine == round) {
                // Wi-Fi comes and goes, and brings a new address each time.
                val now = Lan.addresses().map { it.address }.distinct()
                if (now != known) {
                    known = now
                    doors.forEach { runCatching { it.close() } }
                    doors = now.mapNotNull { door(it, mine) }
                    ports = doors.map { it.localPort }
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
        val s = keep(mine) { ServerSocket(linkPort, 16, at) } ?: keep(mine) { ServerSocket(0, 16, at) } ?: return null
        thread(name = "filex-door-accept", isDaemon = true) {
            while (mine == round) {
                val socket = runCatching { s.accept() }.getOrNull() ?: break
                val from = socket.inetAddress
                if (!Lan.isPrivate(from) || System.currentTimeMillis() < (avoid[from] ?: 0)) {
                    runCatching { socket.close() }
                    continue
                }
                val streams = runCatching { Lan.streams(socket) }.getOrNull() ?: continue
                Link.sort(streams) { lane, sorted ->
                    main {
                        if (mine != round) {
                            Pipe.timer.execute { runCatching { socket.close() } }
                        } else if (lane != null) {
                            onLane(lane, sorted)
                        } else {
                            last = from
                            if (!stays) rest()
                            onStreams(sorted, false)
                        }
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
            val text = String(buffer, 0, packet.length)
            if (!Lan.isPrivate(packet.address) || !text.startsWith(Lan.CALL)) continue
            if (computer != null && (!text.endsWith(Lan.COMPUTER) || computer in text)) continue
            // Several doors only when this phone is on several networks. Each answer names its own.
            for (d in doors) {
                val here = ("${Lan.ANSWER}$me ${d.inetAddress.hostAddress} ${d.localPort}" + if (computer != null) Lan.COMPUTER else "").toByteArray()
                runCatching { call.send(DatagramPacket(here, here.size, packet.address, packet.port)) }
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

    override fun avoid(who: InetAddress, ms: Long) {
        avoid[who] = System.currentTimeMillis() + ms
    }

    override fun forgive() = avoid.clear()
}

/** The computer's side: calls out, connects to whoever answers, and goes on calling for whoever comes later. */
class LanCaller(
    private val main: (() -> Unit) -> Unit,
    private val callPort: Int = Lan.CALL_PORT,
    private val linkPort: Int = Lan.LINK_PORT,
    /** Whether there's a connection to that address already. */
    private val taken: (InetAddress) -> Boolean = { false },
    /** Where this computer listens for others. The same, unless both are on one machine for a test. */
    hearPort: Int = callPort,
    /** One more connection for one that's there already. */
    onLane: (id: String, Streams) -> Unit = { _, s -> Pipe.timer.execute { runCatching { s.close() } } },
    private val onStreams: (Streams, first: Boolean, computer: Boolean) -> Unit,
) : Door {
    @Volatile private var round = 0
    private val avoid = ConcurrentHashMap<String, Long>()
    private val me = Protocol.hex(Handshake.random(8))
    /** When other computers were first heard, by their number. */
    private val heard = HashMap<String, Long>()
    /** Whoever this side has connected to, by number and by address. One that's on two networks answers twice. */
    private val with = ConcurrentHashMap.newKeySet<String>()

    /** Places to try directly, for networks that don't pass calls on. */
    @Volatile var known: List<InetAddress> = emptyList()

    /** What to do next, sooner than planned. */
    @Volatile private var hurry = true
    @Volatile private var connected = false

    override var last: InetAddress? = null
        private set

    // Only for other computers. Windows asks the person before it lets them in, so not without a reason.
    private val door: LanDoor = LanDoor(main, hearPort, linkPort, stays = true, computer = me, onLane = onLane) { s, first ->
        last = inside()
        onStreams(s, first, true)
    }
    private fun inside() = door.last

    /** Lets other computers connect to this one. */
    var opens = false
        set(on) {
            if (field == on) return
            field = on
            if (running) if (on) door.search() else door.rest()
        }
    private var running = false

    override fun search() {
        val mine = ++round
        running = true
        hurry = true
        if (opens) door.search()
        thread(name = "filex-call", isDaemon = true) {
            val text = (Lan.CALL + me + Lan.COMPUTER).toByteArray()
            var turn = 0
            while (mine == round) {
                try {
                    DatagramSocket().use { s ->
                        s.broadcast = true
                        s.soTimeout = 250
                        for (n in 0 until 10) {
                            if (mine != round) return@thread
                            for (to in everyone()) runCatching { s.send(DatagramPacket(text, text.size, to, callPort)) }
                            listen(s, mine)
                            if (turn++ % 3 == 0) for (a in known) if (mine == round && nearby(a)) connect(a, linkPort, a.hostAddress, false, mine)
                            // Someone is there already, so there's no rush to find more.
                            var wait = 0
                            while (connected && !hurry && mine == round && wait++ < 15) Thread.sleep(200)
                            hurry = false
                        }
                    }
                } catch (_: IOException) {
                    Thread.sleep(1_500)
                }
            }
        }
    }

    /** Looks again right away, because someone has gone or the person is waiting. */
    fun again(connected: Boolean) {
        this.connected = connected
        hurry = true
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

    private fun listen(s: DatagramSocket, mine: Int) {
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
            val computer = words.getOrNull(3) == Lan.COMPUTER.trim()
            // Two computers hear each other. One of them connects, and the other one only if nothing comes of that.
            if (computer) {
                val now = System.currentTimeMillis()
                if (me > words[0] && now - heard.getOrPut(words[0]) { now } < 5_000) continue
            }
            // The answer came from there, so that is where it can be reached.
            connect(packet.address, port, words[0], computer, mine)
        }
    }

    private fun connect(to: InetAddress, port: Int, id: String, computer: Boolean, mine: Int) {
        val now = System.currentTimeMillis()
        val place = "${to.hostAddress}:$port"
        // That would be this computer itself.
        if (port in door.ports && Lan.addresses().any { it.address == to }) return
        if (now < (avoid[id] ?: 0) || now < (avoid[to.hostAddress] ?: 0) || id in with || place in with || !Lan.allowLoopback && taken(to)) return
        val socket = Socket()
        try {
            if (!Lan.isPrivate(to)) throw IOException("not a home address")
            socket.connect(InetSocketAddress(to, port), 2_500)
        } catch (_: IOException) {
            runCatching { socket.close() }
            return
        }
        with += id
        with += place
        val s = Lan.streams(socket)
        val streams = Streams(s.input, s.output) {
            with -= id
            with -= place
            s.close()
        }
        streams.again = { Lan.call(to, port) }
        main {
            if (mine == round) {
                last = to
                onStreams(streams, true, computer)
            } else {
                runCatching { streams.close() }
            }
        }
    }

    override fun rest() {
        round++
        running = false
        door.rest()
    }

    override fun avoid(who: InetAddress, ms: Long) {
        avoid[who.hostAddress] = System.currentTimeMillis() + ms
        door.avoid(who, ms)
    }

    override fun letThemCall(who: InetAddress, ms: Long) {
        avoid[who.hostAddress] = System.currentTimeMillis() + ms
    }

    override fun forgive() {
        avoid.clear()
        door.forgive()
        hurry = true
    }
}

/** For connections that have no second, faster one to switch to. */
object NoWifi : Wifi {
    override fun host(quick: Boolean, onOpen: (String, String, Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit) = onFail()
    override fun join(invite: Invite, onJoined: (Streams) -> Unit, onFail: () -> Unit) = onFail()
    override fun close() = Unit
}

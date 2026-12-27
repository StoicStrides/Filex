package app.filex

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import app.filex.core.Handshake
import app.filex.core.Invite
import app.filex.core.Lan
import app.filex.core.Link
import app.filex.core.Net
import app.filex.core.Protocol
import app.filex.core.Streams
import app.filex.core.Wifi
import java.io.Closeable
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Wi-Fi Direct: one phone opens a small private network and the other joins it, with no router and
 * no internet. This is the only place in Filex that uses network sockets, and it refuses any
 * address outside that private network.
 */
@SuppressLint("MissingPermission", "NewApi", "InlinedApi") // MainActivity asks before anything here runs, and [wide] is only for newer phones.
class WifiDirect(context: Context) : Wifi, Net {
    private val main = Handler(Looper.getMainLooper())
    private val wifi = context.getSystemService(WifiManager::class.java)
    private val p2p = context.getSystemService(WifiP2pManager::class.java)
    private val channel by lazy { p2p?.initialize(context, Looper.getMainLooper(), null) }

    @Volatile private var round = 0
    private var server: ServerSocket? = null
    private var used = false
    /** The network that several phones come to, while there is one: its name, its password, and this phone's address in it. */
    private var group: Triple<String, String, InetAddress>? = null

    override fun host(quick: Boolean, onOpen: (String, String, Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit) =
        host(if (quick) WifiP2pConfig.GROUP_OWNER_BAND_5GHZ else WifiP2pConfig.GROUP_OWNER_BAND_AUTO, onOpen, onJoined, onFail)

    // The 6 GHz band needs a newer kind of Wi-Fi Direct. Where that doesn't work after all, it's not tried for ever.
    override val wide get() = Build.VERSION.SDK_INT >= 36 && notes.getInt(FAILED, 0) < 2 && wifi?.is6GHzBandSupported == true && p2p?.isWiFiDirectR2Supported == true
    override fun hostWide(onOpen: (String, String, Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit) =
        host(WIDE, onOpen, { worked(true); onJoined(it) }) { worked(false); onFail() }

    private val notes = context.getSharedPreferences("wifi", Context.MODE_PRIVATE)
    private fun worked(yes: Boolean) {
        if (yes || usable()) notes.edit().putInt(FAILED, if (yes) 0 else notes.getInt(FAILED, 0) + 1).apply()
    }

    private fun host(band: Int, onOpen: (String, String, Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit) {
        val mine = ++round
        val fail = failer(mine, onFail)
        create(band, mine, fail) { name, password, address ->
            thread(name = "filex-host", isDaemon = true) {
                try {
                    // Listens on the private network only, never on the home network.
                    val s = ServerSocket(0, 1, address).apply { soTimeout = 30_000 }
                    main.post {
                        if (mine == round) {
                            server = s
                            onOpen(name, password, s.localPort)
                        } else {
                            runCatching { s.close() }
                        }
                    }
                    joined(s.accept(), mine, onJoined)
                    runCatching {
                        s.soTimeout = 0
                        while (true) {
                            val more = s.accept().apply { tcpNoDelay = true }
                            Link.sort(Streams(more.getInputStream(), more.getOutputStream(), more::close)) { lane, streams ->
                                if (lane == null || mine != round) runCatching { streams.close() } else onLane(lane, streams)
                            }
                        }
                    }
                } catch (e: IOException) {
                    main.post { fail("nobody joined: ${e.message}") }
                }
            }
        }
    }

    override fun open(quick: Boolean, keep: Boolean, onOpen: (String, String) -> Unit, onFail: () -> Unit) {
        val mine = ++round
        val fail = failer(mine, onFail)
        val fresh = {
            create(if (quick) WifiP2pConfig.GROUP_OWNER_BAND_5GHZ else WifiP2pConfig.GROUP_OWNER_BAND_AUTO, mine, fail) { name, password, address ->
                group = Triple(name, password, address)
                onOpen(name, password)
            }
        }
        val before = group.takeIf { keep && usable() } ?: return fresh()
        // Android can take a network down at any time.
        p2p!!.requestGroupInfo(channel) { g ->
            if (mine == round) if (g?.isGroupOwner == true && g.networkName == before.first) onOpen(before.first, before.second) else fresh()
        }
    }

    override fun door(onOpen: (port: Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit): () -> Unit {
        var shut = false
        var open: ServerSocket? = null
        val address = group?.third
        thread(name = "filex-door", isDaemon = true) {
            try {
                val s = ServerSocket(0, 1, address ?: throw IOException("no network")).apply { soTimeout = 30_000 }
                main.post {
                    if (shut) return@post close(s)
                    open = s
                    onOpen(s.localPort)
                }
                val socket = s.accept()
                s.close()
                socket.tcpNoDelay = true
                main.post { if (shut) close(socket) else onJoined(Streams(socket.getInputStream(), socket.getOutputStream(), socket::close)) }
            } catch (e: IOException) {
                Log.w(TAG, "Wi-Fi Direct: nobody came in: ${e.message}")
                main.post { if (!shut) onFail() }
            }
        }
        return {
            shut = true
            open?.let(::close)
        }
    }

    private fun close(s: Closeable) = thread(isDaemon = true) { runCatching { s.close() } }.let { }

    /** Opens a new network, and says what it's called when this phone has an address in it. */
    private fun create(band: Int, mine: Int, fail: (String) -> Unit, onUp: (name: String, password: String, address: InetAddress) -> Unit) {
        if (!usable()) return fail("Wi-Fi is off")
        val name = "DIRECT-fx" + Protocol.hex(Handshake.random(4))
        val password = Protocol.hex(Handshake.random(16))
        val config = runCatching { config(name, password).setGroupOperatingBand(band).apply { if (band == WIDE) newer() }.build() }.getOrNull()
            ?: return fail("can't use that band")
        leave {
            if (mine != round) return@leave
            val c = channel ?: return@leave fail("no Wi-Fi Direct")
            used = true
            p2p!!.createGroup(c, config, result(fail))
            poll(mine, if (band == WIDE) 6_000 else 12_000, fail) { claim ->
                p2p.requestGroupInfo(c) { g ->
                    val address = g?.takeIf { it.isGroupOwner && it.networkName == name }?.`interface`?.let(::addressOf)
                    if (address != null && claim()) onUp(name, password, address)
                }
            }
        }
    }

    override fun join(invite: Invite, onJoined: (Streams) -> Unit, onFail: () -> Unit) {
        val mine = ++round
        val fail = failer(mine) { if (invite.wide) worked(false); onFail() }
        if (!usable()) return fail("Wi-Fi is off")
        val config = runCatching { config(invite.network, invite.password).apply { if (invite.wide) setGroupOperatingBand(WIDE).newer() }.build() }.getOrNull()
            ?: return fail("bad invite")
        leave {
            if (mine != round) return@leave
            val c = channel ?: return@leave fail("no Wi-Fi Direct")
            used = true
            p2p!!.connect(c, config, result(fail))
            poll(mine, if (invite.wide) 10_000 else 25_000, fail) { claim ->
                p2p.requestConnectionInfo(c) { info ->
                    val address = info?.takeIf { it.groupFormed && !it.isGroupOwner }?.groupOwnerAddress
                    if (address == null || !claim()) return@requestConnectionInfo
                    thread(name = "filex-join", isDaemon = true) {
                        val end = SystemClock.elapsedRealtime() + 8_000
                        var error: Exception? = null
                        // The network can take a moment to carry traffic after it says it's ready.
                        while (SystemClock.elapsedRealtime() < end && mine == round) {
                            val socket = Socket()
                            try {
                                val there = InetSocketAddress(private(address), invite.port)
                                socket.connect(there, 3_000)
                                return@thread joined(socket, mine, onJoined) { Lan.call(there.address, there.port) }
                            } catch (e: IOException) {
                                error = e
                                runCatching { socket.close() }
                                Thread.sleep(300)
                            }
                        }
                        main.post { fail("couldn't reach the other phone: ${error?.message}") }
                    }
                }
            }
        }
    }

    override fun close() {
        round++
        server?.let { s -> thread(isDaemon = true) { runCatching { s.close() } } }
        server = null
        if (used) leave {}
    }

    @Volatile private var onLane: (String, Streams) -> Unit = { _, s -> runCatching { s.close() } }
    override fun lanes(on: (id: String, Streams) -> Unit) {
        onLane = on
    }

    private fun usable() = p2p != null && wifi?.isWifiEnabled == true && channel != null

    private fun WifiP2pConfig.Builder.newer() = setPccModeConnectionType(WifiP2pConfig.PCC_MODE_CONNECTION_TYPE_R2_ONLY)

    private fun config(name: String, password: String) =
        WifiP2pConfig.Builder().setNetworkName(name).setPassphrase(password).enablePersistentMode(false)

    private fun joined(socket: Socket, mine: Int, onJoined: (Streams) -> Unit, again: (() -> Streams)? = null) {
        socket.tcpNoDelay = true
        main.post {
            if (mine == round) {
                onJoined(Streams(socket.getInputStream(), socket.getOutputStream(), socket::close).also { it.again = again })
            } else {
                thread(isDaemon = true) { runCatching { socket.close() } }
            }
        }
    }

    /** Leaves whatever private network this phone is in, then carries on either way. */
    private fun leave(then: () -> Unit) {
        used = false
        group = null
        val c = channel ?: return then()
        p2p!!.removeGroup(
            c,
            object : WifiP2pManager.ActionListener {
                // Android needs a moment to put the radio back.
                override fun onSuccess() { main.postDelayed(then, 500) }
                override fun onFailure(reason: Int) = then()
            },
        )
    }

    private fun result(fail: (String) -> Unit) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = Unit
        override fun onFailure(reason: Int) = fail("Android refused ($reason)")
    }

    /** Reports a failure once, and only if nothing newer has started. */
    private fun failer(mine: Int, onFail: () -> Unit): (String) -> Unit {
        var done = false
        return { why ->
            if (!done && mine == round) {
                done = true
                Log.w(TAG, "Wi-Fi Direct: $why")
                onFail()
            }
        }
    }

    /** Repeats [ask] until it finds something and calls `claim`, which says whether to go ahead. */
    private fun poll(mine: Int, ms: Long, fail: (String) -> Unit, ask: (claim: () -> Boolean) -> Unit) {
        val end = SystemClock.elapsedRealtime() + ms
        var over = false
        fun step() {
            if (over || mine != round) return
            if (SystemClock.elapsedRealtime() > end) {
                over = true
                return fail("took too long")
            }
            ask {
                val go = !over && mine == round
                if (go) over = true
                go
            }
            main.postDelayed(::step, 250)
        }
        step()
    }

    private fun addressOf(name: String): InetAddress? = runCatching {
        NetworkInterface.getByName(name)?.inetAddresses?.toList()?.firstOrNull { it is Inet4Address }?.let(::private)
    }.getOrNull()

    private fun private(a: InetAddress): InetAddress {
        if (!a.isSiteLocalAddress && !a.isLinkLocalAddress) throw IOException("not a private address")
        return a
    }

    private companion object {
        const val TAG = "Filex"
        const val WIDE = WifiP2pConfig.GROUP_OWNER_BAND_6GHZ
        const val FAILED = "wideFailed"
    }
}

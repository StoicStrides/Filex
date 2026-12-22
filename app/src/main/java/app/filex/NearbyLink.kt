package app.filex

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import app.filex.core.Msg
import app.filex.core.OutFile
import app.filex.core.Progress
import app.filex.core.Session
import app.filex.core.Transport
import app.filex.core.Trust
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.BandwidthInfo
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.random.Random

sealed interface LinkState {
    data object Off : LinkState
    data object Searching : LinkState
    data class Connecting(val name: String) : LinkState
    /** [waiting] means that this phone said yes and the other hasn't yet. */
    data class Code(val name: String, val code: String, val waiting: Boolean) : LinkState
    data class Ready(val name: String, val fast: Boolean) : LinkState
    data class Problem(val text: String) : LinkState
}

/**
 * Finds the other phone and keeps a connection open, so that a bump can send straight away.
 * Google's Nearby Connections does the radio work: it finds phones over Bluetooth, encrypts the
 * link and moves it to direct Wi-Fi. Every callback arrives on the main thread.
 */
class NearbyLink(
    context: Context,
    private val prefs: Prefs,
    private val storage: Storage,
    private val scope: CoroutineScope,
    private val events: Events,
) {
    interface Events {
        fun onLink(state: LinkState)
        fun onBump()
        fun onProgress(progress: Progress)
        fun onReceived(file: Received)
    }

    private data class Peer(val id: String, val name: String)

    private inner class Active(val peer: Peer, var endpoint: String) {
        var code = ""
        var token = ByteArray(0)
        var codeConfirmed = false
        var askingCode = false
        var fast = false
        var session: Session? = null
        val early = ArrayList<ByteArray>()
        val incoming = HashMap<Long, Payload>()
        val outgoing = HashMap<Long, Pair<Payload, ParcelFileDescriptor>>()
    }

    private val resolver = context.contentResolver
    private val client = Nearby.getConnectionsClient(context)
    private val found = HashMap<String, Peer>()
    private val declined = HashSet<String>()
    private var active: Active? = null
    private var running = false
    private var round = 0

    var pairing = false
        private set
    val session get() = active?.session
    val busy get() = session?.busy == true

    fun start() {
        if (running) return
        running = true
        pairing = !prefs.hasPeers
        search()
    }

    fun stop() {
        if (!running) return
        running = false
        round++
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        clear()
        found.clear()
        events.onLink(LinkState.Off)
    }

    /** Lets a phone that isn't paired yet connect. */
    fun pairNew() {
        stop()
        declined.clear()
        running = true
        pairing = true
        search()
    }

    private fun search() {
        if (!running || active != null) return
        val mine = ++round
        found.clear()
        events.onLink(LinkState.Searching)
        client.stopAdvertising()
        client.stopDiscovery()
        val failed = { e: Exception ->
            val code = (e as? ApiException)?.statusCode
            val already = code == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING ||
                code == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING
            if (!already && mine == round && active == null) {
                Log.w(TAG, "search failed", e)
                val why = code?.let(ConnectionsStatusCodes::getStatusCodeString) ?: e.message
                events.onLink(LinkState.Problem("Can't search for phones ($why). Trying again."))
                later(5_000) { if (mine == round) search() }
            }
        }
        client.startAdvertising(
            myEndpointName(), SERVICE, lifecycle,
            AdvertisingOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build(),
        ).addOnFailureListener(failed)
        client.startDiscovery(
            SERVICE, discovery,
            DiscoveryOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build(),
        ).addOnFailureListener(failed)
    }

    private fun wanted(peer: Peer) =
        peer.id !in declined && (pairing || prefs.secret(peer.id) != null)

    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            val peer = parse(info.endpointName) ?: return
            found[endpointId] = peer
            // Both phones look for each other. One of them asks first, so the requests don't collide;
            // the other steps in only if nothing has happened.
            later(if (prefs.myId < peer.id) 0 else 5_000) { request(endpointId) }
        }

        override fun onEndpointLost(endpointId: String) {
            found.remove(endpointId)
        }
    }

    private fun request(endpointId: String) {
        val peer = found[endpointId] ?: return
        if (!running || active != null || !wanted(peer)) return
        val a = Active(peer, endpointId)
        active = a
        events.onLink(LinkState.Connecting(peer.name))
        client.requestConnection(myEndpointName(), endpointId, lifecycle).addOnFailureListener { e ->
            Log.w(TAG, "request failed", e)
            // The other phone's own request may have got through in the meantime.
            if (active === a && a.token.isEmpty()) {
                active = null
                events.onLink(LinkState.Searching)
                later(Random.nextLong(800, 2_500)) { if (endpointId in found) request(endpointId) else search() }
            }
        }
        giveUpAfter(a)
    }

    private fun giveUpAfter(a: Active) = later(25_000) {
        if (active === a && a.session == null && !a.askingCode) {
            client.disconnectFromEndpoint(a.endpoint)
            clear()
            search()
        }
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            val peer = parse(info.endpointName)
            val current = active
            if (!running || peer == null || !wanted(peer) || (current != null && current.peer.id != peer.id) ||
                current?.session != null
            ) {
                client.rejectConnection(endpointId)
                return
            }
            val a = current ?: Active(peer, endpointId).also { active = it; giveUpAfter(it) }
            a.endpoint = endpointId
            a.code = info.authenticationDigits
            a.token = info.rawAuthenticationToken
            if (prefs.secret(peer.id) != null) {
                events.onLink(LinkState.Connecting(peer.name))
                client.acceptConnection(endpointId, payloads)
            } else {
                a.askingCode = true
                events.onLink(LinkState.Code(peer.name, a.code, waiting = false))
            }
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            val a = active?.takeIf { it.endpoint == endpointId } ?: return
            if (!result.status.isSuccess) {
                Log.w(TAG, "not connected: ${result.status}")
                clear()
                later(Random.nextLong(800, 2_500)) { search() }
                return
            }
            // Searching while connected slows the transfer down.
            client.stopDiscovery()
            client.stopAdvertising()
            val s = Session(
                prefs.myId, a.peer.id, a.token, prefs.secret(a.peer.id), a.codeConfirmed,
                transport(a), SystemClock::elapsedRealtime, listener(a),
            )
            a.session = s
            s.start()
            a.early.forEach(s::onMessage)
            a.early.clear()
        }

        override fun onDisconnected(endpointId: String) {
            if (active?.endpoint != endpointId) return
            clear()
            later(500) { search() }
        }

        override fun onBandwidthChanged(endpointId: String, info: BandwidthInfo) {
            val a = active?.takeIf { it.endpoint == endpointId } ?: return
            a.fast = info.quality == BandwidthInfo.Quality.HIGH
            if (a.session?.trust == Trust.TRUSTED) {
                events.onLink(LinkState.Ready(a.peer.name, a.fast))
                if (!busy) a.session?.syncClocks()
            }
        }
    }

    fun answerCode(same: Boolean) {
        val a = active ?: return
        val s = a.session
        if (!same) {
            declined += a.peer.id
            if (s == null) client.rejectConnection(a.endpoint) else client.disconnectFromEndpoint(a.endpoint)
            clear()
            search()
            return
        }
        if (s != null) {
            s.confirmCode()
        } else {
            a.codeConfirmed = true
            events.onLink(LinkState.Code(a.peer.name, a.code, waiting = true))
            client.acceptConnection(a.endpoint, payloads)
        }
    }

    private fun listener(a: Active) = object : Session.Listener {
        override fun onTrust(trust: Trust) {
            if (active !== a) return
            events.onLink(
                when (trust) {
                    Trust.CHECKING -> LinkState.Connecting(a.peer.name)
                    Trust.NEEDS_CODE -> LinkState.Code(a.peer.name, a.code, waiting = false)
                    Trust.WAITING_FOR_PEER -> LinkState.Code(a.peer.name, a.code, waiting = true)
                    Trust.TRUSTED -> LinkState.Ready(a.peer.name, a.fast)
                },
            )
        }

        override fun onPaired(peerId: String, secret: ByteArray) {
            prefs.remember(peerId, secret)
            pairing = false
        }

        override fun onBump() = events.onBump()
        override fun onProgress(progress: Progress) = events.onProgress(progress)
    }

    private fun transport(a: Active) = object : Transport {
        override fun send(bytes: ByteArray) {
            client.sendPayload(a.endpoint, Payload.fromBytes(bytes))
        }

        override fun prepare(file: OutFile): Long? = runCatching {
            val fd = when (val ref = file.ref) {
                is Uri -> resolver.openFileDescriptor(ref, "r")!!
                is File -> ParcelFileDescriptor.open(ref, ParcelFileDescriptor.MODE_READ_ONLY)
                else -> error("unknown file")
            }
            val payload = Payload.fromFile(fd)
            a.outgoing[payload.id] = payload to fd
            payload.id
        }.onFailure { Log.w(TAG, "can't open file", it) }.getOrNull()

        override fun start(id: Long) {
            val (payload, _) = a.outgoing[id] ?: return
            client.sendPayload(a.endpoint, payload).addOnFailureListener { sent(a, id, false) }
        }

        override fun cancel(id: Long) {
            client.cancelPayload(id)
        }

        override fun save(id: Long, meta: Msg.Meta, done: (Boolean) -> Unit) {
            val uri = a.incoming.remove(id)?.asFile()?.asUri() ?: return done(false)
            scope.launch {
                val saved = withContext(Dispatchers.IO) { storage.save(uri, meta) }
                saved?.let(events::onReceived)
                done(saved != null)
            }
        }

        override fun discard(id: Long) {
            val uri = a.incoming.remove(id)?.asFile()?.asUri() ?: return
            scope.launch(Dispatchers.IO) { storage.discard(uri) }
        }
    }

    private fun sent(a: Active, id: Long, ok: Boolean) {
        val (_, fd) = a.outgoing.remove(id) ?: return
        runCatching { fd.close() }
        a.session?.onSent(id, ok)
    }

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            val a = active?.takeIf { it.endpoint == endpointId } ?: return
            val s = a.session
            when (payload.type) {
                Payload.Type.BYTES -> {
                    val bytes = payload.asBytes() ?: return
                    if (s != null) s.onMessage(bytes) else a.early += bytes
                }
                Payload.Type.FILE ->
                    if (s == null) client.cancelPayload(payload.id)
                    else if (s.onIncomingFile(payload.id)) a.incoming[payload.id] = payload
                else -> client.cancelPayload(payload.id)
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            val a = active?.takeIf { it.endpoint == endpointId } ?: return
            val s = a.session ?: return
            val id = update.payloadId
            val out = id in a.outgoing
            if (!out && id !in a.incoming) return
            when (update.status) {
                PayloadTransferUpdate.Status.IN_PROGRESS ->
                    if (out) s.onSentBytes(id, update.bytesTransferred) else s.onReceivedBytes(id, update.bytesTransferred)
                PayloadTransferUpdate.Status.SUCCESS -> {
                    if (out) s.onSentBytes(id, update.bytesTransferred) else s.onReceivedBytes(id, update.bytesTransferred)
                    if (out) sent(a, id, true) else s.onArrived(id, true)
                }
                else -> if (out) sent(a, id, false) else s.onArrived(id, false)
            }
        }
    }

    private fun clear() {
        val a = active ?: return
        active = null
        a.session?.onLost()
        a.outgoing.values.forEach { (_, fd) -> runCatching { fd.close() } }
        a.outgoing.clear()
    }

    private fun myEndpointName() = "${prefs.myId}|${prefs.myName}"

    private fun parse(name: String): Peer? {
        val id = name.substringBefore('|', "")
        if (!id.matches(Regex("[0-9a-f]{16}")) || id == prefs.myId) return null
        return Peer(id, name.substringAfter('|').take(40).ifBlank { "Other phone" })
    }

    private fun later(ms: Long, block: () -> Unit) {
        scope.launch {
            delay(ms)
            if (running) block()
        }
    }

    private companion object {
        const val TAG = "Filex"
        const val SERVICE = "app.filex.link.v1"
    }
}

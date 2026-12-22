package app.filex.core

import java.security.SecureRandom

/** A file waiting to be sent. [ref] is whatever the transport needs to open it. */
data class OutFile(val ref: Any, val name: String, val mime: String, val size: Long)

/** What a session needs from the radio link. All calls and callbacks happen on one thread. */
interface Transport {
    fun send(bytes: ByteArray)

    /** Opens the file and gives it an id, or returns null when it can't be read. */
    fun prepare(file: OutFile): Long?
    fun start(id: Long)
    fun cancel(id: Long)

    /** Stores a file that has fully arrived, then calls [done]. */
    fun save(id: Long, meta: Msg.Meta, done: (Boolean) -> Unit)
    fun discard(id: Long)
}

enum class Trust { CHECKING, NEEDS_CODE, WAITING_FOR_PEER, TRUSTED }

data class Progress(
    val sending: Boolean,
    val count: Int,
    val totalBytes: Long,
    val doneFiles: Int = 0,
    val failedFiles: Int = 0,
    val doneBytes: Long = 0,
) {
    val finished get() = doneFiles + failedFiles >= count
}

/** One connection between two phones, from checking who it is through to the last file. */
class Session(
    private val myId: String,
    private val peerId: String,
    private val token: ByteArray,
    private val secret: ByteArray?,
    /** True when the person already compared the codes, before the connection opened. */
    private var codeConfirmed: Boolean,
    private val transport: Transport,
    private val now: () -> Long,
    private val listener: Listener,
) {
    interface Listener {
        fun onTrust(trust: Trust)
        fun onPaired(peerId: String, secret: ByteArray)
        /** Both phones felt the same bump. */
        fun onBump()
        fun onProgress(progress: Progress)
    }

    var trust = Trust.CHECKING
        private set
    private val matcher = BumpMatcher()

    private var myNonce: String? = null
    private var peerNonce: String? = null
    private var pingsLeft = 0

    private class Outgoing(val files: List<OutFile>) {
        var next = 0
        val sentBytes = HashMap<Long, Long>()
        val waiting = HashSet<Long>()
        var saved = 0
        var failed = 0
    }

    private var outgoing: Outgoing? = null
    private var incoming: Progress? = null
    private val metas = HashMap<Long, Msg.Meta>()
    private val arrived = HashSet<Long>()
    private val incomingBytes = HashMap<Long, Long>()

    val sending get() = outgoing != null
    val busy get() = outgoing != null || incoming?.finished == false

    fun start() {
        tx(Msg.Hello(secret?.let { Protocol.mac(it, myId, peerId, token) }))
        if (secret == null) {
            if (codeConfirmed) confirmCode() else setTrust(Trust.NEEDS_CODE)
        }
    }

    /** The person says that both phones show the same code. */
    fun confirmCode() {
        if (trust == Trust.TRUSTED || myNonce != null) return
        codeConfirmed = true
        val nonce = Protocol.hex(ByteArray(32).also { SecureRandom().nextBytes(it) })
        myNonce = nonce
        tx(Msg.Pair(nonce))
        setTrust(Trust.WAITING_FOR_PEER)
        finishPairing()
    }

    private fun finishPairing() {
        val mine = myNonce ?: return
        val theirs = peerNonce ?: return
        listener.onPaired(peerId, Protocol.secret(mine, theirs, token))
        becomeTrusted()
    }

    private fun becomeTrusted() {
        setTrust(Trust.TRUSTED)
        syncClocks()
    }

    private fun setTrust(t: Trust) {
        if (trust == t) return
        trust = t
        listener.onTrust(t)
    }

    fun syncClocks() {
        if (trust != Trust.TRUSTED || pingsLeft > 0) return
        matcher.startSync()
        pingsLeft = PINGS
        tx(Msg.Ping(now()))
    }

    fun onLocalBump(at: Long) {
        if (trust != Trust.TRUSTED) return
        tx(Msg.Bump(at))
        if (matcher.onLocal(at, now())) listener.onBump()
    }

    fun onMessage(bytes: ByteArray) {
        val msg = Protocol.decode(bytes) ?: return
        when (msg) {
            is Msg.Hello -> {
                if (secret == null || trust == Trust.TRUSTED) return
                val ok = msg.mac != null &&
                    Protocol.same(msg.mac, Protocol.mac(secret, peerId, myId, token))
                // A phone that has forgotten us, or isn't who it says, has to pair again.
                if (ok) becomeTrusted() else if (myNonce == null) setTrust(Trust.NEEDS_CODE)
            }
            is Msg.Pair -> {
                if (trust == Trust.TRUSTED || peerNonce != null) return
                peerNonce = msg.nonce
                finishPairing()
            }
            else -> if (trust == Trust.TRUSTED) onTrusted(msg)
        }
    }

    private fun onTrusted(msg: Msg) {
        when (msg) {
            is Msg.Ping -> tx(Msg.Pong(msg.sentAt, now()))
            is Msg.Pong -> {
                matcher.onPong(msg.sentAt, msg.at, now())
                if (pingsLeft > 0 && --pingsLeft > 0) tx(Msg.Ping(now()))
            }
            is Msg.Bump -> if (matcher.onRemote(msg.at, now())) listener.onBump()
            is Msg.Offer -> {
                if (msg.count <= 0) return
                incomingBytes.clear()
                incoming = Progress(false, msg.count, msg.bytes).also(listener::onProgress)
            }
            is Msg.Meta -> {
                metas[msg.id] = msg
                saveIfReady(msg.id)
            }
            is Msg.Saved -> {
                val o = outgoing ?: return
                if (!o.waiting.remove(msg.id)) return
                if (msg.ok) o.saved++ else o.failed++
                reportSending()
            }
            else -> Unit
        }
    }

    // --- Sending ---------------------------------------------------------------------------

    fun send(files: List<OutFile>): Boolean {
        if (trust != Trust.TRUSTED || outgoing != null || files.isEmpty()) return false
        outgoing = Outgoing(files)
        tx(Msg.Offer(files.size, files.sumOf { it.size.coerceAtLeast(0) }))
        reportSending()
        sendNext()
        return true
    }

    private fun sendNext() {
        val o = outgoing ?: return
        while (o.next < o.files.size) {
            val f = o.files[o.next++]
            val id = transport.prepare(f)
            if (id == null) {
                o.failed++
                // The other phone is counting files, so tell it that this one won't come.
                tx(Msg.Meta(SKIPPED, f.name, f.mime, f.size))
                reportSending()
                continue
            }
            o.waiting += id
            tx(Msg.Meta(id, Protocol.safeName(f.name), f.mime, f.size))
            transport.start(id)
            return
        }
    }

    /** The file has left this phone, or couldn't. It counts as sent once the other phone stored it. */
    fun onSent(id: Long, ok: Boolean) {
        val o = outgoing ?: return
        if (!ok && o.waiting.remove(id)) {
            o.failed++
            reportSending()
        }
        sendNext()
    }

    fun onSentBytes(id: Long, bytes: Long) {
        val o = outgoing ?: return
        o.sentBytes[id] = bytes
        reportSending()
    }

    private fun reportSending() {
        val o = outgoing ?: return
        val p = Progress(
            true, o.files.size, o.files.sumOf { it.size.coerceAtLeast(0) },
            o.saved, o.failed, o.sentBytes.values.sum(),
        )
        if (p.finished) outgoing = null
        listener.onProgress(p)
    }

    // --- Receiving -------------------------------------------------------------------------

    /** Returns false when the file isn't welcome, because the phone hasn't proved who it is. */
    fun onIncomingFile(id: Long): Boolean {
        if (trust == Trust.TRUSTED) return true
        transport.cancel(id)
        return false
    }

    fun onReceivedBytes(id: Long, bytes: Long) {
        incomingBytes[id] = bytes
        reportReceiving()
    }

    fun onArrived(id: Long, ok: Boolean) {
        if (trust != Trust.TRUSTED) return transport.discard(id)
        if (!ok) {
            metas.remove(id)
            transport.discard(id)
            return received(false)
        }
        arrived += id
        saveIfReady(id)
    }

    private fun saveIfReady(id: Long) {
        if (id == SKIPPED) {
            metas.remove(id)
            return received(false)
        }
        // The details and the file travel separately, so either can come first.
        if (id !in arrived) return
        val meta = metas.remove(id) ?: return
        arrived -= id
        transport.save(id, meta.copy(name = Protocol.safeName(meta.name))) { ok ->
            tx(Msg.Saved(id, ok))
            received(ok)
        }
    }

    private fun received(ok: Boolean) {
        val p = incoming ?: return
        incoming = if (ok) p.copy(doneFiles = p.doneFiles + 1) else p.copy(failedFiles = p.failedFiles + 1)
        reportReceiving()
    }

    private fun reportReceiving() {
        val p = (incoming ?: return).copy(doneBytes = incomingBytes.values.sum())
        incoming = p
        listener.onProgress(p)
    }

    /** The link dropped. Reports any unfinished files as failed. */
    fun onLost() {
        outgoing?.let { o ->
            o.failed = o.files.size - o.saved
            reportSending()
        }
        incoming?.takeIf { !it.finished }?.let {
            incoming = it.copy(failedFiles = it.count - it.doneFiles)
            reportReceiving()
        }
        arrived.forEach(transport::discard)
        arrived.clear()
        metas.clear()
    }

    private fun tx(msg: Msg) = transport.send(Protocol.encode(msg))

    private companion object {
        const val PINGS = 8
        const val SKIPPED = -1L
    }
}

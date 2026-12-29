package app.filex.core

import java.nio.ByteBuffer
import java.security.SecureRandom

/** A file waiting to be sent. [ref] is whatever the transport needs to open it. */
data class OutFile(
    val ref: Any,
    val name: String,
    val mime: String,
    val size: Long,
    /** The folder that it goes in, like "Holocene/Disc 1", or nothing for a file on its own. */
    val dir: String = "",
    /** Whether that folder is music. */
    val album: Boolean = false,
    /** Marks this one sending of the file, so that it doesn't arrive twice when a connection drops at a bad moment. */
    val tag: Long = 0,
    /** Where the other device should put it, if that's one of the places that it offers. */
    val place: String = "",
)

/** Marks files that haven't been sent before. */
fun OutFile.marked() = if (tag != 0L) this else copy(tag = ByteBuffer.wrap(Handshake.random(8)).long or 1)

internal fun OutFile.meta(id: Long, time: Long = 0) = Msg.Meta(id, Protocol.safeName(name), mime, size, dir, album, time, tag, place)

/** Files that someone far away would like to send. [again] is when the same question came before, on a connection that dropped. */
data class Ask(val count: Int, val bytes: Long, val again: Boolean = false)

/** What a session needs from the link below it. All calls and callbacks happen on one thread. */
interface Transport {
    fun send(bytes: ByteArray)

    /** Whether [sendFile] also says what the file is, because it has another look at it just before it goes. */
    val describes: Boolean get() = false

    /** Sends a file in the background, then reports to [Session.onSent]. */
    fun sendFile(id: Long, file: OutFile)
    fun stopSending()
    fun stopReceiving()

    /** Stores a file that has fully arrived, then calls [done]. */
    fun save(id: Long, meta: Msg.Meta, done: (Boolean) -> Unit)
    fun discard(id: Long)

    /** Whether the person has to agree before [parcel] is taken in. */
    fun asks(parcel: String) = false
    /** Whether this is the rest of something that was taken before. */
    fun knows(parcel: String) = false
    fun agreed(parcel: String) = Unit
    /** Whether the file with this [OutFile.tag] has been saved before. */
    fun had(tag: Long) = false

    /** Whether to find out first which files the other device has already, because the person there wants that. */
    val checks get() = false
    /** Finds that out, and gives their places in [files]. Null when the other person has to agree first. */
    fun check(files: List<OutFile>, parcel: String, done: (Set<Int>?) -> Unit) = done(emptySet())
    fun stopChecking() = Unit

    /** False while something else is going on, so that a batch that may go waits its turn. */
    fun clear() = true

    /** Free space on this phone, in bytes, or [BUSY] when nothing can be taken in just now. */
    fun room(): Long

    companion object {
        const val BUSY = -1L
    }
}

enum class Trust { CHECKING, NEEDS_CODE, WAITING_FOR_PEER, TRUSTED }

enum class Outcome { RUNNING, DONE, CANCELLED, NO_ROOM, BUSY, LOST }

data class Progress(
    val sending: Boolean,
    val count: Int,
    val totalBytes: Long,
    val doneFiles: Int = 0,
    val failedFiles: Int = 0,
    val doneBytes: Long = 0,
    val outcome: Outcome = Outcome.RUNNING,
    /** With [Outcome.NO_ROOM], the space that the receiving phone would need. */
    val needed: Long = 0,
    /** The rest of something that was cut short before. */
    val again: Boolean = false,
    /** How many of the [failedFiles] couldn't be read on this side. */
    val unread: Int = 0,
    /** The same by where they go, and which of those the file goes to that's on its way right now. */
    val parts: List<Part> = emptyList(),
    val now: Int = -1,
    /** How many more there are that the other device had already, and whether that's still being found out. */
    val already: Int = 0,
    val checking: Boolean = false,
) {
    val finished get() = outcome != Outcome.RUNNING
    val share get() = if (totalBytes > 0) (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

/**
 * What goes to the same folder. [place] is the one that the sender picked, and [kind] what the files are, as some
 * devices go by that. [files] and [bytes] are 0 while that isn't known.
 */
data class Part(val place: String, val kind: String, val files: Int = 0, val bytes: Long = 0, val doneFiles: Int = 0, val doneBytes: Long = 0) {
    companion object {
        /** Goes by the same things that decide where a phone saves something. */
        fun kind(mime: String, dir: String, album: Boolean) =
            if (dir.isNotEmpty()) (if (album) "audio" else "folder") else mime.substringBefore('/').takeIf { it == "image" || it == "video" || it == "audio" }.orEmpty()
    }
}

/** Keeps count of how far each [Part] is. */
private class Tally(plan: List<Part>) {
    val parts = ArrayList(plan)
    private val whose = HashMap<Long, Int>()
    private val bytes = HashMap<Long, Long>()
    private val done = HashSet<Long>()
    /** Of all files together. */
    var total = 0L
        private set
    var now = -1
        private set

    /** File [id] is one of those. */
    fun file(id: Long, place: String, kind: String) {
        if (id in whose) return
        val i = parts.indexOfFirst { it.place == place && it.kind == kind }.takeIf { it >= 0 } ?: parts.size.also { parts += Part(place, kind) }
        whose[id] = i
        bytes.remove(id)?.let { total -= it; got(id, it) }
    }

    fun got(id: Long, all: Long) {
        val before = bytes.put(id, all) ?: 0
        total += all - before
        val i = whose[id] ?: return
        now = i
        parts[i] = parts[i].let { it.copy(doneBytes = it.doneBytes + all - before) }
    }

    fun done(id: Long) {
        val i = whose[id] ?: return
        if (done.add(id)) parts[i] = parts[i].let { it.copy(doneFiles = it.doneFiles + 1) }
    }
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
        /** Sending is over. [unsent] are the files that the other phone didn't store. */
        fun onUnsent(unsent: List<OutFile>)
        /** The other person would like to send something, or null when they don't any more. */
        fun onAsked(ask: Ask?) = Unit
        /** The other phone runs a version of Filex that this one can't work with. */
        fun onOutdated()
    }

    var trust = Trust.CHECKING
        private set
    private val matcher = BumpMatcher()

    private var myNonce: String? = null
    private var peerNonce: String? = null
    private var pingsLeft = 0

    /** Files are numbered in the order they go, so a number shows which batch it belongs to. */
    private class Outgoing(val first: Long, val files: List<OutFile>, val parcel: String, val already: Int = 0, val checked: Boolean = true) {
        /** Whether the other phone has said yes, and whether files are on their way. */
        var agreed = false
        var going = parcel.isEmpty()
        val ids = first until first + files.size
        val total = files.sumOf { it.size.coerceAtLeast(0) }
        var next = 0
        fun sent(id: Long, bytes: Long) = tally.got(id, bytes)
        val saved = HashSet<Long>()
        val failed = HashSet<Long>()
        /** What couldn't be read here. */
        val unread = HashSet<Long>()
        val plan = files.groupBy { it.place to Part.kind(it.mime, it.dir, it.album) }.map { (to, all) -> Part(to.first, to.second, all.size, all.sumOf { it.size.coerceAtLeast(0) }) }
        val tally = Tally(plan).apply { files.forEachIndexed { i, f -> file(first + i, f.place, Part.kind(f.mime, f.dir, f.album)) } }
    }

    private class Incoming(val first: Long, var progress: Progress, plan: List<Part>) {
        val tally = Tally(plan)
        val ids = first until first + progress.count
        val metas = HashMap<Long, Msg.Meta>()
        val arrived = HashSet<Long>()
        val settled = HashSet<Long>()
    }

    /** Files that may be there already. [shown] is whether that's what this device is busy with. */
    private class Checking(val files: List<OutFile>, val shown: Boolean)

    private var checking: Checking? = null
    private var outgoing: Outgoing? = null
    private var incoming: Incoming? = null
    private var lastId = 0L
    private var asked: Msg.Offer? = null

    val sending get() = outgoing?.going == true || checking?.shown == true
    /** What the other phone doesn't have yet of what's being sent. */
    val unsent get() = outgoing?.let { o -> o.files.filterIndexed { i, _ -> o.first + i !in o.saved } } ?: checking?.files
    val busy get() = sending || incoming?.progress?.finished == false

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
                if (msg.version != Protocol.VERSION) return listener.onOutdated()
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
            is Msg.Offer -> onOffer(msg)
            is Msg.Meta -> {
                val i = accepting(msg.id) ?: return
                i.tally.file(msg.id, msg.place, Part.kind(msg.mime, msg.dir, msg.album))
                if (msg.tag != 0L && transport.had(msg.tag)) return onKnown(msg.id, msg.size.coerceAtLeast(0))
                i.metas[msg.id] = msg
                saveIfReady(i, msg.id)
            }
            is Msg.Accept -> outgoing?.takeIf { it.first == msg.first && it.next == 0 }?.let {
                it.agreed = true
                if (it.checked) go() else {
                    // Now that the other person has said yes, their device says what's there already.
                    outgoing = null
                    check(it.files, it.parcel, transport.clear(), it)
                }
            }
            is Msg.Refuse -> outgoing?.takeIf { it.first == msg.first }?.let { endSending(it, if (msg.needed < 0) Outcome.BUSY else Outcome.NO_ROOM, msg.needed) }
            is Msg.Saved -> {
                val o = outgoing?.takeIf { msg.id in it.ids && msg.id !in it.failed } ?: return
                if (msg.ok) {
                    o.saved += msg.id
                    // From far away, this can come before the last parts have been confirmed.
                    o.files[(msg.id - o.first).toInt()].size.takeIf { it >= 0 }?.let { o.sent(msg.id, it) }
                    o.tally.done(msg.id)
                } else {
                    o.failed += msg.id
                }
                reportSending(o)
            }
            is Msg.Cancel -> if (msg.bySender) {
                if (asked?.first == msg.first) {
                    asked = null
                    listener.onAsked(null)
                }
                incoming?.takeIf { it.first == msg.first }?.let { endReceiving(it, Outcome.CANCELLED) }
            } else {
                outgoing?.takeIf { it.first == msg.first }?.let { endSending(it, Outcome.CANCELLED) }
            }
            else -> Unit
        }
    }

    // --- Sending ---------------------------------------------------------------------------

    /** With a [parcel], the other person is asked first. Until they agree, this phone is free for other things. */
    fun send(files: List<OutFile>, parcel: String = ""): Boolean {
        if (trust != Trust.TRUSTED || busy || outgoing != null || checking != null || files.isEmpty()) return false
        val marked = files.map(OutFile::marked)
        if (transport.checks) check(marked, parcel, parcel.isEmpty()) else offer(Outgoing(lastId + 1, marked, parcel))
        return true
    }

    private fun offer(o: Outgoing) {
        lastId = maxOf(lastId, o.ids.last)
        outgoing = o
        tx(Msg.Offer(o.first, o.files.size, o.total, o.files.maxOfOrNull { it.size }?.coerceAtLeast(0) ?: 0, o.parcel, o.plan, o.already))
        if (o.files.isEmpty()) endSending(o, Outcome.DONE) else if (o.going) reportSending(o)
    }

    /** Leaves out what's there already. [asked] is the question that the other person said yes to, if there was one. */
    private fun check(files: List<OutFile>, parcel: String, shown: Boolean, asked: Outgoing? = null) {
        val c = Checking(files, shown)
        checking = c
        if (shown) listener.onProgress(Progress(true, files.size, files.sumOf { it.size.coerceAtLeast(0) }, checking = true))
        transport.check(files, parcel) { there ->
            if (checking !== c) return@check
            checking = null
            if (asked != null && there.isNullOrEmpty()) {
                outgoing = asked
                return@check go()
            }
            offer(Outgoing(lastId + 1, files.filterIndexed { i, _ -> there == null || i !in there }, parcel, there?.size ?: 0, checked = there != null))
        }
    }

    /** Starts what the other phone agreed to, unless this one is busy. Then it's called again later. */
    fun go() {
        val o = outgoing?.takeIf { it.agreed && it.next == 0 } ?: return
        if (!o.going && !transport.clear()) return
        o.going = true
        reportSending(o)
        sendNext()
    }

    private fun sendNext() {
        val o = outgoing ?: return
        val f = o.files.getOrNull(o.next) ?: return
        val id = o.first + o.next++
        if (!transport.describes) tx(f.meta(id))
        transport.sendFile(id, f)
    }

    /** A file couldn't be read. Comes before the other device hears about it, whose answer can be the end of all this. */
    fun onUnread(id: Long) {
        outgoing?.takeIf { id in it.ids && id !in it.saved && id !in it.failed }?.let { it.unread += id }
    }

    /** The file has left this phone, or couldn't. It counts as sent once the other phone stored it. */
    fun onSent(id: Long, ok: Boolean) {
        val o = outgoing?.takeIf { id in it.ids } ?: return
        if (!ok && id !in o.saved && o.failed.add(id)) {
            o.unread += id
            reportSending(o)
        }
        if (outgoing === o) sendNext()
    }

    fun onSentBytes(id: Long, bytes: Long) {
        val o = outgoing?.takeIf { id in it.ids && id !in it.saved } ?: return
        o.sent(id, bytes)
        reportSending(o)
    }

    private fun Outgoing.progress(outcome: Outcome = Outcome.RUNNING, needed: Long = 0) =
        Progress(true, files.size, total, saved.size, failed.size, tally.total, outcome, needed, unread = unread.size, parts = tally.parts.toList(), now = tally.now, already = already)

    private fun reportSending(o: Outgoing) {
        if (o.saved.size + o.failed.size >= o.files.size) endSending(o, Outcome.DONE) else listener.onProgress(o.progress())
    }

    private fun endSending(o: Outgoing, outcome: Outcome, needed: Long = 0) {
        outgoing = null
        if (outcome != Outcome.DONE) transport.stopSending()
        listener.onUnsent(o.files.filterIndexed { i, _ -> o.first + i !in o.saved })
        listener.onProgress(o.progress(outcome, needed))
    }

    /** Stops whatever is going on, on both phones. Files that already arrived stay. */
    fun cancel() {
        checking?.let { endChecking(it, Outcome.CANCELLED) }
        outgoing?.let {
            tx(Msg.Cancel(it.first, true))
            endSending(it, Outcome.CANCELLED)
        }
        incoming?.takeIf { !it.progress.finished }?.let {
            tx(Msg.Cancel(it.first, false))
            endReceiving(it, Outcome.CANCELLED)
        }
    }

    private fun endChecking(c: Checking, outcome: Outcome) {
        checking = null
        transport.stopChecking()
        listener.onUnsent(c.files)
        listener.onProgress(Progress(true, c.files.size, c.files.sumOf { it.size.coerceAtLeast(0) }, outcome = outcome))
    }

    // --- Receiving -------------------------------------------------------------------------

    private fun onOffer(o: Msg.Offer) {
        if (o.count !in (if (o.already > 0) 0 else 1)..MOST_FILES_AT_ONCE || o.bytes < 0 || o.largest < 0) return
        if (!transport.asks(o.parcel)) return take(o)
        asked = o
        listener.onAsked(Ask(o.count, o.bytes))
    }

    /** What the person said to files from far away. */
    fun answer(yes: Boolean) {
        val o = asked ?: return
        asked = null
        listener.onAsked(null)
        if (yes) take(o) else tx(Msg.Cancel(o.first, false))
    }

    private fun take(o: Msg.Offer) {
        val again = transport.knows(o.parcel)
        val room = transport.room()
        if (room == Transport.BUSY) return tx(Msg.Refuse(o.first, Transport.BUSY))
        transport.agreed(o.parcel)
        val i = Incoming(o.first, Progress(false, o.count, o.bytes, again = again, parts = o.parts, already = o.already), o.parts)
        incoming = i
        if (o.count == 0) {
            i.progress = i.progress.copy(outcome = Outcome.DONE)
            return listener.onProgress(i.progress)
        }
        // Each file is held while it arrives and then moved, so the biggest one briefly exists twice.
        val needed = o.bytes + o.largest + SPARE
        if (room < needed) {
            tx(Msg.Refuse(o.first, needed))
            i.progress = i.progress.copy(outcome = Outcome.NO_ROOM, needed = needed)
        } else {
            tx(Msg.Accept(o.first))
        }
        listener.onProgress(i.progress)
    }

    /** The batch that wants this file, unless it was cancelled or the file is already dealt with. */
    private fun accepting(id: Long) =
        incoming?.takeIf { trust == Trust.TRUSTED && !it.progress.finished && id in it.ids && id !in it.settled }

    fun onReceivedBytes(id: Long, bytes: Long) {
        val i = accepting(id) ?: return
        i.tally.got(id, bytes)
        report(i)
    }

    fun onArrived(id: Long, ok: Boolean) {
        val i = accepting(id) ?: return transport.discard(id)
        if (!ok) {
            transport.discard(id)
            tx(Msg.Saved(id, false))
            settle(i, id, false)
            return
        }
        i.arrived += id
        saveIfReady(i, id)
    }

    /** The other phone found out that this file was already saved, just before the connection dropped. */
    fun onKnown(id: Long, bytes: Long) {
        val i = accepting(id) ?: return
        i.tally.got(id, bytes)
        i.metas -= id
        tx(Msg.Saved(id, true))
        settle(i, id, true)
    }

    private fun saveIfReady(i: Incoming, id: Long) {
        // The details and the file travel separately, so either can come first.
        if (id !in i.arrived) return
        val meta = i.metas.remove(id) ?: return
        i.arrived -= id
        transport.save(id, meta.copy(name = Protocol.safeName(meta.name), dir = Protocol.safePath(meta.dir))) { ok ->
            if (accepting(id) === i) {
                tx(Msg.Saved(id, ok))
                settle(i, id, ok)
            }
        }
    }

    private fun settle(i: Incoming, id: Long, ok: Boolean) {
        i.settled += id
        if (ok) i.tally.done(id)
        val p = i.progress
        i.progress = if (ok) p.copy(doneFiles = p.doneFiles + 1) else p.copy(failedFiles = p.failedFiles + 1)
        report(i)
    }

    private fun report(i: Incoming) {
        val p = i.progress
        val done = p.doneFiles + p.failedFiles >= p.count
        i.progress = p.copy(doneBytes = i.tally.total, parts = i.tally.parts.toList(), now = i.tally.now, outcome = if (done) Outcome.DONE else p.outcome)
        listener.onProgress(i.progress)
    }

    private fun endReceiving(i: Incoming, outcome: Outcome) {
        if (i.progress.finished) return
        i.progress = i.progress.copy(outcome = outcome)
        transport.stopReceiving()
        i.arrived.forEach(transport::discard)
        i.arrived.clear()
        i.metas.clear()
        listener.onProgress(i.progress)
    }

    /** The link dropped. */
    fun onLost() {
        if (asked != null) listener.onAsked(null)
        asked = null
        checking?.let { endChecking(it, Outcome.LOST) }
        outgoing?.let { endSending(it, Outcome.LOST) }
        incoming?.let { endReceiving(it, Outcome.LOST) }
    }

    private fun tx(msg: Msg) = transport.send(Protocol.encode(msg))

    private companion object {
        const val PINGS = 8
        const val SPARE = 50_000_000L
    }
}

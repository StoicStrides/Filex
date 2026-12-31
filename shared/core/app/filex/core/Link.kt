package app.filex.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

sealed interface LinkState {
    data object Off : LinkState
    data object Searching : LinkState
    data object Connecting : LinkState
    /** [waiting] means that this phone said yes and the other hasn't yet. */
    data class Code(val code: String, val waiting: Boolean) : LinkState
    /** [joining] means that the fast connection is still being made. */
    data class Ready(val name: String, val fast: Boolean, val joining: Boolean = false) : LinkState
    data class Problem(val text: String) : LinkState
    /** The other phone has a different version of Filex. */
    data object Outdated : LinkState
}

/** Finds other phones. Hands each connection to [Link.attach], then rests until told to search again. */
interface Radio {
    fun search()
    fun rest()
    /** Leaves the phone it last connected to alone for a while. */
    fun avoidLast(ms: Long)
    /** The other phone went silent, so the way there is broken somewhere, maybe on this side. */
    fun silence() = Unit
}

/** [wide] is for a network in the 6 GHz band. */
data class Invite(val attempt: Int, val network: String, val password: String, val port: Int, val key: String, val wide: Boolean = false)

/** The direct Wi-Fi connection. Every callback arrives on the main thread. */
interface Wifi {
    /** Opens a private network for one other phone. [quick] asks for the faster 5 GHz band. */
    fun host(quick: Boolean, onOpen: (network: String, password: String, port: Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit)
    fun join(invite: Invite, onJoined: (Streams) -> Unit, onFail: () -> Unit)
    fun close()
    /** Whether this phone can use the 6 GHz band, which is the fastest. Both have to. */
    val wide: Boolean get() = false
    fun hostWide(onOpen: (network: String, password: String, port: Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit) = host(true, onOpen, onJoined, onFail)
    /** What to do with more connections from the same phone, on any thread. */
    fun lanes(on: (id: String, Streams) -> Unit) = Unit
}

/** What the other phone is about to send, shown before anything is sent. */
data class Stage(val count: Int, val bytes: Long, val items: List<Item>, val glow: List<Int> = emptyList()) {
    /** [count] is how many files are inside, when it's a folder. */
    data class Item(val name: String, val mime: String, val count: Int = 0)
}

/** A folder that other devices may pick for what they send here. They only get to see its name. */
data class Spot(val id: String, val name: String)

/** How long a file is right now, and when it was last changed, in milliseconds since 1970. */
data class Facts(val size: Long, val changed: Long)

interface Disk {
    val room: Long
    /** Holds files while they arrive. */
    val inbox: File
    fun open(ref: Any): InputStream?
    /** What a file that's [open] is like right now, as it can have changed since it was chosen. Null when that can't be told. */
    fun look(ref: Any, open: InputStream): Facts? = null
    /** Moves an arrived file to where the person will find it. */
    fun save(file: File, meta: Msg.Meta): Boolean

    /** Whether the person wants what's exactly the same as something that's there to be left out, and not saved a second time. */
    val skips: Boolean get() = false
    /** Something new is about to come in. See [Fresh]. */
    fun begins(parcel: String) = Unit
    /**
     * The files with the same name and size where these would be saved. There can be more than one, because those that share
     * a name get a number. [first] is when to have a fresh look.
     */
    fun there(files: List<Msg.Meta>, first: Boolean): List<List<There>> = files.map { emptyList() }
}

/** A file that's there already, and when it was last changed, in milliseconds since 1970. */
class There(val time: Long, val open: () -> InputStream?)

interface Peers {
    val myId: String
    val myName: String
    val hasPeers: Boolean
    fun secret(id: String): ByteArray?
    fun name(id: String): String?
    fun remember(id: String, secret: ByteArray)
    fun rename(id: String, name: String)
    /** The places here that [id] may pick from, or null on a device that has none to offer. */
    fun spots(id: String): List<Spot>? = null
}

/**
 * Keeps one other phone connected. It starts over Bluetooth, checks who is there, and then opens a
 * direct Wi-Fi connection beside it for speed. Files wait a moment for Wi-Fi that is on its way, and
 * move over to it in the middle if it takes longer. Only without Wi-Fi does Bluetooth carry them all.
 *
 * Everything here runs on the main thread, apart from reading and writing files and sockets.
 */
class Link(
    private val peers: Peers,
    private val disk: Disk,
    private val radio: Radio,
    private val wifi: Wifi,
    private val main: (() -> Unit) -> Unit,
    private val now: () -> Long,
    private val events: Events,
    private val quietMs: Long = 20_000,
    /** The first connection is already as fast as it gets, as on a home network. */
    private val direct: Boolean = false,
    /** Whether a phone that has never been paired looks for one by itself. */
    private val pairsByItself: Boolean = true,
    /** Says no while another connection has files on the way. */
    private val free: () -> Boolean = { true },
    /** How long files wait for Wi-Fi before they start on Bluetooth. */
    private val holdMs: Long = 12_000,
    /**
     * The other phone is far away: everything takes longer, connections drop, the person is asked before
     * files come in, and a file that was cut short goes on from where it stopped.
     */
    private val far: Boolean = false,
    /** From far away: opens another connection to the same phone. Only the phone that calls can do that. */
    private val dial: ((lane: Int) -> Streams)? = null,
    /** One of several phones that come to this one. It's always this phone that opens the Wi-Fi network, for all of them. */
    private val gathers: Boolean = false,
    /** From far away: whether the person wants to be asked before this one's files come in. */
    private val asks: () -> Boolean = { true },
    /** From far away: the shorter way there, and whether the person allows that with this one. */
    private val straight: Straight? = null,
    private val goesStraight: () -> Boolean = { false },
    private val saves: Saves = Saves(),
) {
    interface Events {
        fun onLink(state: LinkState)
        fun onBump()
        fun onProgress(progress: Progress)
        fun onUnsent(unsent: List<OutFile>)
        /** The other person has files ready to swipe over, or null when they don't any more. */
        fun onPeerStage(stage: Stage?)
        fun onPeerPreview(index: Int, image: ByteArray)
        /** How far the middle of their files is below the top of their screen, in dp. */
        fun onPeerDrag(position: Float)
        /** Something that was copied on the other device. */
        fun onPeerClip(text: String) = Unit
        /** The places on the other device that files from here can go to. */
        fun onPeerSpots(spots: List<Spot>) = Unit
        /** For [Updates]. */
        fun onPeerUpdate(data: ByteArray) = Unit
        /** For [Carrier]. */
        fun onPeerGoods(data: ByteArray) = Unit
        /** For [Introducer]. */
        fun onPeerHello(data: ByteArray) = Unit
        fun onPeerFinds(data: ByteArray) = Unit
        /** From far away: whether files go straight to the other device, instead of through Tor. */
        fun onStraight(on: Boolean) = Unit
        /** From far away: files that the other person would like to send, or null when they don't any more. */
        fun onAsked(ask: Ask?) = Unit
    }

    init {
        wifi.lanes { id, streams -> main { lane(id, streams) } }
    }

    private var conn: Conn? = null
    private var running = false
    private var outdated = false
    var pairing = false
        private set
    val session get() = conn?.session
    /** Whether anyone is there, even if it isn't clear yet who. */
    val taken get() = conn != null

    /** Who is connected, once they've said so. */
    val peerId get() = conn?.peerId

    /** On a [direct] connection: whether this phone is out of sight and should be left to sleep. */
    private var resting = false
    val busy get() = session?.busy == true
    /** Whether files are on their way, or the other device wants to know which ones are here already, and something was heard lately. */
    val going get() = (busy || conn?.theyLook == true) && conn?.alive == true

    /** Parcels that the person has said yes to, and files that were saved from them. */
    private val agreed = HashSet<String>()
    /** What this device asked for itself. See [Finder]. */
    private val expected = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    /** Parcels that the person was asked about, whatever they said. */
    private val askedFor = HashSet<String>()

    /** Saves files one by one. It outlives a connection, so that the next one knows what was saved. */
    private val saver = ThreadPoolExecutor(1, 1, 20, TimeUnit.SECONDS, LinkedBlockingQueue()) { Thread(it, "filex-save").apply { isDaemon = true } }
        .apply { allowCoreThreadTimeOut(true) }

    fun start() {
        if (running) return
        running = true
        pairing = pairsByItself && !peers.hasPeers
        outdated = false
        if (far) {
            // What was cut short stays for a while, in case the rest still comes.
            val old = System.currentTimeMillis() - KEEP_MS
            disk.inbox.listFiles { f -> !f.name.endsWith(PART) && !Basket.isMark(f) && f.name != TAGS || f.lastModified() < old }?.forEach { it.delete() }
            // Also from before Filex was closed, or something could come twice.
            val tags = runCatching { File(disk.inbox, TAGS).readLines().mapNotNull(String::toLongOrNull) }.getOrDefault(emptyList())
            saves += tags.takeLast(Saves.MOST)
            if (tags.size > Saves.MOST * 2) runCatching { File(disk.inbox, TAGS).writeText(tags.takeLast(Saves.MOST).joinToString("") { "$it\n" }) }
        } else {
            disk.inbox.deleteRecursively()
        }
        disk.inbox.mkdirs()
        search()
    }

    fun stop() {
        if (!running) return
        running = false
        conn?.let(::drop)
        radio.rest()
        events.onLink(LinkState.Off)
    }

    /** Lets the next connection be someone new, without disturbing anything. */
    fun allowPairing(allow: Boolean) {
        pairing = allow
    }

    /** Ends this connection, and goes back to waiting for one. */
    /** Whether it goes a long way, so anything nearer is better. */
    val isFar get() = far

    fun disconnect() {
        conn?.let(::drop)
    }

    fun rest(on: Boolean) {
        resting = on
        conn?.settle()
    }

    /** Finds out if the other phone still answers, and looks for it again if not. [then] is called when it does. */
    fun check(then: () -> Unit = {}) {
        conn?.check(then)
    }

    /** Another connection came in, and says that it's one of ours. */
    fun awaits(id: String) = conn?.awaits(id) == true

    fun lane(id: String, streams: Streams) {
        conn?.takeIf { it.session?.trust == Trust.TRUSTED }?.onLane(id, streams) ?: closeQuietly(streams)
    }

    /** Hands over something that was copied. False when nobody is connected, or it's far too long. */
    fun clip(text: String): Boolean {
        val c = conn?.takeIf { it.session?.trust == Trust.TRUSTED } ?: return false
        val bytes = text.toByteArray()
        if (bytes.isEmpty() || bytes.size > MAX_CLIP) return false
        c.control.post(CLIP, bytes)
        return true
    }

    /** Something about new versions of Filex, for [Updates] on the other device. False when that isn't connected. */
    fun passUpdate(data: ByteArray, sent: () -> Unit = {}): Boolean {
        val c = conn?.takeIf { it.session?.trust == Trust.TRUSTED } ?: return false
        c.pass(UPDATE, data, sent)
        return true
    }

    /** Something about pairing with others, for [Introducer] on the other device. */
    fun passHello(data: ByteArray) { conn?.takeIf { it.session?.trust == Trust.TRUSTED }?.pass(HELLO, data) {} }

    /** Something about getting files, for [Finder] on the other device. */
    fun passFinds(data: ByteArray) { conn?.takeIf { it.session?.trust == Trust.TRUSTED }?.pass(FINDS, data) {} }

    /** Places that the person here picked for files that they asked for, so those may go there. */
    private val picked = java.util.Collections.synchronizedSet(HashSet<String>())
    fun welcome(places: List<String>) { picked += places }

    /** This parcel was asked for here, so nobody has to say yes to it. */
    fun expect(parcel: String) {
        expected += parcel
        synchronized(expected) { while (expected.size > 50) expected.remove(expected.first()) }
    }

    /** A picture or files from the clipboard, for [Carrier] on the other device. False when that isn't connected. */
    fun passGoods(data: ByteArray, sent: () -> Unit = {}): Boolean {
        val c = conn?.takeIf { it.session?.trust == Trust.TRUSTED } ?: return false
        c.pass(GOODS, data, sent)
        return true
    }

    /** How much of a new version to ask for at once: little over Bluetooth, so that nothing else has to wait long. */
    val updatePiece get() = if (far) 64 * 1024 else if (direct || conn?.quick == true) 256 * 1024 else 16 * 1024

    /** The person has turned the shorter way on or off for this one. */
    fun tellStraight() {
        conn?.takeIf { it.session?.trust == Trust.TRUSTED }?.tellStraight()
    }

    fun tellName() {
        conn?.takeIf { it.session?.trust == Trust.TRUSTED }?.tellName()
    }

    /** Tells the other device about the places here, again when they've changed. */
    fun tellSpots() {
        conn?.takeIf { it.session?.trust == Trust.TRUSTED }?.tellSpots()
    }

    /** Lets a phone that isn't paired yet connect. */
    fun pairNew() {
        stop()
        start()
        pairing = true
    }

    private fun search() {
        if (!running || conn != null) return
        events.onLink(if (outdated) LinkState.Outdated else LinkState.Searching)
        radio.search()
    }

    /** Why the radio can't search, for example because Bluetooth is off, or null when it can again. */
    fun onProblem(text: String?) {
        if (running && conn == null) events.onLink(text?.let(LinkState::Problem) ?: if (outdated) LinkState.Outdated else LinkState.Searching)
    }

    /**
     * Takes over a new connection. [first] is true on the phone that made it. A [stranger] may pair, because one of
     * the two is asking several people to come.
     */
    fun attach(streams: Streams, first: Boolean, stranger: Boolean = false) {
        if (!running || conn != null) return closeQuietly(streams)
        thread(name = "filex-handshake", isDaemon = true) {
            val tooLong = Pipe.timer.schedule({ closeQuietly(streams) }, if (far) 60 else 15, TimeUnit.SECONDS)
            val keys = runCatching { Handshake.run(streams.input, streams.output, first) }.getOrNull()
            tooLong.cancel(false)
            main {
                when {
                    keys != null && running && conn == null -> Conn(streams, keys, first, stranger).also { conn = it }.start()
                    else -> {
                        closeQuietly(streams)
                        later(1_000) { search() }
                    }
                }
            }
        }
    }

    private fun closeQuietly(s: Streams) = thread(isDaemon = true) { runCatching { s.close() } }.let { }

    fun answerCode(same: Boolean) {
        val c = conn ?: return
        if (same) c.session?.confirmCode() else drop(c, avoidMs = 120_000)
    }

    /** Tries for the fast connection again, for example after Wi-Fi was turned on. */
    fun retryWifi() {
        val c = conn ?: return
        if (c.session?.trust == Trust.TRUSTED && c.gaveUpWifi) c.wifiAgain()
    }

    /** Shows the other phone what is about to come, or that nothing is. */
    fun stage(stage: Stage?) {
        val c = conn?.takeIf { it.session?.trust == Trust.TRUSTED } ?: return
        c.control.post(STAGE, stage?.let(::encode) ?: ByteArray(0))
        c.expect(stage?.bytes ?: 0)
    }

    fun preview(index: Int, image: ByteArray) {
        val c = conn?.takeIf { it.session?.trust == Trust.TRUSTED } ?: return
        if (image.size <= MAX_PREVIEW) c.control.post(PREVIEW, byteArrayOf(index.toByte()) + image)
    }

    fun drag(position: Float) {
        val c = conn?.takeIf { it.session?.trust == Trust.TRUSTED } ?: return
        c.control.post(DRAG, ByteBuffer.allocate(4).putFloat(position).array())
    }

    private fun drop(c: Conn, avoidMs: Long = 0) {
        if (conn !== c) return
        conn = null
        c.end()
        events.onPeerStage(null)
        events.onLink(if (outdated) LinkState.Outdated else LinkState.Searching)
        if (avoidMs > 0) radio.avoidLast(avoidMs)
        later(700) { search() }
    }

    private fun later(ms: Long, block: () -> Unit) {
        Pipe.timer.schedule({ main(block) }, ms, TimeUnit.MILLISECONDS)
    }

    private inner class Conn(streams: Streams, private val keys: Keys, private val first: Boolean, private val stranger: Boolean) :
        Pipe.Handler, Session.Listener, Transport {

        private val bluetooth = Pipe(streams, keys, if (far) FAR_CHUNK else if (direct) WIFI_CHUNK else BLUETOOTH_CHUNK, this, quietMs, answers = direct && !far && !first)
        private var bluetoothUp = true
        val alive get() = bluetooth.quiet < quietMs / 2
        private var fast: Pipe? = null
        @Volatile private var fastUp = false

        /**
         * The pipe in use. A change can let a message overtake an earlier one. The session copes with
         * that, and a file that changes pipes says how much of it has to be there first.
         */
        @Volatile var control = bluetooth
            private set
        private var movedAt = Long.MIN_VALUE / 2
        private var clocksWaiting = false

        /** The pipe that a file is going out on. */
        @Volatile private var carrying: Pipe? = null
        /** Whether the other phone can follow a file from one pipe to the other. */
        @Volatile private var canFollow = false
        private var canWide = false
        @Volatile private var holdUntil = 0L
        var session: Session? = null
            private set
        var peerId: String? = null
            private set
        private var name = "Other phone"

        @Volatile private var trusted = false
        private var attempt = -1
        private var tries = 0
        private var triedAt = Long.MIN_VALUE / 2
        private var wifiRestarts = 0
        @Volatile var gaveUpWifi = false
            private set

        private inner class Incoming(val file: File, @Volatile var pipe: Pipe, from: Long = 0, val tag: Long = 0, val basket: Basket? = null, @Volatile var failed: Boolean = false) {
            private val stream = if (basket == null && !failed) FileOutputStream(file, from > 0) else null
            val out: OutputStream get() = stream!!
            private var read = from
            /** How much of it is here. */
            var bytes: Long
                get() = basket?.bytes ?: read
                set(v) { read = v }
            @Volatile var unwanted = false
            var reportedAt = 0L

            fun close() = runCatching { basket?.close() ?: out.close() }.isSuccess

            fun fail() {
                failed = true
                close()
                file.delete()
            }
        }

        private val incoming = ConcurrentHashMap<Long, Incoming>()
        private val arrived = HashMap<Long, File>()
        private val sender = Executors.newSingleThreadExecutor { Thread(it, "filex-send").apply { isDaemon = true } }

        /** What the other phone already has. It says so once it's connected. */
        private val have = CompletableFuture<Have>()
        @Volatile private var ending = false
        private var theyRest = false
        private val mark = Protocol.hex(Handshake.random(4))
        /** Which file goes by which name while it's on its way. Two can be called the same, and be as long. */
        private val names = HashMap<String, Long>()
        /** Held while files that come in get their place, or leave it. */
        private val placing = Object()
        private val tags = ConcurrentHashMap<Long, Long>()

        // Several routes at once, from far away, and for bigger files over Wi-Fi.
        private val sizes = ConcurrentHashMap<Long, Pair<Long, Long>>()
        private val pieceSize = if (far) Lanes.PIECE else Lanes.NEAR_PIECE
        private val lanes = Lanes(PIECE, pieceSize, if (far) Lanes.WINDOW else Lanes.NEAR_WINDOW) { id, bytes -> onConfirmed(id, bytes) }
        private val extra = if (far) EXTRA else NEAR_EXTRA
        /** Makes another connection beside the one over Wi-Fi. Only the side that made that one can. */
        private var again = streams.again.takeIf { direct }
        private val call: ((Int) -> Streams)? get() = dial ?: again?.let { make -> { _ -> make() } }
        private var failures = 0
        private val laneKeys = ConcurrentHashMap<String, ByteArray>()
        private val laneReady = ConcurrentHashMap<String, CompletableFuture<Unit>>()
        /** The extra routes, and how many pieces have come in over each. */
        private val pieces = ConcurrentHashMap<Pipe, Long>()
        /** The same for the connections that aren't extra. */
        private val mainPieces = ConcurrentHashMap<Pipe, Long>()
        private val opening = AtomicInteger()
        /** When there was last a lot to send, and how much there still is. */
        private var usedAt = now() - IDLE_MS
        private var left = 0L
        private val counts = HashMap<Pipe, Long>()
        private var comparing = false
        private var swaps = 0
        @Volatile private var canSpread = false
        /** The last file that the other phone has started with. */
        private val begun = Object()
        @Volatile private var lastBegun = 0L

        fun start() {
            events.onLink(LinkState.Connecting)
            bluetooth.start()
            bluetooth.post(INTRO, peers.myId.toByteArray())
            later(if (far) 45_000 else 10_000) { if (session == null) drop(this, avoidMs = 15_000) }
        }

        /** Tells the computer how lightly to tread, and expects to hear from it just as often. */
        fun settle() {
            if (far && trusted) {
                control.post(RESTING, byteArrayOf(if (resting) 1 else 0))
                farPace()
            }
            if (far || !direct || first || !trusted) return
            bluetooth.post(RESTING, byteArrayOf(if (resting) 1 else 0))
            if (resting) bluetooth.pace(REST_BEAT_MS, REST_QUIET_MS * 3 / 2) else bluetooth.pace(quietMs / 5, quietMs * 3 / 2)
        }

        fun check(then: () -> Unit) {
            if (!far || !trusted) return
            val before = bluetooth.heard
            // Every version answers this with a heartbeat.
            control.post(RESTING, byteArrayOf(if (resting) 1 else 0))
            listen(before, now() + CHECK_MS, then)
        }

        private fun listen(before: Long, until: Long, then: () -> Unit): Unit = later(CHECK_MS / 50) {
            if (conn !== this || !trusted) return@later
            if (bluetooth.heard != before) then() else if (now() < until) listen(before, until, then) else bluetooth.giveUp()
        }

        /** Slow when either phone is out of sight, so that it can sleep in between. */
        private fun farPace() {
            val slow = resting || theyRest
            bluetooth.pace(if (slow) FAR_REST_BEAT_MS else quietMs / 5, if (slow) FAR_REST_BEAT_MS * 3 else quietMs)
        }

        fun end() {
            trusted = false
            ending = true
            have.cancel(false)
            lanes.close()
            synchronized(begun) { begun.notifyAll() }
            sender.shutdownNow()
            thread(isDaemon = true) {
                bluetooth.close()
                fast?.close()
                pieces.keys.forEach { it.close() }
                laneReady.values.forEach { it.cancel(false) }
            }
            endStraight()
            wifi.close()
            session?.onLost()
            incoming.values.forEach { it.close(); if (!far || it.unwanted) it.file.delete() }
        }

        // --- Frames, on a pipe's thread ----------------------------------------------------

        override fun onUp(pipe: Pipe) {
            if (pipe !== bluetooth) main { if (conn === this && pipe === fast) wifiReady() }
        }

        override fun onFrame(pipe: Pipe, type: Int, data: ByteBuffer) {
            when (type) {
                CHUNK, END, RESUME, BEGIN, PIECE, GOT, WHOLE -> {
                    // Trust is settled on the main thread, so let it catch up before refusing.
                    if (!trusted) CountDownLatch(1).let { main(it::countDown); it.await(5, TimeUnit.SECONDS) }
                    if (!trusted) return pipe.close()
                    when (type) {
                        CHUNK -> onChunk(pipe, data)
                        END -> onEnd(pipe, data)
                        BEGIN -> onBegin(pipe, data)
                        PIECE -> onPiece(pipe, data)
                        GOT -> lanes.onConfirm(pipe, data.long)
                        WHOLE -> onWhole(data)
                        else -> onResume(pipe, data)
                    }
                }
                else -> {
                    val copy = ByteArray(data.remaining()).also(data::get)
                    main { if (conn === this) onMessage(type, copy) }
                }
            }
        }

        override fun onClosed(pipe: Pipe) {
            // Its pieces go over the others.
            if (pieces.remove(pipe) != null) {
                lanes.remove(pipe)
                return main {
                    if (conn !== this) return@main
                    if (short.remove(pipe) && short.isEmpty()) endStraight(again = true)
                    spread()
                }
            }
            onMainClosed(pipe)
        }

        private fun onMainClosed(pipe: Pipe) = main {
            if (conn === this) {
                // Something may have been lost with a pipe that was in use until a moment ago.
                val inUse = control === pipe || carrying === pipe || incoming.values.any { it.pipe === pipe } || now() - movedAt < 5_000
                val midway = inUse && session?.busy == true
                if (pipe === bluetooth) bluetoothUp = false
                val lostWifi = pipe === fast
                if (lostWifi) {
                    fast = null
                    fastUp = false
                    noRoutes(pipe)
                }
                if (control === pipe) {
                    control = fast?.takeIf { fastUp } ?: bluetooth
                }
                if (far && pipe.silent) radio.silence()
                // Halfway through a file, start over: then both phones agree on what arrived.
                if (midway || !bluetoothUp && !fastUp) drop(this) else if (lostWifi) wifiLost()
            }
        }

        /** What comes in pieces starts with what it is. From far away everything does, with how much of it is already here. */
        private fun onBegin(pipe: Pipe, data: ByteBuffer) {
            val id = data.long
            val from = data.long
            val size = data.long
            val tag = data.long
            val key = Protocol.hex(ByteArray(16).also(data::get))
            if (from < 0) {
                began(id)
                return main { if (conn === this) session?.onKnown(id, size) }
            }
            tags[id] = tag
            val inPieces = data.hasRemaining() && data.get().toInt() == 1
            incoming.remove(id)?.fail()
            synchronized(placing) { take(pipe, id, key, from, size, tag, inPieces) }
            began(id)
        }

        /** Another file with the same name and size may still be coming in, and then this one goes beside it. */
        private fun take(pipe: Pipe, id: Long, key: String, from: Long, size: Long, tag: Long, inPieces: Boolean) {
            val file = File(disk.inbox, key + PART).takeIf { f -> far && incoming.values.none { it.file == f } } ?: place(id)
            Basket.clean(file)
            val start = if (from > 0 && file.length() >= from && cut(file, from)) from else 0
            incoming[id] = fresh(file, pipe, start, tag, if (inPieces) size else null).also { if (start != from) it.fail() }
        }

        /** With a [size], it comes in pieces. When there's no place for it, that's only the end of this one file. */
        private fun fresh(file: File, pipe: Pipe, start: Long = 0, tag: Long = 0, size: Long? = null): Incoming {
            // Android can empty the place where files come in.
            disk.inbox.mkdirs()
            return try {
                Incoming(file, pipe, start, tag, size?.let { Basket(file, start, it, pieceSize, marks = far) })
            } catch (_: java.io.IOException) {
                Incoming(file, pipe, start, tag, failed = true)
            }
        }

        private fun began(id: Long) = synchronized(begun) {
            lastBegun = id
            begun.notifyAll()
        }

        /** Part of a file, over any of the routes. It can be here before the message that the file is coming. */
        private fun onPiece(pipe: Pipe, data: ByteBuffer) {
            val id = data.long
            val offset = data.long
            synchronized(begun) {
                val end = System.nanoTime() + 30_000_000_000
                while (id > lastBegun && !ending && System.nanoTime() < end) begun.wait(1_000)
            }
            val f = incoming[id]
            if (f?.basket != null && !f.failed) {
                if (f.unwanted) f.fail() else try {
                    f.basket.put(offset, data)
                } catch (_: java.io.IOException) {
                    f.fail()
                }
                report(id, f)
                // What says that this was all of it can be here before the last pieces are.
                if (f.basket.complete) finish(id, f, true) else if (f.failed && f.basket.total >= 0) finish(id, f, false)
            }
            // Also when it isn't needed any more, so that the route has room for something else.
            val n = pieces.computeIfPresent(pipe) { _, n -> n + 1 } ?: mainPieces.merge(pipe, 1L, Long::plus)!!
            pipe.post(GOT, ByteBuffer.allocate(8).putLong(n).array())
        }

        /** Everything of a file has been sent, and this is how much that was. */
        private fun onWhole(data: ByteBuffer) {
            val id = data.long
            val total = data.long
            val f = incoming[id] ?: return
            f.basket?.total = total
            if (total < 0) finish(id, f, false) else if (f.failed || f.basket?.complete == true) finish(id, f, !f.failed)
        }

        private fun cut(file: File, length: Long) = runCatching { RandomAccessFile(file, "rw").use { it.setLength(length) } }.isSuccess

        /** Tells the other phone what is left from last time. */
        private fun tellHave() = saver.execute {
            val parts = JSONArray()
            disk.inbox.listFiles { f -> f.name.endsWith(PART) && Basket.sound(f) > 0 }.orEmpty().sortedByDescending { it.lastModified() }.take(MOST_PARTS).forEach { f ->
                runCatching { parts.put(JSONObject().put("k", f.name.removeSuffix(PART)).put("b", Basket.sound(f)).put("h", f.inputStream().use { hash(it, Basket.sound(f)).second.hex })) }
            }
            val saved = JSONArray(saves.all)
            val text = JSONObject().put("p", parts).put("s", saved).toString().toByteArray()
            main { if (conn === this) control.post(HAVE, text) }
        }

        /** The rest of a file comes over this pipe, once what is still on its way over the other has arrived. */
        private fun onResume(pipe: Pipe, data: ByteBuffer) {
            val id = data.long
            val from = data.long
            val f = incoming.computeIfAbsent(id) { fresh(place(id), bluetooth) }
            val end = System.nanoTime() + 15_000_000_000
            while (f.bytes < from && !f.failed && !f.unwanted && System.nanoTime() < end) Thread.sleep(5)
            if (f.bytes != from && !f.failed && !f.unwanted) return pipe.close()
            f.pipe = pipe
        }

        /** The last connection may still be busy saving a file with the same number. */
        private fun place(id: Long) = File(disk.inbox, "$mark-$id$PART")

        private fun onChunk(pipe: Pipe, data: ByteBuffer) {
            val id = data.long
            val f = incoming.computeIfAbsent(id) { fresh(place(id), pipe) }
            if (f.failed) return
            if (f.unwanted) return f.fail()
            val size = data.remaining()
            try {
                f.out.write(data.array(), data.arrayOffset() + data.position(), size)
                f.bytes += size
            } catch (_: java.io.IOException) {
                // Most likely out of space. Keep reading, so the rest of the batch isn't lost too.
                f.fail()
            }
            report(id, f)
        }

        private fun report(id: Long, f: Incoming) {
            val t = now()
            if (t - f.reportedAt <= REPORT_MS) return
            f.reportedAt = t
            val bytes = f.bytes
            main { if (conn === this) session?.onReceivedBytes(id, bytes) }
        }

        private fun onEnd(pipe: Pipe, data: ByteBuffer) {
            val id = data.long
            val complete = data.get().toInt() == 1
            // An empty file has no chunks.
            finish(id, incoming[id] ?: fresh(place(id), pipe).also { incoming[id] = it }, complete)
        }

        private fun finish(id: Long, f: Incoming, complete: Boolean) {
            val (ok, file) = synchronized(placing) {
                // The last pieces can arrive on two routes at once.
                if (!incoming.remove(id, f)) return
                val ok = f.close() && complete && !f.failed
                if (!ok) f.file.delete()
                // Out of the way of another file with the same name.
                ok to if (far && ok) File(disk.inbox, "$mark-$id").also { f.file.renameTo(it) } else f.file
            }
            main {
                val s = session
                if (conn !== this || s == null) {
                    file.delete()
                } else {
                    if (ok) arrived[id] = file
                    s.onReceivedBytes(id, f.bytes)
                    s.onArrived(id, ok)
                }
            }
        }

        // --- Messages, on the main thread --------------------------------------------------

        private fun onMessage(type: Int, data: ByteArray) {
            when (type) {
                INTRO -> onIntro(String(data))
                SESSION -> session?.onMessage(data)
                else -> if (trusted) when (type) {
                    NAME -> peerId?.let {
                        name = String(data).filterNot(Char::isISOControl).take(40).ifBlank { "Other phone" }
                        peers.rename(it, name)
                        // The person here can have another name for it.
                        peers.name(it)?.let { mine -> name = mine }
                        showReady()
                    }
                    SPOTS -> decodeSpots(data)?.let(events::onPeerSpots)
                    UPDATE -> events.onPeerUpdate(data)
                    STRAIGHT -> onStraight(data)
                    GOODS -> events.onPeerGoods(data)
                    HELLO -> events.onPeerHello(data)
                    FINDS -> events.onPeerFinds(data)
                    THERE -> if (data.size > 1) onThere(data)
                    STAGE -> events.onPeerStage(decodeStage(data))
                    PREVIEW -> if (data.size in 2..MAX_PREVIEW + 1) events.onPeerPreview(data[0].toInt(), data.copyOfRange(1, data.size))
                    DRAG -> if (data.size == 4) {
                        ByteBuffer.wrap(data).float.takeIf { it.isFinite() }?.let { events.onPeerDrag(it.coerceIn(-3000f, 3000f)) }
                    }
                    CLIP -> events.onPeerClip(String(data))
                    HAVE -> if (far) have.complete(decodeHave(data))
                    RESTING -> if (far) {
                        theyRest = data.firstOrNull()?.toInt() == 1
                        farPace()
                    } else if (direct && first && data.size == 1) {
                        if (data[0].toInt() == 1) bluetooth.pace(REST_BEAT_MS, REST_QUIET_MS) else bluetooth.pace(quietMs / 5, quietMs)
                    }
                    ABLE -> {
                        canFollow = (data.firstOrNull() ?: 0).toInt() and 1 != 0
                        canWide = !direct && !far && !gathers && wifi.wide && (data.firstOrNull() ?: 0).toInt() and 8 != 0
                        canSpread = !gathers && (data.firstOrNull() ?: 0).toInt() and (if (far) 2 else 4) != 0
                        if (canSpread) (if (far || direct) bluetooth else fast.takeIf { fastUp })?.let { lanes.add(it, main = true) }
                        spread()
                        introduced()
                    }
                    LANE -> if (canSpread) onLaneNews(data)
                    WIFI_INVITE -> if (!direct) onInvite(data)
                    WIFI_FAILED -> {
                        // The other phone can be a step ahead, so catch up with it.
                        val n = data.firstOrNull()?.toInt() ?: return
                        if (!direct && !fastUp && n in attempt.coerceAtLeast(0) until WIFI_ATTEMPTS) startWifi(n + 1)
                    }
                    // Both phones can ask at the same moment, and once is enough.
                    WIFI_AGAIN -> if (!direct && !fastUp && (gaveUpWifi || now() - triedAt > 3_000)) startWifi(0)
                }
            }
        }

        private fun onIntro(id: String) {
            if (session != null) return
            if (!id.matches(Regex("[0-9a-f]{16}")) || id == peers.myId) return drop(this, avoidMs = 60_000)
            val secret = peers.secret(id)
            // A stranger's phone nearby that also runs Filex.
            if (secret == null && !pairing && !stranger) return drop(this, avoidMs = 60_000)
            peerId = id
            peers.name(id)?.let { name = it }
            session = Session(peers.myId, id, keys.token, secret, false, this, now, this).also { it.start() }
        }

        override fun onTrust(trust: Trust) {
            when (trust) {
                Trust.CHECKING -> events.onLink(LinkState.Connecting)
                Trust.NEEDS_CODE -> events.onLink(LinkState.Code(keys.code, waiting = false))
                Trust.WAITING_FOR_PEER -> events.onLink(LinkState.Code(keys.code, waiting = true))
                Trust.TRUSTED -> {
                    trusted = true
                    outdated = false
                    control.post(NAME, peers.myName.toByteArray())
                    tellSpots()
                    control.post(ABLE, byteArrayOf(if (far) 2 else if (direct) 4 else if (gathers) 1 else if (wifi.wide) 13 else 5))
                    if (far) tellHave()
                    tellStraight()
                    showReady()
                    settle()
                    // The session is still settling in, so don't get ahead of it.
                    val go = { if (!direct && conn === this && attempt < 0) startWifi(0) }
                    // What the other phone can do is on its way.
                    if (!direct && wifi.wide) later(400, go) else main(go)
                }
            }
        }

        val quick get() = fastUp
        fun pass(type: Int, data: ByteArray, sent: () -> Unit) = control.post(type, data, sent)

        /** This device has another name now, or the other one goes by another one here. */
        fun tellName() {
            control.post(NAME, peers.myName.toByteArray())
            peerId?.let(peers::name)?.let { name = it }
            showReady()
        }

        fun tellSpots() {
            control.post(THERE, byteArrayOf(SKIPS, if (disk.skips) 1 else 0))
            val all = peerId?.let(peers::spots) ?: return
            control.post(SPOTS, JSONArray(all.take(MOST_SPOTS).map { JSONObject().put("i", it.id).put("n", it.name) }).toString().toByteArray())
        }

        private fun showReady() = events.onLink(LinkState.Ready(name, direct || fastUp, joining = !direct && !fastUp && !gaveUpWifi))

        override fun onPaired(peerId: String, secret: ByteArray) {
            peers.remember(peerId, secret)
            pairing = false
        }

        override fun onBump() {
            // Files usually follow, so give Wi-Fi a head start.
            hurryWifi()
            events.onBump()
        }

        override fun onProgress(progress: Progress) {
            events.onProgress(progress)
            if (!progress.sending) looksUntil = 0
            if (!progress.finished) expect(progress.totalBytes - progress.doneBytes)
            if (progress.finished) main {
                holdUntil = 0
                if (conn === this && clocksWaiting && session?.busy == false) {
                    clocksWaiting = false
                    session?.syncClocks()
                }
            }
        }

        override fun onUnsent(unsent: List<OutFile>) = events.onUnsent(unsent)

        override fun onAsked(ask: Ask?) {
            events.onAsked(ask?.copy(again = !askedFor.add(asking)))
            expect(ask?.bytes ?: 0)
        }
        override fun asks(parcel: String) = (far && parcel !in agreed && parcel !in expected && asks()).also { if (it) asking = parcel }
        private var asking = ""
        override fun knows(parcel: String) = parcel in agreed
        override fun had(tag: Long) = tag in saves
        override val describes get() = true
        override fun agreed(parcel: String) {
            saver.execute { disk.begins(parcel) }
            if (far) agreed += parcel
        }
        override fun clear() = free()

        override fun onOutdated() {
            outdated = true
            drop(this, avoidMs = 10_000)
        }

        private fun useBest() {
            val best = fast?.takeIf { fastUp } ?: bluetooth
            if (control === best) return
            control = best
            // Clocks can't be compared well while files keep the phones busy.
            if (session?.busy == true) {
                movedAt = now()
                clocksWaiting = true
            } else {
                session?.syncClocks()
            }
        }

        // --- Wi-Fi -------------------------------------------------------------------------

        /** The phones take turns at opening the network, in case only one of them can. */
        fun startWifi(n: Int) {
            attempt = n
            val mine = ++tries
            triedAt = now()
            gaveUpWifi = n >= WIFI_ATTEMPTS
            wifi.close()
            showReady()
            if (gaveUpWifi) {
                // A long transfer over Bluetooth is worth more tries.
                later(WIFI_REST_MS) { if (conn === this && tries == mine && session?.sending == true) wifiAgain() }
                return
            }
            if (first != (n % 2 == 0)) {
                if (gathers) return wifiFailed(n)
                // The other phone's turn. It reports back, unless something is badly wrong.
                later(WIFI_PATIENCE_MS) { if (current(n) && tries == mine) wifiFailed(n) }
                return
            }
            val key = Handshake.random(32)
            val wide = n == 0 && canWide
            val onOpen = { network: String, password: String, port: Int ->
                if (current(n)) control.post(WIFI_INVITE, encode(Invite(n, network, password, port, Protocol.hex(key), wide)))
            }
            val onJoined = { s: Streams -> if (current(n)) openFast(s, key, true) else closeQuietly(s) }
            val onFail = { if (current(n)) wifiFailed(n) }
            if (wide) wifi.hostWide(onOpen, onJoined, onFail) else wifi.host(quick = n < 2, onOpen, onJoined, onFail)
        }

        fun wifiAgain() {
            wifiRestarts = 0
            control.post(WIFI_AGAIN, ByteArray(0))
            startWifi(0)
        }

        /** Tries once more if it was given up, unless that was only just now. */
        private fun hurryWifi() {
            if (!direct && gaveUpWifi && now() - triedAt > WIFI_REST_MS) wifiAgain()
        }

        private fun current(n: Int) = conn === this && attempt == n && fast == null

        private fun onInvite(data: ByteArray) {
            val invite = decode(data) ?: return
            if (gathers) return control.post(WIFI_FAILED, byteArrayOf(invite.attempt.toByte()))
            // A new invitation means that the other phone has already noticed the old network is gone.
            fast?.let { old ->
                if (control === old && session?.busy == true) return drop(this)
                fast = null
                fastUp = false
                control = bluetooth
                noRoutes(old)
                thread(isDaemon = true) { old.close() }
                showReady()
            }
            val n = invite.attempt
            attempt = n
            gaveUpWifi = false
            wifi.close()
            wifi.join(
                invite,
                onJoined = { s -> if (current(n)) openFast(s, Protocol.unhex(invite.key), false) else closeQuietly(s) },
                onFail = { if (current(n)) wifiFailed(n) },
            )
        }

        private fun openFast(s: Streams, key: ByteArray, first: Boolean) {
            again = s.again
            fast = Pipe(s, Handshake.fromKey(key, first), WIFI_CHUNK, this, quietMs).also { it.start() }
        }

        private fun wifiReady() {
            fastUp = true
            if (canSpread) {
                lanes.add(fast!!, main = true)
                spread()
            }
            useBest()
            showReady()
        }

        private fun wifiFailed(n: Int) {
            control.post(WIFI_FAILED, byteArrayOf(n.toByte()))
            startWifi(n + 1)
        }

        private fun wifiLost() {
            showReady()
            if (wifiRestarts++ < 3) startWifi(0) else startWifi(WIFI_ATTEMPTS)
        }

        // --- Files -------------------------------------------------------------------------

        override fun send(bytes: ByteArray) = control.post(SESSION, bytes)

        /** Goes up to stop the file that is on its way. */
        private val stops = AtomicInteger()

        override fun stopSending() {
            stops.incrementAndGet()
            // Also for a file that is already in line completely, or the other phone would keep waiting for the rest.
            if (!ending) sizes.keys.toList().forEach {
                sizes -= it
                lanes.forget(it)
                control.post(WHOLE, ByteBuffer.allocate(16).putLong(it).putLong(-1).array())
            }
        }

        override fun stopReceiving() {
            // Cut short by the connection. The rest may still come.
            if (far && ending) return
            // The rest of a file can still be on its way. It is read and thrown away.
            incoming.values.forEach { it.unwanted = true }
        }

        /** What came before the connection dropped is there already, so there has to be room only for the rest. */
        override fun room() = if (!free()) Transport.BUSY else disk.room + if (far) disk.inbox.listFiles { f -> f.name.endsWith(PART) }.orEmpty().sumOf { it.length() } else 0

        override fun sendFile(id: Long, chosen: OutFile) {
            val stop = stops.get()
            val head = ByteBuffer.allocate(8).putLong(id).array()
            var file = chosen
            var input: InputStream? = null
            if (!direct && holdUntil == 0L) {
                holdUntil = System.nanoTime() + holdMs * 1_000_000
                hurryWifi()
            }
            sender.execute {
                var pipe = control
                var total = 0L
                var reportedAt = 0L
                val ok = try {
                    // Something small is there sooner than Wi-Fi would be.
                    while (!direct && file.size > SMALL && control === bluetooth && !gaveUpWifi && stops.get() == stop && System.nanoTime() < holdUntil) Thread.sleep(20)
                    pipe = control
                    carrying = pipe
                    input = runCatching { disk.open(file.ref) }.getOrNull()
                    val facts = input?.let { disk.look(file.ref, it) }
                    if (facts != null && facts.size >= 0) file = file.copy(size = facts.size)
                    pipe.write(SESSION, Protocol.encode(file.meta(id, facts?.changed ?: 0)))
                    if (far) {
                        total = begin(pipe, id, file, stop)
                        if (total != KNOWN && canSpread) return@execute inPieces(pipe, id, file, input, facts, total, stop)
                        if (total == KNOWN) return@execute main { if (conn === this) session?.run { onSentBytes(id, file.size); onSent(id, true) } }
                    }
                    val from = input ?: throw java.io.IOException("can't open")
                    if (!far && canSpread && file.size >= SPLIT && pipe in lanes) {
                        pipe.write(BEGIN, beginning(id, 0, file, ByteArray(16)))
                        return@execute inPieces(pipe, id, file, input, facts, 0, stop)
                    }
                    if (total > 0) skip(from, total)
                    var buffer = ByteArray(pipe.chunk)
                    while (true) {
                        val best = control
                        if (best !== pipe && (total == 0L || canFollow)) {
                            if (total > 0) best.write(RESUME, ByteBuffer.allocate(16).putLong(id).putLong(total).array())
                            pipe = best
                            carrying = pipe
                            buffer = ByteArray(pipe.chunk)
                        }
                        // Never more than was said, even if it grows in the meantime.
                        val n = from.read(buffer, 0, if (file.size < 0) buffer.size else minOf(buffer.size.toLong(), file.size - total).toInt())
                        if (n <= 0) break
                        if (stops.get() != stop) throw java.io.IOException("cancelled")
                        pipe.write(CHUNK, head, buffer, n)
                        total += n
                        val t = now()
                        if (t - reportedAt > REPORT_MS) {
                            reportedAt = t
                            val sent = total
                            main { if (conn === this) session?.onSentBytes(id, sent) }
                        }
                    }
                    same(file, facts, from, total)
                    true
                } catch (_: Exception) {
                    false
                } finally {
                    runCatching { input?.close() }
                }
                if (!ok) main { if (conn === this) session?.onUnread(id) }
                val told = runCatching { pipe.write(END, head + (if (ok) 1 else 0).toByte()) }.isSuccess
                // The connection broke. That says nothing about the file, so end it, and let that sort it out.
                if (!told) return@execute pipe.close()
                carrying = null
                main {
                    if (conn === this) {
                        if (ok) session?.onSentBytes(id, total)
                        session?.onSent(id, ok)
                    }
                }
            }
        }

        /** A file that was changed while it was being read is neither the old one nor the new one. */
        private fun same(file: OutFile, facts: Facts?, open: InputStream, read: Long) {
            if (file.size >= 0 && read != file.size || facts != null && disk.look(file.ref, open) != facts) throw java.io.IOException("changed in the meantime")
        }

        /** What a file goes by on the other side while only part of it is there. */
        private fun nameOf(file: OutFile): String =
            generateSequence(1) { it + 1 }.map { key(file, it) }.first { names.getOrPut(it) { file.tag } == file.tag }

        /** Says which file comes now, and returns how much of it the other phone already has. */
        private fun begin(pipe: Pipe, id: Long, file: OutFile, stop: Int): Long {
            val there = runCatching { have.get(60, TimeUnit.SECONDS) }.getOrDefault(Have(emptyMap(), emptySet()))
            val name = nameOf(file)
            val from = if (file.tag != 0L && file.tag in there.saved) KNOWN else there.parts[name]?.let { (bytes, theirs) ->
                // It has to be the same file up to there, and not another one with the same name.
                bytes.takeIf { it in 1..file.size && stops.get() == stop }
                    ?.takeIf { disk.open(file.ref)?.use { i -> hash(i, bytes) } == bytes to theirs }
            } ?: 0
            pipe.write(BEGIN, beginning(id, from, file, Protocol.unhex(name)))
            return from
        }

        private fun beginning(id: Long, from: Long, file: OutFile, name: ByteArray) =
            ByteBuffer.allocate(49).putLong(id).putLong(from).putLong(file.size).putLong(file.tag).put(name).put(if (canSpread) 1 else 0).array()

        /** Hands a file to the routes, piece by piece. Returns when they have all of it, so that the next one can follow. */
        private fun inPieces(pipe: Pipe, id: Long, file: OutFile, open: InputStream?, facts: Facts?, from: Long, stop: Int) {
            sizes[id] = from to file.size
            val wanted = { stops.get() == stop }
            var at = from
            val ok = runCatching {
                val input = open ?: throw java.io.IOException("can't open")
                if (from > 0) skip(input, from)
                // Never more than was said, even if it grows in the meantime.
                while (at != file.size) {
                    val buffer = ByteArray(if (file.size < 0) pieceSize else minOf(pieceSize.toLong(), file.size - at).toInt())
                    var n = 0
                    while (n < buffer.size) {
                        val got = input.read(buffer, n, buffer.size - n)
                        if (got < 0) break
                        n += got
                    }
                    if (n == 0) break
                    if (!lanes.put(id, at, buffer, n, wanted)) throw java.io.IOException("not wanted any more")
                    at += n
                    if (n < buffer.size) break
                }
                same(file, facts, input, at)
            }.isSuccess
            if (!ok) {
                lanes.forget(id)
                main { if (conn === this) session?.onUnread(id) }
            }
            val whole = ByteBuffer.allocate(16).putLong(id).putLong(if (ok) at else -1).array()
            // In line behind the message that it was cancelled, or the other phone would think that it failed.
            if (!ok && !wanted()) control.post(WHOLE, whole)
            else if (runCatching { pipe.write(WHOLE, whole) }.isFailure) return pipe.close()
            main {
                if (conn === this) {
                    if (ok && at == from) session?.onSentBytes(id, at)
                    session?.onSent(id, ok)
                }
            }
        }

        /** What the other phone has is what counts, not what went into Tor. */
        private var shownAt = 0L
        private fun onConfirmed(id: Long, bytes: Long) {
            val (from, size) = sizes[id] ?: return
            val t = now()
            if (from + bytes < size && t - shownAt < REPORT_MS) return
            shownAt = t
            if (from + bytes >= size) {
                sizes -= id
                lanes.forget(id)
            }
            main { if (conn === this) session?.onSentBytes(id, from + bytes) }
        }

        // --- Routes ------------------------------------------------------------------------

        /** This much is on its way, or will be when the other person says yes. */
        fun expect(bytes: Long) {
            left = bytes
            if (bytes < if (far) WORTH_IT else NEAR_WORTH_IT) return
            usedAt = now()
            spread()
            if (session?.busy == true) straighten()
        }

        /** Opens more routes while there is a lot to do. The phone that calls takes care of that for both. */
        private fun spread() {
            if (!canSpread || !trusted || now() - usedAt > IDLE_MS / 3) return
            val call = call ?: return
            if (!far && (failures > MOST_FAILURES || !direct && !fastUp)) return
            // The shorter way does it all, once it has shown that it works.
            if (short.any { lanes.carried(it) + (pieces[it] ?: 0) > PROVEN }) return
            if (far && !comparing) {
                comparing = true
                compare()
            }
            while (lanes.count + opening.get() < 1 + extra) {
                val beside = again
                opening.incrementAndGet()
                thread(name = "filex-lane-call", isDaemon = true) {
                    val made = runCatching {
                        val id = Protocol.hex(Handshake.random(16))
                        val key = Handshake.random(32)
                        val ready = CompletableFuture<Unit>().also { laneReady[id] = it }
                        control.post(LANE, Protocol.unhex(id) + key)
                        try {
                            ready.get(40, TimeUnit.SECONDS)
                        } finally {
                            laneReady -= id
                        }
                        val s = call(laneNumbers.incrementAndGet())
                        runCatching { s.output.write(LANE_MAGIC + Protocol.unhex(id)); s.output.flush() }.onFailure { s.close() }.getOrThrow()
                        s to key
                    }.getOrNull()
                    if (made == null) Thread.sleep(3_000)
                    main {
                        opening.decrementAndGet()
                        if (made == null) failures++
                        // The network that it belongs to may be gone by now.
                        if (made != null && again !== beside) closeQuietly(made.first) else if (made != null) openLane(made.first, made.second, true) else if (conn === this) spread()
                    }
                }
            }
        }

        /** Over Wi-Fi, they end with the connection that they were opened beside. */
        private fun noRoutes(beside: Pipe) {
            again = null
            lanes.remove(beside)
            pieces.keys.toList().let { all -> thread(isDaemon = true) { all.forEach { it.close() } } }
        }

        /** Whether that's one of the extra connections that this one has asked for. */
        fun awaits(id: String) = laneKeys.containsKey(id)

        private fun onLaneNews(data: ByteArray) {
            if (data.size < 16) return
            val id = Protocol.hex(data.copyOf(16))
            if (data.size == 48 && call == null) {
                if (laneKeys.size > 50) laneKeys.clear()
                laneKeys[id] = data.copyOfRange(16, 48)
                control.post(LANE, data.copyOf(16))
            } else {
                laneReady[id]?.complete(Unit)
            }
        }

        fun onLane(id: String, s: Streams) {
            val key = laneKeys.remove(id) ?: return closeQuietly(s)
            openLane(s, key, false)
        }

        private fun openLane(s: Streams, key: ByteArray, first: Boolean, isShort: Boolean = false) {
            if (conn !== this || if (isShort) short.size >= SHORT * 2 else lanes.count > extra * 2) return closeQuietly(s)
            val pipe = Pipe(s, Handshake.fromKey(key, first), pieceSize, this, quietMs)
            if (isShort) short += pipe
            pieces[pipe] = 0
            pipe.start()
            lanes.add(pipe)
            closeWhenIdle(pipe)
        }

        // --- The shorter way ---------------------------------------------------------------

        /** The routes that go straight to the other device. */
        private val short = LinkedHashSet<Pipe>()
        private var theyGoStraight = false
        private var straightTries = 0
        /** Which attempt this is, so that what an earlier one made can be thrown away. */
        private var straightRound = 0
        private var straightAt = 0L
        private var opened: Straight.Door? = null
        private var doorKeys = HashMap<String, ByteArray>()

        fun tellStraight() {
            if (!far || straight == null) return
            val on = goesStraight()
            control.post(STRAIGHT, byteArrayOf(0, if (on) 1 else 0))
            if (!on) endStraight() else straightTries = 0
        }

        /** Asks for a way in here, while there's enough on its way to be worth it, and tells the other device where that is. */
        private fun straighten() {
            val way = straight ?: return
            if (!far || !trusted || !theyGoStraight || !goesStraight() || short.isNotEmpty() || opened != null) return
            if (left < WORTH_STRAIGHT || straightTries >= MOST_STRAIGHT || now() < straightAt) return
            straightTries++
            straightAt = now() + STRAIGHT_AGAIN_MS
            val round = ++straightRound
            thread(name = "filex-straight", isDaemon = true) {
                val door = runCatching { way.open { s -> main { greet(s, round) } } }.getOrNull() ?: return@thread
                main {
                    if (conn !== this || round != straightRound || !goesStraight() || short.isNotEmpty()) return@main door.close()
                    opened = door
                    val keys = List(SHORT) { Protocol.hex(Handshake.random(16)) to Handshake.random(32) }
                    doorKeys = HashMap(keys.toMap())
                    control.post(STRAIGHT, byteArrayOf(1) + JSONObject().put("a", door.address).put("k", JSONArray(keys.map { it.first + Protocol.hex(it.second) })).toString().toByteArray())
                    // Nobody came, so it's shut again.
                    later(STRAIGHT_AGAIN_MS) {
                        if (round == straightRound && doorKeys.size == SHORT) {
                            opened = null
                            doorKeys.clear()
                            thread(isDaemon = true) { door.close() }
                        }
                    }
                }
            }
        }

        /** Anyone on the internet can knock, so whoever doesn't know the word at once is shown out without one. */
        private fun greet(s: Streams, round: Int) {
            if (conn !== this || round != straightRound || doorKeys.isEmpty() || knocking >= MOST_KNOCKING) return closeQuietly(s)
            knocking++
            thread(name = "filex-knock", isDaemon = true) {
                val tooLong = Pipe.timer.schedule({ closeQuietly(s) }, 8, TimeUnit.SECONDS)
                val id = runCatching {
                    val said = ByteArray(LANE_MAGIC.size + 16).also { java.io.DataInputStream(s.input).readFully(it) }
                    Protocol.hex(said.copyOfRange(LANE_MAGIC.size, said.size)).takeIf { said.copyOf(LANE_MAGIC.size).contentEquals(LANE_MAGIC) }
                }.getOrNull()
                tooLong.cancel(false)
                main {
                    knocking--
                    val key = id?.takeIf { round == straightRound }?.let(doorKeys::remove)
                    if (key == null) closeQuietly(s) else openLane(s, key, false, isShort = true)
                    showStraight()
                }
            }
        }
        private var knocking = 0

        private fun onStraight(data: ByteArray) {
            if (!far || straight == null || data.size < 2) return
            if (data[0].toInt() == 0) {
                theyGoStraight = data[1].toInt() == 1
                if (theyGoStraight) straighten() else endStraight()
                return
            }
            if (data[0].toInt() != 1 || !goesStraight() || short.isNotEmpty()) return
            val (address, keys) = runCatching {
                val j = JSONObject(String(data, 1, data.size - 1))
                val k = j.getJSONArray("k")
                j.getString("a") to List(minOf(k.length(), SHORT)) { k.getString(it) }.map { it.take(32) to Protocol.unhex(it.drop(32)).also { key -> check(key.size == 32) } }
            }.getOrNull() ?: return
            thread(name = "filex-straight-call", isDaemon = true) {
                for ((id, key) in keys) {
                    val s = runCatching {
                        straight.dial(address).also { s -> runCatching { s.output.write(LANE_MAGIC + Protocol.unhex(id)); s.output.flush() }.onFailure { s.close() }.getOrThrow() }
                    }.getOrNull() ?: break
                    main {
                        if (goesStraight()) openLane(s, key, true, isShort = true) else closeQuietly(s)
                        showStraight()
                    }
                }
            }
        }

        private fun showStraight() {
            if (conn === this) events.onStraight(short.isNotEmpty())
        }

        /** Shuts the way in and hangs up. Whatever was on its way goes through Tor. */
        private fun endStraight(again: Boolean = false) {
            straightRound++
            doorKeys.clear()
            opened?.let { d -> thread(isDaemon = true) { d.close() } }
            opened = null
            val all = short.toList()
            short.clear()
            if (all.isNotEmpty()) thread(isDaemon = true) { all.forEach { it.close() } }
            events.onStraight(false)
            if (again) later(STRAIGHT_AGAIN_MS) { if (conn === this && session?.busy == true) straighten() }
        }

        /** Routes that nobody uses would only cost battery. */
        private fun closeWhenIdle(pipe: Pipe): Unit = later(IDLE_MS) {
            if (conn !== this || !pieces.containsKey(pipe)) return@later
            if (now() - usedAt >= IDLE_MS - 1_000) thread(isDaemon = true) { pipe.close() } else closeWhenIdle(pipe)
        }

        /** Some routes through Tor are much slower than others. While there's a lot left, the slowest makes way for a new one. */
        private fun compare(): Unit = later(COMPARE_MS) {
            if (conn !== this) return@later
            if (now() - usedAt > IDLE_MS / 3) {
                comparing = false
                swaps = 0
                return@later counts.clear()
            }
            val all = pieces.entries.associate { (p, n) -> p to n + lanes.carried(p) }
            val news = all.mapNotNull { (p, n) -> counts[p]?.let { p to n - it } }
            counts.clear()
            counts += all
            val slow = news.minByOrNull { it.second }
            if (short.any { (all[it] ?: 0) > PROVEN }) {
                // What the others still had on their way goes once more, over the shorter one.
                val long = pieces.keys - short
                thread(isDaemon = true) { long.forEach { it.close() } }
            } else if (slow != null && left > MUCH && swaps < MOST_SWAPS && news.size >= EXTRA && slow.second * 3 * news.size < news.sumOf { it.second }) {
                swaps++
                thread(isDaemon = true) { slow.first.close() }
            }
            compare()
        }

        // --- What's there already ----------------------------------------------------------

        private var theySkip = false
        /** Whether it's known by now what the other device can do, and what the person there wants. */
        private var introduced = false
        private var onIntroduced: (() -> Unit)? = null
        override val checks get() = theySkip || !introduced

        private fun introduced() {
            introduced = true
            onIntroduced?.let { f -> onIntroduced = null; f() }
        }

        /** One time that this device asks. The other one says when its files were last changed, and only looks inside them if that's different. */
        private inner class Look(val number: Int, val files: List<OutFile>, val done: (Set<Int>?) -> Unit) {
            /** By the number of the file, and which of those with its name it is. */
            val times = ConcurrentHashMap<Int, Map<Int, Long>>()
            val sums = ConcurrentHashMap<Pair<Int, Int>, CompletableFuture<String>>()
            /** How many of them the other device still has to look for. */
            var left = files.size
            var heardAt = now()
            fun over() = look !== this || conn !== this@Conn
            fun end(there: Set<Int>?) = main {
                if (over()) return@main
                look = null
                done(there)
            }
        }
        @Volatile private var look: Look? = null
        private var looks = 0

        override fun check(files: List<OutFile>, parcel: String, done: (Set<Int>?) -> Unit) {
            val l = Look(++looks, files, done).also { look = it }
            if (introduced) return check(l, parcel)
            onIntroduced = { if (!l.over()) check(l, parcel) }
            // Very old versions say nothing about it.
            later(3_000) { if (conn === this && !introduced) introduced() }
        }

        private fun check(l: Look, parcel: String) {
            if (!theySkip) return l.end(emptySet())
            val files = l.files
            for ((n, some) in files.chunked(BATCH).withIndex()) {
                val list = JSONArray(some.map { f ->
                    val m = f.meta(0)
                    JSONObject().put("n", m.name).put("m", m.mime).put("s", m.size).apply { if (m.dir.isNotEmpty()) put("d", m.dir).put("a", m.album); if (m.place.isNotEmpty()) put("p", m.place) }
                })
                control.post(THERE, byteArrayOf(ASK) + JSONObject().put("r", l.number).put("i", n * BATCH).put("p", parcel).put("f", list).toString().toByteArray())
            }
            patience(l)
        }

        /** Without an answer, everything goes, like it always did. Reading what's inside can take as long as it needs. */
        private fun patience(l: Look): Unit = later(5_000) {
            if (l.over() || l.left <= 0) return@later
            if (now() - l.heardAt > 60_000) l.end(emptySet()) else patience(l)
        }

        override fun stopChecking() {
            look = null
            control.post(THERE, byteArrayOf(STOPS, 0))
        }

        /** Until when the other device can be expected to be comparing files. What it sends after that says so itself. */
        private var looksUntil = 0L
        val theyLook get() = now() < looksUntil

        /** The files that the other device asked about, for when it wants to know what's in them. */
        private var answered = 0 to HashMap<Int, List<There>>()

        private fun onThere(data: ByteArray) {
            if (data[0] == SKIPS) {
                theySkip = data[1].toInt() == 1
                return
            }
            if (data[0] == STOPS) {
                looksUntil = 0
                return
            }
            val j = runCatching { JSONObject(String(data, 1, data.size - 1)) }.getOrNull() ?: return
            val round = j.optInt("r")
            when (data[0]) {
                ASK -> {
                    // Whoever has to be let in first doesn't get to know what's here before that.
                    if (far && asks() && j.optString("p").let { it !in agreed && it !in expected } || !disk.skips) return control.post(THERE, byteArrayOf(ANSWER) + JSONObject().put("r", round).put("w", true).toString().toByteArray())
                    val from = j.optInt("i")
                    val all = j.optJSONArray("f") ?: return
                    val metas = List(minOf(all.length(), BATCH)) { n ->
                        val f = all.getJSONObject(n)
                        allowed(Msg.Meta(0, Protocol.safeName(f.optString("n")), f.optString("m"), f.optLong("s", -1), Protocol.safePath(f.optString("d")), f.optBoolean("a"), place = f.optString("p")))
                    }
                    looksUntil = now() + LOOKS_MS
                    if (answered.first != round) answered = round to HashMap()
                    val keep = answered.second
                    saver.execute {
                        val found = runCatching { disk.there(metas, first = from == 0) }.getOrDefault(emptyList())
                        val times = JSONArray()
                        found.forEachIndexed { n, all -> all.take(MOST_ALIKE).forEachIndexed { k, t -> times.put(JSONArray(listOf(from + n, k, t.time))) } }
                        main {
                            if (conn !== this) return@main
                            found.forEachIndexed { n, all -> if (all.isNotEmpty()) keep[from + n] = all }
                            control.post(THERE, byteArrayOf(ANSWER) + JSONObject().put("r", round).put("c", metas.size).put("t", times).toString().toByteArray())
                        }
                    }
                }
                ANSWER -> look?.takeIf { it.number == round }?.let { l ->
                    if (j.optBoolean("w")) return l.end(null)
                    l.heardAt = now()
                    val times = j.optJSONArray("t") ?: JSONArray()
                    for (n in 0 until times.length()) times.optJSONArray(n)?.let { l.times.merge(it.optInt(0), mapOf(it.optInt(1) to it.optLong(2)), Map<Int, Long>::plus) }
                    l.left -= j.optInt("c").coerceAtLeast(1)
                    if (l.left <= 0) sender.execute { compare(l) }
                }
                INSIDE -> {
                    val which = j.optJSONArray("x") ?: return
                    val here = answered.takeIf { it.first == round }?.second ?: return
                    val some = List(which.length()) { which.optInt(it) }.mapNotNull { n -> here[n]?.let { n to it } }
                    looksUntil = now() + LOOKS_MS
                    saver.execute {
                        for ((n, all) in some) for ((k, t) in all.take(MOST_ALIKE).withIndex()) {
                            if (conn !== this || answered.first != round) return@execute
                            val sum = runCatching { t.open()!!.use { hash(it, Long.MAX_VALUE).second.hex } }.getOrDefault("")
                            main { if (theyLook) looksUntil = now() + LOOKS_MS }
                            control.post(THERE, byteArrayOf(SUM) + JSONObject().put("r", round).put("i", n).put("k", k).put("h", sum).toString().toByteArray())
                        }
                    }
                }
                SUM -> look?.takeIf { it.number == round }?.let { l ->
                    l.heardAt = now()
                    l.sums.getOrPut(j.optInt("i") to j.optInt("k")) { CompletableFuture() }.complete(j.optString("h"))
                }
            }
        }

        /** Whether it's really the same file. The same date is enough. If that differs, it depends on what's inside. */
        private fun compare(l: Look) {
            val there = HashSet<Int>()
            val unsure = ArrayList<Int>()
            for ((n, times) in l.times.toSortedMap()) {
                if (l.over()) return
                val f = l.files.getOrNull(n) ?: continue
                val facts = runCatching { disk.open(f.ref)?.use { disk.look(f.ref, it) } }.getOrNull()
                if (facts != null && facts.size != f.size) continue
                if (facts != null && facts.changed > 0 && times.values.any { it > 0 && kotlin.math.abs(it - facts.changed) <= 2_000 }) there += n else unsure += n
            }
            if (unsure.isNotEmpty()) control.post(THERE, byteArrayOf(INSIDE) + JSONObject().put("r", l.number).put("x", JSONArray(unsure)).toString().toByteArray())
            for (n in unsure) {
                val f = l.files[n]
                val mine = runCatching { disk.open(f.ref)?.use { hash(it, Long.MAX_VALUE) } }.getOrNull()
                for (k in l.times.getValue(n).keys) {
                    val answer = l.sums.getOrPut(n to k) { CompletableFuture() }
                    var theirs: String? = null
                    while (theirs == null && !l.over()) theirs = runCatching { answer.get(500, TimeUnit.MILLISECONDS) }.getOrNull()
                    if (l.over()) return
                    if (mine != null && mine.first == f.size && mine.second.hex == theirs) there += n
                }
            }
            l.end(there)
        }

        /** Only where this device lets that one put things. */
        private fun allowed(meta: Msg.Meta) = if (meta.place.isEmpty() || meta.place in picked || peerId?.let(peers::spots).orEmpty().any { it.id == meta.place }) meta else meta.copy(place = "")

        override fun save(id: Long, meta: Msg.Meta, done: (Boolean) -> Unit) {
            val file = arrived.remove(id) ?: return done(false)
            val tag = tags.remove(id) ?: meta.tag
            val sure = allowed(meta)
            saver.execute {
                // Asked again right here, because when it came for the second time, the first one may still have been on its way to its place.
                val ok = saves.once(tag) {
                    runCatching { disk.save(file, sure) }.getOrDefault(false).also { ok ->
                        if (ok && tag != 0L && far) runCatching { File(disk.inbox, TAGS).appendText("$tag\n") }
                    }
                }
                file.delete()
                main { if (conn === this) done(ok) }
            }
        }

        override fun discard(id: Long) {
            arrived.remove(id)?.delete()
        }
    }

    /** [parts] are files that were cut short: how much is there, and the SHA-256 of that much. */
    private class Have(val parts: Map<String, Pair<Long, Digest>>, val saved: Set<Long>)
    private data class Digest(val hex: String)

    private fun decodeHave(b: ByteArray) = runCatching {
        val j = JSONObject(String(b))
        val parts = j.getJSONArray("p")
        val saved = j.getJSONArray("s")
        Have(
            List(parts.length()) { parts.getJSONObject(it) }.associate { it.getString("k") to (it.getLong("b") to Digest(it.getString("h"))) },
            List(saved.length()) { saved.getLong(it) }.toSet(),
        )
    }.getOrDefault(Have(emptyMap(), emptySet()))

    /** What a file is called while only part of it is there. */
    private fun key(f: OutFile, n: Int) = Protocol.hex(
        MessageDigest.getInstance("SHA-256").digest(("${f.dir}/${f.name}\n${f.size}" + if (n > 1) "\n$n" else "").toByteArray()).copyOf(16),
    )

    /** The SHA-256 of the first [most] bytes, with how many there were. */
    private fun hash(input: InputStream, most: Long): Pair<Long, Digest> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 16)
        var n = 0L
        while (n < most) {
            val got = input.read(buffer, 0, minOf(buffer.size.toLong(), most - n).toInt())
            if (got < 0) break
            digest.update(buffer, 0, got)
            n += got
        }
        return n to Digest(Protocol.hex(digest.digest()))
    }

    private fun skip(input: InputStream, bytes: Long) {
        val buffer = ByteArray(1 shl 16)
        var left = bytes
        while (left > 0) {
            val got = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
            if (got < 0) throw java.io.IOException("shorter than before")
            left -= got
        }
    }

    private val laneNumbers = AtomicInteger()

    private fun encode(i: Invite) = JSONObject().put("a", i.attempt).put("n", i.network).put("p", i.password)
        .put("o", i.port).put("k", i.key).apply { if (i.wide) put("w", true) }.toString().toByteArray()

    private fun encode(s: Stage) = JSONObject().put("c", s.count).put("b", s.bytes).put(
        "i",
        JSONArray(s.items.take(MAX_ITEMS).map { JSONObject().put("n", it.name.take(60)).put("m", it.mime.take(80)).put("x", it.count) }),
    ).put("g", JSONArray(s.glow)).toString().toByteArray()

    private fun decodeStage(b: ByteArray) = runCatching {
        val j = JSONObject(String(b))
        val items = j.getJSONArray("i")
        Stage(
            j.getInt("c").coerceIn(1, MOST_FILES_AT_ONCE), j.getLong("b").coerceAtLeast(0),
            List(items.length().coerceAtMost(MAX_ITEMS)) { n ->
                items.getJSONObject(n).let { Stage.Item(Protocol.safeName(it.getString("n")), it.getString("m"), it.optInt("x").coerceAtLeast(0)) }
            },
            j.optJSONArray("g")?.takeIf { it.length() == 4 }?.let { g -> List(4) { g.getInt(it) } }.orEmpty(),
        )
    }.getOrNull()

    private fun decodeSpots(b: ByteArray) = runCatching {
        val j = JSONArray(String(b))
        List(j.length().coerceAtMost(MOST_SPOTS)) { j.getJSONObject(it) }.map { Spot(it.getString("i").take(20), Protocol.safeName(it.getString("n")).take(40)) }
    }.getOrNull()

    private fun decode(b: ByteArray) = runCatching {
        val j = JSONObject(String(b))
        Invite(j.getInt("a"), j.getString("n"), j.getString("p"), j.getInt("o"), j.getString("k"), j.optBoolean("w"))
            .takeIf { it.attempt in 0 until WIFI_ATTEMPTS && it.port in 1..65535 && it.key.length == 64 }
    }.getOrNull()

    companion object {
        /** How a connection starts that belongs to one that is already there. A new one starts with "FILEX1". */
        val LANE_MAGIC = "FILEXL".toByteArray()

        /** Finds out whether this is a new connection, or one more for one that's there. Calls [then] on a thread of its own. */
        fun sort(s: Streams, seconds: Long = 15, then: (lane: String?, Streams) -> Unit) {
            thread(name = "filex-sort", isDaemon = true) {
                val tooLong = Pipe.timer.schedule({ thread(isDaemon = true) { runCatching { s.close() } } }, seconds, TimeUnit.SECONDS)
                val sorted = runCatching {
                    val inp = java.io.DataInputStream(s.input)
                    val start = ByteArray(LANE_MAGIC.size).also(inp::readFully)
                    if (start.contentEquals(LANE_MAGIC)) Protocol.hex(ByteArray(16).also(inp::readFully)) to s
                    else null to Streams(java.io.SequenceInputStream(start.inputStream(), s.input), s.output, s.close)
                }
                tooLong.cancel(false)
                sorted.onSuccess { (lane, streams) -> then(lane, streams) }.onFailure { runCatching { s.close() } }
            }
        }

        /** How many files are shown as cards. */
        const val MAX_ITEMS = 5
        private const val MAX_PREVIEW = 200_000
        private const val STAGE = 9
        private const val PREVIEW = 10
        private const val DRAG = 11
        private const val CLIP = 12
        private const val RESTING = 13
        private const val MAX_CLIP = 900_000
        fun tooLong(text: String) = text.length > MAX_CLIP || text.toByteArray().size > MAX_CLIP

        /** Once a minute is enough to notice that a phone has gone, and lets it sleep in between. */
        private const val REST_BEAT_MS = 60_000L
        private const val REST_QUIET_MS = 150_000L
        private const val INTRO = 1
        private const val SESSION = 2
        private const val NAME = 3
        private const val WIFI_INVITE = 4
        private const val WIFI_FAILED = 5
        private const val WIFI_AGAIN = 6
        private const val CHUNK = 7
        private const val END = 8
        /** What the sender can do, for phones with different versions. */
        private const val ABLE = 14
        private const val RESUME = 15
        /** Only between phones that are far apart. */
        private const val HAVE = 16
        private const val BEGIN = 17
        private const val PIECE = 18
        private const val GOT = 19
        private const val WHOLE = 20
        private const val LANE = 21
        private const val SPOTS = 22
        private const val MOST_SPOTS = 30
        /** About new versions of Filex. See [Updates]. */
        private const val UPDATE = 23
        /** About pairing with others. See [Introducer]. */
        private const val HELLO = 27
        /** About getting files. See [Finder]. */
        private const val FINDS = 28
        /** Which files are there already. */
        private const val THERE = 26
        private const val SKIPS: Byte = 0
        private const val STOPS: Byte = 6
        /** How long the other device may take for a file after this one is done with it. */
        private const val LOOKS_MS = 60_000L
        private const val ASK: Byte = 1
        private const val ANSWER: Byte = 2
        private const val INSIDE: Byte = 3
        private const val SUM: Byte = 4
        private const val BATCH = 200
        private const val MOST_ALIKE = 5
        /** Pictures and files from the clipboard. See [Carrier]. */
        private const val GOODS = 25
        private const val KNOWN = -1L
        /** How many routes besides the first. More than this hardly makes it any faster. */
        private const val EXTRA = 6
        private const val NEAR_EXTRA = 8
        private const val WORTH_IT = 1_000_000L
        private const val NEAR_WORTH_IT = 8_000_000L
        private const val MOST_FAILURES = 20
        /** Smaller files go in one piece over Wi-Fi. */
        private const val SPLIT = 1_000_000L
        private const val IDLE_MS = 30_000L
        /** About the shorter way, see [Straight]. */
        private const val STRAIGHT = 24
        /**
         * Connections at once over the shorter way, because each of them slows down a lot whenever something gets lost. Both
         * devices may let the other one in at the same moment, and then it's twice as many. If they each hung up on what's too
         * many, they could end up with none.
         */
        private const val SHORT = 4
        /** Asking the router takes a few seconds, and by then anything smaller has nearly arrived. */
        private const val WORTH_STRAIGHT = 8_000_000L
        private const val MOST_STRAIGHT = 5
        private const val STRAIGHT_AGAIN_MS = 30_000L
        /** How many pieces it takes to be sure of it. */
        private const val PROVEN = 40L
        private const val MOST_KNOCKING = 8
        private const val COMPARE_MS = 6_000L
        private const val MUCH = 15_000_000L
        private const val MOST_SWAPS = 10
        private const val PART = ".part"
        /** Remembers what has been saved. */
        const val TAGS = "saved"
        private const val KEEP_MS = 7 * 24 * 60 * 60 * 1000L
        private const val MOST_PARTS = 20
        private const val FAR_REST_BEAT_MS = 150_000L
        /** Even a slow route through Tor answers sooner than this. */
        private const val CHECK_MS = 10_000L

        private const val FAR_CHUNK = 16 * 1024
        private const val BLUETOOTH_CHUNK = 4 * 1024
        private const val WIFI_CHUNK = 256 * 1024
        private const val WIFI_ATTEMPTS = 4
        private const val WIFI_PATIENCE_MS = 45_000L
        private const val WIFI_REST_MS = 20_000L
        private const val SMALL = 200_000L
        private const val REPORT_MS = 80L
    }
}

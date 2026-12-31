package app.filex

import app.filex.core.Disk
import app.filex.core.Handshake
import app.filex.core.Link
import app.filex.core.LinkState
import app.filex.core.NoWifi
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Peers
import app.filex.core.Pipe
import app.filex.core.Progress
import app.filex.core.Protocol
import app.filex.core.Radio
import app.filex.core.Stage
import app.filex.core.Straight
import app.filex.core.Streams
import app.filex.core.Trust
import app.filex.core.marked
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.SequenceInputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Why there's no way out to the internet: the time on this device is wrong, or the network lets nothing through. */
enum class Trouble { CLOCK, BLOCKED }

/** A private way from one phone to another over the internet. */
interface Node {
    /** Why it isn't open yet, once that's clear. */
    val trouble: Trouble? get() = null

    /** Opens the way, or closes it. [onProgress] hears on any thread how far that is, and when there's [trouble]. It's open at 100. */
    fun open(onProgress: (Int) -> Unit)
    fun close()

    /** Forgets the ways to others, which may be out of date. What's connected stays connected. */
    fun forget() = Unit

    /** Waits until it makes sense to call again, after a call that didn't get through. */
    fun await() = Unit

    /** Filex is closing, so whatever this started has to go too. */
    fun quit() = Unit

    /** Answers at the address that belongs to [seed]. Takes a moment. */
    fun host(seed: ByteArray, onStreams: (Streams) -> Unit): AutoCloseable

    /** Calls an address, and gives up after so many [seconds]. Every [lane] takes a way of its own through the network. */
    fun dial(address: String, seconds: Long, lane: Int = 0): Streams
}

/** Files on their way to someone far away. They wait here until the connection is there and the person says yes. */
class Parcel(files: List<OutFile>, val stage: Stage, val previews: Map<Int, ByteArray> = emptyMap(), val id: String = Protocol.hex(Handshake.random(8)),
    /** Hears which ones didn't get there. Whoever listens keeps them safe, so they don't go on the [Shelf], and it only goes once. */
    private val over: ((left: List<OutFile>) -> Unit)? = null,
) {
    internal val watched get() = over != null
    internal fun end(left: List<OutFile>) { over?.invoke(left) }

    /** What still has to go. */
    var files = files.map(OutFile::marked)
        internal set
    /** False while it's still being put on the [Shelf]. */
    internal var ready = true
    /** What the [Shelf] made of it. */
    @Volatile internal var kept: List<OutFile>? = null
    /** Filex was closed in the meantime, so this is over if it can't be kept. */
    internal var orLost = false
    /** Whether it only waits for as long as Filex is open, because there's no room to keep it. */
    var loose = false
        internal set
    /** Whether the other person is looking at the question right now. */
    var asked = false
        internal set
    /** Why some of it didn't get there. It waits for the person to try again, and lets others go first. */
    @Volatile var stuck: Progress? = null
        internal set
    /** Whether the question is known to have got there. */
    var arrived = false
        internal set
}

interface FarEvents : Link.Events {
    /** What is waiting to go to this person, whenever that changes. */
    fun onWaiting(parcels: List<Parcel>)
    /** They'd rather not have it. */
    fun onRefused(parcel: Parcel)
}

/**
 * Connections to paired phones that are far away. Each person gets a [Link] of their own, which finds
 * its way over [node]. Of two phones, one answers and the other one calls until it gets through.
 * Runs on the thread behind [main].
 */
class Far(
    private val peers: Peers,
    private val node: Node,
    private val main: (() -> Unit) -> Unit,
    private val now: () -> Long,
    private val disk: (peer: String) -> Disk,
    private val free: (id: Int) -> Boolean,
    private val events: (id: Int, peer: String) -> FarEvents,
    private val quietMs: Long = 30_000,
    private val waitMs: LongRange = 4_000L..60_000L,
    private val againMs: Long = 12_000,
    /** How far the way out is, from 0 to 100. */
    private val onProgress: (Int) -> Unit = {},
    /** Whether this is a computer, which someone new has to know. */
    private val computer: Boolean = false,
    /** Keeps the secret of someone new. */
    private val remember: (peer: String, secret: ByteArray, computer: Boolean) -> Unit = { peer, secret, _ -> peers.remember(peer, secret) },
    /** Whether the person wants to be asked before files from [peer] come in. */
    private val asks: (peer: String) -> Boolean = { true },
    /** Where files wait while Filex isn't running. */
    private val shelf: Shelf? = null,
    /** The shorter way, and who the person allows that with. */
    private val straight: Straight? = null,
    private val goesStraight: (peer: String) -> Boolean = { false },
) {
    /**
     * One person, with a number below zero. Computers have the ones above. With a [code], it's someone who
     * isn't known yet, and [peer] means nothing.
     */
    inner class Person(val id: Int, val peer: String, val code: MeetCode? = null) : Radio {
        private val answers = if (code != null) id == MINE else Onion.host(peers.myId, peer) == peers.myId
        /** What someone new said that they have. */
        private var theirComputer = false
        private val out = events(id, peer)
        private val parcels = ArrayList<Parcel>()
        private var moving = false
        /** What was still waiting when Filex ran before is on its way from the [shelf]. */
        private var loading = shelf != null && code == null && shelf.has(peer)
        private var saved = emptyList<Pair<String, List<OutFile>>>()
        private var keptAt = 0L
        val waits get() = loading || parcels.any { it.stuck == null && !it.watched }
        /** Nothing is going there, or waiting to. */
        val idle get() = !loading && parcels.none { it.stuck == null } && !link.busy

        init {
            if (loading) shelving.execute {
                val before = shelf!!.load(peer)
                main {
                    loading = false
                    if (people[peer] !== this) return@main
                    saved = before.map { it.id to it.files }
                    parcels.addAll(0, before)
                    tell()
                    if (link.session?.trust == Trust.TRUSTED) offer() else go(hurry = true)
                }
            }
        }

        private val watch = object : Link.Events by out {
            override fun onLink(state: LinkState) {
                this@Person.state = state
                out.onLink(state)
                // The connection is still settling in, so let that finish first.
                if (state is LinkState.Ready) main { offer() }
            }

            override fun onUnsent(unsent: List<OutFile>) {
                parcels.firstOrNull()?.files = unsent
            }

            override fun onProgress(progress: Progress) {
                if (!progress.sending) {
                    out.onProgress(progress)
                    // Something may have been waiting to go the other way.
                    if (progress.finished) main { offer() }
                    return
                }
                if (!progress.finished) {
                    moving = true
                    // In case this device is shut down in the middle of it.
                    if (now() - keptAt > KEEP_MS) keep(link.session?.unsent)
                    return out.onProgress(progress)
                }
                val shown = moving
                moving = false
                val p = parcels.firstOrNull() ?: return out.onProgress(progress)
                p.asked = false
                p.arrived = false
                when (progress.outcome) {
                    // The rest goes as soon as the connection is back.
                    Outcome.LOST -> if (shown) out.onProgress(progress)
                    Outcome.BUSY -> later(BUSY_MS) { offer() }
                    else -> {
                        parcels -= p
                        if (p.watched) p.end(if (progress.outcome == Outcome.DONE && progress.failedFiles == 0) emptyList() else p.files)
                        else if (progress.outcome == Outcome.NO_ROOM || progress.outcome == Outcome.DONE && progress.failedFiles > 0) {
                            p.stuck = progress
                            parcels += p
                        } else {
                            drop(p)
                        }
                        if (shown || progress.outcome != Outcome.CANCELLED) out.onProgress(progress) else out.onRefused(p)
                        main { offer() }
                    }
                }
                tell()
            }
        }

        /** How the connection is doing. */
        var state: LinkState = LinkState.Off
            private set

        val link: Link = Link(
            if (code == null) peers else object : Peers by peers {
                override fun remember(id: String, secret: ByteArray) = remember(id, secret, theirComputer)
            },
            disk(peer), this, NoWifi, main, now, watch, quietMs,
            direct = true, pairsByItself = false, free = { code == null && free(id) }, far = true,
            asks = { code != null || asks(peer) }, dial = if (answers || code != null) null else { lane -> node.dial(Onion.address(seed() ?: throw IOException("forgotten")), 30, lane) },
            straight = straight.takeIf { code == null }, goesStraight = { goesStraight(peer) },
        )
        private var door: AutoCloseable? = null
        private var searching = false
        /** Whether there was a connection since this was turned on. */
        private var met = false
        /** Whether Tor has had a new start since the last connection, because calling only ever hung. */
        @Volatile private var renewed = false
        @Volatile private var round = 0
        private val pause = Object()
        @Volatile private var calledAt = System.nanoTime() - 3_600_000_000_000

        internal fun start() = link.start()
        internal fun stop() {
            link.stop()
            searching = false
            met = false
            close()
        }

        fun send(parcel: Parcel) {
            // Ahead of what is stuck, so that the first one is always the one that can go.
            parcels.add(parcels.indexOfFirst { it.stuck != null }.takeIf { it >= 0 } ?: parcels.size, parcel)
            if (parcel.watched) parcel.loose = true else if (shelf != null) {
                parcel.ready = false
                val files = parcel.files
                shelving.execute {
                    parcel.kept = shelf.keep(parcel.id, files, parcel.previews)
                    main { shelved(parcel) }
                }
            }
            tell()
            if (link.session?.trust == Trust.TRUSTED) offer() else go(hurry = true)
        }

        private fun shelved(parcel: Parcel) {
            if (parcel.ready) return
            parcel.ready = true
            if (parcel !in parcels) return drop(parcel)
            parcel.kept?.let { parcel.files = it } ?: run {
                parcel.loose = true
                if (parcel.orLost) return cancel(onlyLoose = true)
            }
            tell()
            if (link.session?.trust == Trust.TRUSTED) offer()
        }

        /** What didn't get there goes once more. */
        fun again() {
            parcels.forEach { it.stuck = null }
            tell()
            if (link.session?.trust == Trust.TRUSTED) offer() else go(hurry = true)
        }

        /** Filex is about to be gone, so there's no time to wait for the news from the shelf. */
        internal fun shelved() = parcels.toList().forEach(::shelved)

        /** Takes back everything that hasn't arrived, or only what can't wait any longer. */
        fun cancel(onlyLoose: Boolean = false) {
            val gone = parcels.filter { !onlyLoose || it.loose }
            parcels.filter { !it.ready }.forEach { it.orLost = true }
            if (gone.isEmpty()) return
            val asked = parcels.first().takeIf { it in gone && (it.asked || moving) }
            parcels -= gone.toSet()
            gone.forEach { drop(it); it.end(it.files) }
            tell()
            if (asked != null) link.session?.cancel()
        }

        private fun drop(p: Parcel) {
            if (shelf != null && p.ready && !p.watched) shelving.execute { shelf.drop(p.id) }
        }

        private fun offer() {
            val p = parcels.firstOrNull()?.takeIf { it.ready && !it.asked && it.stuck == null } ?: return
            val s = link.session ?: return
            if (s.send(p.files, p.id)) {
                p.asked = true
                // The connection may be gone without anyone having noticed, like after a phone changed networks.
                link.check {
                    if (p.asked && p in parcels) {
                        p.arrived = true
                        tell()
                    }
                }
                link.stage(p.stage)
                p.previews.forEach { (i, image) -> link.preview(i, image) }
                tell()
            }
        }

        private fun tell() {
            keep()
            out.onWaiting(parcels.toList())
        }

        /** [unsent] is what's left of the first one, while it's on its way. */
        private fun keep(unsent: List<OutFile>? = null) {
            if (shelf == null || loading) return
            keptAt = now()
            // As it is at this moment, because it can change before it's written down.
            val list = parcels.filter { it.ready && !it.loose }
                .map { Parcel(unsent?.takeIf { u -> u.isNotEmpty() && it === parcels[0] } ?: it.files, it.stage, it.previews, it.id) }
            val new = list.map { it.id to it.files }
            if (new == saved) return
            saved = new
            shelving.execute { runCatching { shelf.save(peer, list) } }
        }

        /** They're not turned on any more. */
        internal fun forget() {
            parcels.forEach { drop(it); it.end(it.files) }
            parcels.clear()
            if (shelf != null) shelving.execute { if (loading) shelf.load(peer).forEach { shelf.drop(it.id) }; runCatching { shelf.save(peer, emptyList()) } }
        }

        private fun close() {
            round++
            synchronized(pause) { pause.notifyAll() }
            door?.let { d -> worker.execute { runCatching { d.close() } } }
            door = null
        }

        override fun search() {
            searching = true
            go()
            if (met) again(1)
        }

        /**
         * After a hiccup in the network, it can take minutes before others find the way to this phone
         * again. A new door is found at once.
         */
        private fun again(tries: Int) {
            val mine = round
            if (answers) later(againMs * tries) {
                if (mine != round || !searching || !ready || !open) return@later
                close()
                go()
                if (tries < 3) again(tries + 1)
            }
        }

        override fun rest() {
            searching = false
            if (!answers) close()
        }

        override fun avoidLast(ms: Long) = Unit

        override fun silence() = main { if (!renew(this)) worker.execute { node.forget() } }

        /** Called again whenever something changed. */
        internal fun go(hurry: Boolean = false) {
            if (!ready) return close()
            if (!searching || !open) return
            val seed = seed() ?: return
            if (answers) {
                if (door == null) answer(seed, ++round)
            } else if (hurry) {
                synchronized(pause) { pause.notifyAll() }
            } else {
                call(seed, ++round)
            }
        }

        private fun seed() = if (code != null) code.seed else peers.secret(peer)?.let { Onion.seed(it, Onion.host(peers.myId, peer)) }

        private fun answer(seed: ByteArray, mine: Int) {
            // Something to hold on to until the real one is there.
            door = AutoCloseable {}
            worker.execute {
                val made = runCatching {
                    node.host(seed) { s ->
                        sort(s) { lane, streams, pc ->
                            if (mine != round || !open) return@sort shut(streams)
                            if (code != null) {
                                // Nobody gets to take the place of whoever the person is just looking at. And if both typed in
                                // the other's code, only one of the two ways counts.
                                if (lane != null || link.taken || codeOf(THEIRS)?.let { it < code } == true) shut(streams) else meet(streams, false, pc)
                                return@sort
                            }
                            if (lane != null) return@sort link.lane(lane, streams)
                            // Whoever calls has lost the old connection, even if this phone hasn't noticed yet.
                            link.disconnect()
                            meet(streams, false)
                        }
                    }
                }.getOrNull()
                main {
                    if (mine != round) return@main worker.execute { runCatching { made?.close() } }
                    door = made
                    if (made == null) later(waitMs.first) { if (mine == round) go() }
                }
            }
        }

        /** Finds out whether this is a new connection or one more route for the one that's there. */
        private fun sort(s: Streams, then: (lane: String?, Streams, computer: Boolean) -> Unit) = thread(name = "filex-far-sort", isDaemon = true) {
            val tooLong = Pipe.timer.schedule({ shut(s) }, 60, TimeUnit.SECONDS)
            var pc = false
            val lane = runCatching {
                if (code != null) pc = greet(s)
                val inp = DataInputStream(s.input)
                val start = ByteArray(Link.LANE_MAGIC.size).also(inp::readFully)
                if (start.contentEquals(Link.LANE_MAGIC)) Protocol.hex(ByteArray(16).also(inp::readFully)) to s
                else null to Streams(SequenceInputStream(ByteArrayInputStream(start), s.input), s.output, s.close)
            }
            tooLong.cancel(false)
            lane.onSuccess { (id, streams) -> main { then(id, streams, pc) } }.onFailure { shut(s) }
        }.let { }

        /**
         * Two that have never met tell each other whether they're computers. Whoever calls goes first, because Tor
         * on Windows loses what the one that answers says before it has heard anything.
         */
        private fun greet(s: Streams): Boolean {
            val tooLong = Pipe.timer.schedule({ shut(s) }, 45, TimeUnit.SECONDS)
            try {
                fun say() {
                    s.output.write(HELLO + (if (computer) 1 else 0).toByte())
                    s.output.flush()
                }
                if (!answers) say()
                val theirs = ByteArray(HELLO.size + 1).also { DataInputStream(s.input).readFully(it) }
                if (!theirs.copyOf(HELLO.size).contentEquals(HELLO)) throw IOException("not Filex")
                if (answers) say()
                return theirs.last().toInt() == 1
            } catch (e: Exception) {
                shut(s)
                throw e
            } finally {
                tooLong.cancel(false)
            }
        }

        private fun meet(s: Streams, first: Boolean, pc: Boolean = false) {
            theirComputer = pc
            searching = false
            met = true
            renewed = false
            link.attach(s, first, stranger = code != null)
        }

        private fun call(seed: ByteArray, mine: Int) = thread(name = "filex-far", isDaemon = true) {
            val address = Onion.address(seed)
            var wait = waitMs.first
            // Tor either gets through quickly or hangs, and then a new call beats waiting. Unless it's just slow here.
            var patience = 12L
            // Getting through isn't everything. If it keeps going wrong after that, take it slowly.
            val early = waitMs.first - (System.nanoTime() - calledAt) / 1_000_000
            if (early > 0) synchronized(pause) { if (mine == round) pause.wait(early) }
            while (mine == round) {
                node.await()
                if (mine != round) break
                calledAt = System.nanoTime()
                var pc = false
                val s = runCatching { node.dial(address, patience).also { if (code != null) pc = greet(it) } }.getOrNull()
                val hung = System.nanoTime() - calledAt > patience * 900_000_000
                // Hanging twice means that Tor may be holding on to something that's gone. If not, a new start
                // now and then would only cost battery, so once has to do.
                if (s == null && patience > 12 && !renewed && hung) main {
                    if (mine != round) return@main
                    renewed = true
                    renew(this)
                }
                val soon = hung && patience < 30
                patience = (patience + 13).coerceAtMost(75)
                if (s != null) return@thread main {
                    if (mine == round && open) meet(s, true, pc) else shut(s)
                }
                val since = System.nanoTime()
                synchronized(pause) { if (mine == round) pause.wait(if (soon) wait / 4 else wait) }
                // Woken up early means that somebody would like it to be quick.
                wait = if (soon || System.nanoTime() - since < (wait - 50) * 1_000_000) waitMs.first else (wait * 3 / 2).coerceAtMost(if (code == null) waitMs.last else waitMs.first * 2)
            }
        }.let { }
    }

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "filex-far-door").apply { isDaemon = true } }
    /** Putting things on the [shelf] can take a while. */
    private val shelving = Executors.newSingleThreadExecutor { Thread(it, "filex-far-shelf").apply { isDaemon = true } }
    private var tidied = false
    private val people = LinkedHashMap<String, Person>()
    /** Up to two ways to someone new: one with the code from here, and one with theirs. */
    private var meetings = emptyList<Person>()
    private val all get() = people.values + meetings
    private var last = 0
    private var ready = false
    private var resting = false
    private var turn = 0
    var open = false
        private set

    val busy get() = people.values.any { it.link.busy }
    /** Whether anything is waiting for anyone. */
    val waits get() = people.values.any { it.waits }
    val everyone: Collection<Person> get() = people.values
    operator fun get(id: Int) = people.values.firstOrNull { it.id == id }
    fun person(peer: String) = people[peer]

    fun tellSpots() = people.values.forEach { it.link.tellSpots() }
    fun tellName() = people.values.forEach { it.link.tellName() }

    /** Something else has ended, so what people agreed to can start. */
    fun go() = people.values.forEach { it.link.session?.go() }

    /** Waits a moment for what's still being written down, before Filex is gone. */
    fun written() {
        val done = { runCatching { shelving.submit {}.get(5, TimeUnit.SECONDS) }.isSuccess }
        // What was sent at the last moment first has to be there, and then on the list.
        if (done()) people.values.forEach { it.shelved() }
        done()
    }

    /** Sets who can be reached from far away. */
    fun set(who: Collection<String>) {
        (people.keys - who.toSet()).forEach { gone ->
            people.remove(gone)?.run {
                forget()
                stop()
            }
        }
        for (peer in who) if (peer !in people) people[peer] = Person(--last, peer).also { it.link.rest(resting) }
        shelf?.takeIf { !tidied }?.let {
            tidied = true
            val now = who.toList()
            shelving.execute { runCatching { it.tidy(now) } }
        }
        settle()
    }

    /**
     * Looks for someone new, who has the code [mine] or showed the code [theirs]. Without either, nobody
     * new gets in.
     */
    fun meet(mine: MeetCode?, theirs: MeetCode?) {
        val wanted = listOfNotNull(mine?.let { MINE to it }, theirs?.let { THEIRS to it })
        val (stay, go) = meetings.partition { p -> wanted.any { it.first == p.id && it.second == p.code } }
        meetings = stay + wanted.filter { (id, _) -> stay.none { it.id == id } }.map { (id, code) -> Person(id, "new", code) }
        go.forEach { it.stop() }
        settle()
    }

    fun meeting(id: Int) = meetings.firstOrNull { it.id == id }
    private fun codeOf(id: Int) = meeting(id)?.code

    /** This is the way that led to someone, so the other one isn't needed. */
    fun keep(id: Int) {
        val (stay, go) = meetings.partition { it.id == id }
        meetings = stay
        go.forEach { it.stop() }
    }

    fun open() {
        if (open) return hurry()
        open = true
        val mine = ++turn
        // In order with closing, so that quick changes don't end up the wrong way round.
        worker.execute {
            node.open { percent ->
                main {
                    if (mine != turn) return@main
                    onProgress(percent)
                    if (ready || percent < 100) return@main
                    ready = true
                    all.forEach { it.go() }
                }
            }
        }
        settle()
    }

    fun close() {
        if (!open) return
        open = false
        turn++
        ready = false
        onProgress(0)
        settle()
        // After the doors, which need it to close.
        worker.execute { runCatching { node.close() } }
    }

    /** Somebody is waiting for this, so don't wait with the next try. */
    fun hurry() = people.values.forEach { it.go(hurry = true) }

    /**
     * This phone is on another network now. Tor doesn't notice that by itself: it can hold on to its old
     * connections for a quarter of an hour, although nothing gets through them any more.
     */
    fun moved() {
        if (!open) return
        renewedAt = now()
        close()
        open()
    }

    private var renewedAt = now() - RENEW_MS

    /** [who] can't be reached. The reason may be Tor on this phone, unless someone else gets through. */
    private fun renew(who: Person): Boolean {
        val worth = now() - renewedAt >= RENEW_MS && all.none { it !== who && it.link.session != null }
        if (worth) moved()
        return worth
    }

    fun rest(on: Boolean) {
        resting = on
        people.values.forEach {
            it.link.rest(on)
            // Someone is about to use it.
            if (!on) it.link.check()
        }
    }

    private fun settle() = all.forEach { if (open) it.start() else it.stop() }

    private fun later(ms: Long, block: () -> Unit) {
        Pipe.timer.schedule({ main(block) }, ms, TimeUnit.MILLISECONDS)
    }

    private fun shut(s: Streams) {
        thread(isDaemon = true) { runCatching { s.close() } }
    }

    companion object {
        /** The numbers of [meetings]. */
        const val MINE = Int.MIN_VALUE
        const val THEIRS = Int.MIN_VALUE + 1
        /** With the version of how two new ones greet each other. */
        private val HELLO = "FILEXM1".toByteArray()
        private const val KEEP_MS = 20_000L
        private const val BUSY_MS = 20_000L
        private const val RENEW_MS = 120_000L
    }
}

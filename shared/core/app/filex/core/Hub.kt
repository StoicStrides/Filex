package app.filex.core

import java.net.InetAddress

/**
 * Connections to any number of devices on the same network: a phone's to computers, and a computer's to both.
 * Each gets a [Link] of its own, and there is always a spare one for whoever comes next. Runs on the thread behind [main].
 */
class Hub(
    private val peers: Peers,
    private val door: Door,
    private val main: (() -> Unit) -> Unit,
    private val now: () -> Long,
    /** A place for files that arrive over connection number [id]. */
    private val disk: (id: Int) -> Disk,
    /** Whether connection [id] may start receiving. */
    private val free: (id: Int) -> Boolean,
    private val events: (id: Int) -> Link.Events,
    private val quietMs: Long = 20_000,
) {
    /** One connection, or the place for one. */
    inner class Slot(val id: Int) {
        var state: LinkState = LinkState.Off
            private set
        @Volatile internal var taken = false
        var from: InetAddress? = null
            internal set
        /** Whether this side made the connection, and whether the other side is a computer. */
        internal var first = false
        var computer = false
            internal set
        private var asked = false
        private val out = events(id)

        private val radio = object : Radio {
            // The door is always open, so there's nothing to do but wait.
            override fun search() = Unit
            override fun rest() = Unit
            override fun avoidLast(ms: Long) {
                from?.let { door.avoid(it, ms) }
            }
        }

        val link: Link = Link(
            peers, disk(id), radio, NoWifi, main, now,
            object : Link.Events by out {
                override fun onLink(state: LinkState) {
                    this@Slot.state = state
                    when (state) {
                        LinkState.Searching, LinkState.Off, LinkState.Outdated -> {
                            taken = false
                            asked = false
                        }
                        is LinkState.Code -> asked = true
                        is LinkState.Ready -> {
                            val who = link.peerId!!
                            for (old in slots.filter { it !== this@Slot && it.link.peerId == who }) {
                                // Two computers can call each other at the same time. Both keep what the same one of them made.
                                // But files that are on their way aren't cut off for that, and both see that they are.
                                if (old.link.going || old.first != first && old.first == (peers.myId < who)) {
                                    if (first) from?.let { door.letThemCall(it, 60_000) }
                                    return main { link.disconnect() }
                                }
                                // The same one again means that the old connection died unnoticed.
                                old.link.disconnect()
                            }
                            // Only somebody new ends the pairing, not a computer that was already known.
                            if (asked) pair(false)
                            asked = false
                        }
                        else -> Unit
                    }
                    out.onLink(state)
                }
            },
            quietMs, direct = true, pairsByItself = false, free = { free(id) }, saves = saves,
        )
    }

    private val slots = java.util.concurrent.CopyOnWriteArrayList<Slot>()
    private val saves = Saves()
    private var next = 1
    private var resting = false
    var running = false
        private set
    var pairing = false
        private set

    val ready get() = slots.filter { it.state is LinkState.Ready }
    val busy get() = slots.any { it.link.busy }
    operator fun get(id: Int) = slots.firstOrNull { it.id == id }?.link
    fun at(id: Int) = slots.firstOrNull { it.id == id }?.from
    fun isComputer(id: Int) = slots.firstOrNull { it.id == id }?.computer == true

    fun start() {
        if (running) return
        running = true
        door.search()
    }

    fun stop() {
        if (!running) return
        running = false
        pairing = false
        door.rest()
        slots.toList().forEach { it.link.stop() }
        slots.clear()
    }

    /** Takes a connection that came in through the door. */
    fun attach(streams: Streams, first: Boolean, computer: Boolean = false) {
        val slot = slots.firstOrNull { !it.taken } ?: Slot(next++).takeIf { running && slots.size < MOST }?.also {
            slots += it
            it.link.start()
            it.link.rest(resting)
        }
        if (slot == null || !running) {
            Pipe.timer.execute { runCatching { streams.close() } }
            return
        }
        slot.taken = true
        slot.from = door.last
        slot.first = first
        slot.computer = computer
        slot.link.allowPairing(pairing)
        slot.link.attach(streams, first)
    }

    /** One more connection beside one that's there. */
    fun lane(id: String, streams: Streams) {
        val link = slots.firstOrNull { it.link.awaits(id) }?.link ?: return Pipe.timer.execute { runCatching { streams.close() } }
        link.lane(id, streams)
    }

    /** Lets one new computer in. The ones that are connected stay connected. */
    fun pair(on: Boolean) {
        pairing = on
        if (on) {
            door.forgive()
            start()
        }
        slots.filter { it.state !is LinkState.Ready }.forEach { it.link.allowPairing(on) }
    }

    /** Lets the phone sleep while it's out of sight. */
    fun rest(on: Boolean) {
        resting = on
        door.calm(on)
        slots.forEach { it.link.rest(on) }
    }

    /** Whether something from that address is connected, or about to be. */
    fun has(a: InetAddress) = slots.any { it.taken && it.from == a }

    /** Hands something that was copied to everyone who [gets] it. Returns the names of those that got it. */
    fun clip(text: String, gets: (peer: String) -> Boolean = { true }): List<String> = ready.filter { s -> s.link.peerId?.let(gets) == true && s.link.clip(text) }.map { (it.state as LinkState.Ready).name }

    fun tellSpots() = ready.forEach { it.link.tellSpots() }
    fun tellName() = ready.forEach { it.link.tellName() }

    fun cancel() = slots.forEach { it.link.session?.cancel() }

    private companion object {
        const val MOST = 8
    }
}

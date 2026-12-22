package app.filex.core

import java.net.InetAddress

/**
 * A phone's connections to any number of computers. Each computer gets a [Link] of its own, and there
 * is always a spare one for whoever comes next. Runs on the thread behind [main].
 */
class Hub(
    private val peers: Peers,
    private val door: LanDoor,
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
        internal var taken = false
        internal var from: InetAddress? = null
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
                            // The same computer again means that its old connection died unnoticed.
                            slots.filter { it !== this@Slot && it.link.peerId == link.peerId }.forEach { it.link.disconnect() }
                            // Only somebody new ends the pairing, not a computer that was already known.
                            if (asked) pair(false)
                            asked = false
                        }
                        else -> Unit
                    }
                    out.onLink(state)
                }
            },
            quietMs, direct = true, pairsByItself = false, free = { free(id) },
        )
    }

    private val slots = ArrayList<Slot>()
    private var next = 1
    private var resting = false
    var running = false
        private set
    var pairing = false
        private set

    val ready get() = slots.filter { it.state is LinkState.Ready }
    val busy get() = slots.any { it.link.busy }
    operator fun get(id: Int) = slots.firstOrNull { it.id == id }?.link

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
    fun attach(streams: Streams, first: Boolean) {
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
        slot.link.allowPairing(pairing)
        slot.link.attach(streams, first)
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

    /** Hands something that was copied to every computer. Returns the names of those that got it. */
    fun clip(text: String): List<String> = ready.filter { it.link.clip(text) }.map { (it.state as LinkState.Ready).name }

    fun cancel() = slots.forEach { it.link.session?.cancel() }

    private companion object {
        const val MOST = 8
    }
}

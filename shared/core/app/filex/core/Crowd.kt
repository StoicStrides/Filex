package app.filex.core

/** A private Wi-Fi network that this phone opens for several others. Every callback arrives on the main thread. */
interface Net {
    /** With [keep], a network that's still up from before is used again. [quick] asks for the faster 5 GHz band. */
    fun open(quick: Boolean, keep: Boolean, onOpen: (network: String, password: String) -> Unit, onFail: () -> Unit)
    /** Waits for one phone to come in. The result stops that. */
    fun door(onOpen: (port: Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit): () -> Unit
    fun close()
}

/** Shares one [Net] between several connections, because a phone can only be in one such network at a time. */
class Room(private val net: Net) {
    private var quick = true
    private var opening = false
    private val hopeful = ArrayList<Pair<(String, String) -> Unit, () -> Unit>>()
    private val seats = ArrayList<Seat>()

    /** The room as one connection sees it. */
    inner class Seat : Wifi {
        /** Goes up when something newer has started. */
        private var round = 0
        private var shut: (() -> Unit)? = null
        internal val taken get() = shut != null

        override fun host(
            quick: Boolean, onOpen: (network: String, password: String, port: Int) -> Unit, onJoined: (Streams) -> Unit, onFail: () -> Unit,
        ) {
            close()
            val mine = round
            open(this, quick, { network, password ->
                if (mine == round) shut = net.door(
                    onOpen = { port -> if (mine == round) onOpen(network, password, port) },
                    onJoined = onJoined, onFail = { if (mine == round) onFail() },
                )
            }) { if (mine == round) onFail() }
        }

        /** Everyone comes to this phone, never the other way around. */
        override fun join(invite: Invite, onJoined: (Streams) -> Unit, onFail: () -> Unit) = onFail()

        /** The network stays for the others. */
        override fun close() {
            round++
            shut?.invoke()
            shut = null
        }
    }

    fun seat() = Seat().also { seats += it }

    private fun open(who: Seat, quick: Boolean, onOpen: (String, String) -> Unit, onFail: () -> Unit) {
        hopeful += onOpen to onFail
        if (opening) return
        opening = true
        // Someone who can't join the fast band gets another one, but not if that would throw the others out.
        val keep = quick || !this.quick || seats.any { it !== who && it.taken }
        if (!keep) this.quick = false
        net.open(this.quick, keep, { network, password -> settle { it.first(network, password) } }, { settle { it.second() } })
    }

    private fun settle(tell: (Pair<(String, String) -> Unit, () -> Unit>) -> Unit) {
        opening = false
        val all = hopeful.toList()
        hopeful.clear()
        all.forEach(tell)
    }

    fun close() {
        seats.forEach(Seat::close)
        seats.clear()
        hopeful.clear()
        opening = false
        quick = true
        net.close()
    }
}

/**
 * Several phones nearby at once, to send all of them the same thing. They come to this phone, which opens
 * the Wi-Fi network for everyone. Nothing can be sent to this phone in the meantime.
 */
class Crowd(
    private val peers: Peers,
    private val radio: Radio,
    net: Net,
    private val main: (() -> Unit) -> Unit,
    private val now: () -> Long,
    private val disk: (id: Int) -> Disk,
    private val events: (id: Int) -> Link.Events,
    private val quietMs: Long = 20_000,
) {
    private val room = Room(net)
    private val seats = ArrayList<Seat>()
    private val refused = HashSet<String>()
    private var next = 1
    var running = false
        private set
    val busy get() = seats.any { it.link.busy }
    operator fun get(id: Int) = seats.firstOrNull { it.id == id }?.link

    private inner class Seat(val id: Int) {
        var taken = false
        private val out = events(id)

        // The one radio looks for everybody, for as long as the crowd is there.
        private val none = object : Radio {
            override fun search() = Unit
            override fun rest() = Unit
            override fun avoidLast(ms: Long) = Unit
        }

        val link: Link = Link(
            peers, disk(id), none, room.seat(), main, now,
            object : Link.Events by out {
                override fun onLink(state: LinkState) {
                    val who = link.peerId
                    if (state is LinkState.Code && who in refused) return main { link.disconnect() }
                    if (state == LinkState.Searching || state == LinkState.Off || state == LinkState.Outdated) taken = false
                    out.onLink(state)
                    // Back before the old connection was noticed to be gone.
                    if (state is LinkState.Ready) seats.filter { it !== this@Seat && it.link.peerId == who }.forEach { it.link.disconnect() }
                }
            },
            quietMs, free = { false }, gathers = true,
        )
    }

    fun start() {
        if (running) return
        running = true
        radio.search()
    }

    fun stop() {
        if (!running) return
        running = false
        radio.rest()
        seats.toList().forEach { it.link.stop() }
        seats.clear()
        refused.clear()
        room.close()
    }

    /** Takes a phone that has come. */
    fun attach(streams: Streams, first: Boolean) {
        val seat = seats.firstOrNull { !it.taken } ?: Seat(next++).takeIf { running && seats.size < MOST }?.also {
            seats += it
            it.link.start()
        }
        if (seat == null || !running) {
            Pipe.timer.execute { runCatching { streams.close() } }
            return
        }
        seat.taken = true
        seat.link.attach(streams, first, stranger = true)
    }

    fun answerCode(id: Int, same: Boolean) {
        val link = get(id) ?: return
        if (!same) link.peerId?.let { refused += it }
        link.answerCode(same)
    }

    fun cancel() = seats.forEach { it.link.session?.cancel() }

    companion object {
        /** Bluetooth can't hold many more connections than this. */
        const val MOST = 7
    }
}

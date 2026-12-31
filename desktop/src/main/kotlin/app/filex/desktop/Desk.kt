package app.filex.desktop

import app.filex.WatchActions
import app.filex.core.Watcher
import app.filex.core.Watched
import app.filex.core.Watch
import app.filex.GetActions
import app.filex.Handing
import app.filex.Front
import app.filex.core.Browse
import app.filex.core.Handout
import app.filex.core.Finder
import app.filex.core.Shared
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.filex.Card
import app.filex.Far
import app.filex.FarEvents
import app.filex.FileRefs
import app.filex.Guest
import app.filex.Look
import app.filex.Meet
import app.filex.Meeting
import app.filex.Node
import app.filex.Parcel
import app.filex.Person
import app.filex.Scene
import app.filex.Stop
import app.filex.USUAL
import app.filex.stops
import app.filex.Shelf
import app.filex.Target
import app.filex.Trouble
import app.filex.advice
import app.filex.core.Ask
import app.filex.core.Going
import app.filex.core.Hub
import app.filex.core.Lan
import app.filex.core.LanCaller
import app.filex.core.Link
import app.filex.Next
import app.filex.QueueActions
import app.filex.Queued
import app.filex.others
import app.filex.putBack
import app.filex.Refs
import app.filex.Router
import app.filex.core.About
import app.filex.core.Carrier
import app.filex.core.Copying
import app.filex.core.Hello
import app.filex.core.Introducer
import app.filex.core.Itself
import app.filex.core.LinkState
import app.filex.core.News
import app.filex.core.Straight
import app.filex.core.Update
import app.filex.core.Updates
import app.filex.core.NOT_WORTH_SENDING
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Progress
import app.filex.core.Recent
import app.filex.core.Recents
import app.filex.core.Spot
import app.filex.list
import app.filex.core.Stage
import app.filex.core.asFiles
import app.filex.core.asFolder
import app.filex.core.noteName
import app.filex.core.pastedFile
import app.filex.core.Twice
import app.filex.core.Chosen
import app.filex.core.Growing.Companion.with
import app.filex.core.MOST_FILES_AT_ONCE
import app.filex.core.TOO_MANY
import app.filex.core.together
import app.filex.files
import app.filex.size
import app.filex.time
import app.filex.torWords
import app.filex.words
import java.io.File
import java.net.InetAddress
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.jetbrains.skia.Image

/** A phone or computer on the same network, with its connection's number. */
data class Device(val id: Int, val link: LinkState, val peer: String? = null, val computer: Boolean = false) {
    val name get() = (link as? LinkState.Ready)?.name.orEmpty()
}

data class DeskState(
    /** How things stand with whoever is nearby: a code to compare comes first, and then whoever is connected. */
    val link: LinkState = LinkState.Off,
    val devices: List<Device> = emptyList(),
    val pairing: Boolean = false,
    /** Waiting for another computer in particular. */
    val pairingPc: Boolean = false,
    val hasPc: Boolean = false,
    /** Pairing with someone far away, by a code. */
    val meet: Meet? = null,
    /** Everyone this computer is paired with, as far as long distance goes. */
    val people: List<Person> = emptyList(),
    val guests: Map<Int, Guest> = emptyMap(),
    /** How far the way out is, from 0 to 100, and whether this computer can do that at all. */
    val tor: Int = 0,
    val trouble: Trouble? = null,
    val farPossible: Boolean = false,
    /** Who the chosen files are for, and who the last transfer was with. */
    val to: Int? = null,
    /** Who that is. The number alone could belong to somebody else after they've gone. */
    val toPeer: String? = null,
    val via: Int = 0,
    val files: List<OutFile> = emptyList(),
    val images: Map<Any, ImageBitmap> = emptyMap(),
    val adding: Boolean = false,
    val progress: Progress? = null,
    val speed: Long = 0,
    val peer: Stage? = null,
    val peerImages: Map<Int, ImageBitmap> = emptyMap(),
    val received: List<Arrival> = emptyList(),
    /** What arrived lately, also after it has left the window. */
    val recent: List<Recent> = emptyList(),
    /** Goes up to play the glow all the way around. */
    val flashes: Int = 0,
    val look: Look = Look(),
    val folder: File = File("."),
    val staysOpen: Boolean = true,
    val sharesClips: Boolean = false, val sharesAll: Boolean = false,
    /** What happens to files that are there already. */
    val twice: Twice = Twice.BOTH,
    /** The person's own places here, for the others to pick. */
    val places: List<Place> = emptyList(),
    /** The places on other computers, by who they belong to, and which ones were picked there the last time. */
    val spots: Map<String, List<Spot>> = emptyMap(),
    val went: Map<String, Map<String, String>> = emptyMap(),
    /** Which of those the chosen files go to, and whether the person is done with that. */
    val put: Map<Any, String> = emptyMap(),
    /** Those that others can get files from, with where they are. */
    val shared: List<Pair<Shared, String>> = emptyList(),
    /** The folders on devices that are connected, by who they belong to, and what the person sees while looking there. */
    val offers: Map<String, List<Shared>> = emptyMap(), val browse: Browse? = null,
    val front: Front = Front(),
    /** Folders whose new files go to another device, and how each of them is doing. */
    val watches: List<Watch> = emptyList(), val watched: Map<String, Watched> = emptyMap(),
    /** Where files that this computer asks for usually go. */
    val into: String = "",
    /** A page with the chosen files, for someone without Filex. */
    val hand: Handing? = null,
    /** What's beside the middle when the window is wide. */
    val sides: Sides = Sides(),
    /** The person would like to choose who it's for, even if there's only one. */
    val open: Boolean = false,
    val settled: Boolean = false,
    /** What this computer is called on the others. */
    val myName: String = "",
    /** What the folder is called that what arrived is being moved to. */
    val movingTo: String? = null,
    /** The person wants to quit, but files are on their way. */
    val quitting: Boolean = false,
    /** Null where that isn't possible. */
    val startsWithWindows: Boolean? = null,
    /** Whether Filex is on the right-click menu of Windows. Null where that isn't possible. */
    val menu: Boolean? = null, val menuNote: String? = null,
    /** Another device would like this one to be paired with someone, and what's being copied from here. */
    val hello: Hello? = null, val copying: List<Copying> = emptyList(),
    /** What goes next, in this order, and what the person is adding to that right now. */
    val queue: List<Queued> = emptyList(),
    val next: Next? = null,
    /** A newer version of Filex, and what changed in this one if the person hasn't seen that yet. */
    val update: Update? = null,
    val news: List<News> = emptyList(),
    /** A download with every version in it, until the person says what to do with it. */
    val forAll: File? = null,
    val notice: String? = null,
) {
    /** The number to compare, with someone nearby or far away. */
    val code get() = link as? LinkState.Code ?: meet?.link as? LinkState.Code

    val connected get() = devices.filter { it.link is LinkState.Ready }

    /** Those who can be sent something from far away. */
    val away get() = people.filter { p -> p.on && connected.none { it.peer == p.peer } }

    val targets: List<Target>
        get() = (if (devices.isEmpty() && link is LinkState.Ready) listOf(Target(0, link.name, "Connected")) else emptyList()) +
            connected.map { Target(it.id, it.name, if (it.computer) "Computer" else "Phone", screen = it.computer, peer = it.peer) } +
            away.map { Target(it.id, it.name, if (it.link is LinkState.Ready) "Far away" else "Not here yet", it.link is LinkState.Ready, it.computer, it.peer) }

    /** Who gets the files with the next click. With only one around, there's nothing to choose. Once it's clear who it is, never anyone else. */
    val aim get() = if (toPeer != null) targets.firstOrNull { it.peer == toPeer } else if (to != null) targets.firstOrNull { it.id == to } else if (open) null else targets.singleOrNull()
    /** Which devices have something to get. */
    val gets get() = offers.keys.map { p -> p to (people.firstOrNull { it.peer == p }?.name ?: "Other device") }.sortedBy { it.second }

    private fun going(peer: String?) = Going(peer?.let { spots[it] }.orEmpty(), put, peer?.let { went[it] }.orEmpty())
    /** Where the chosen files go over there. */
    val going by lazy { going(aim?.peer) }
    /** The same as if [n] was all that's chosen. */
    fun of(n: Next) = copy(files = n.files, put = n.put, to = n.to?.id, toPeer = n.to?.peer, progress = null, settled = false)
    val nextGoing get() = next?.takeIf { it.to != null }?.let { of(it).going }
    fun there(peer: String) = connected.any { it.peer == peer }

    /** Whether there are folders to choose from. The usual one alone isn't a choice. */
    val picks get() = going.offered.any { it.id.isNotEmpty() }
    val asksFolder get() = scene == Scene.ARMED && picks && !settled

    /** The folders that files are flowing into, here or on the other computer. Empty when it isn't known where they go. */
    val stops get() = progress?.takeIf { !it.finished }?.let(::stops).orEmpty()

    private fun stops(p: Progress): List<Stop> {
        if (!p.sending) return p.stops { part -> places.firstOrNull { it.spot.id == part.place }?.spot?.name ?: folder.name.ifEmpty { folder.path } }
        val there = going(devices.firstOrNull { it.id == via }?.peer ?: people.firstOrNull { it.id == via }?.peer)
        return if (there.offered.isEmpty()) emptyList() else p.stops { there.name(it.place) ?: there.name("") ?: USUAL }
    }

    /** Who's still to get what didn't make it, when that's on the screen. */
    val retry get() = people.firstOrNull { it.id == via && it.stuck != null }?.takeIf { scene == Scene.TROUBLE }

    /** The first one who would like to send something from far away. */
    val guest get() = guests.entries.firstOrNull { it.value.ask != null }?.let { (id, g) -> people.firstOrNull { it.id == id }?.let { it to g } }

    /** Who the last transfer was with. */
    private val other: String
        get() = (devices.firstOrNull { it.id == via }?.name ?: people.firstOrNull { it.id == via }?.name).orEmpty().ifEmpty { (link as? LinkState.Ready)?.name ?: "your phone" }

    /** Everyone who's connected, in one line. */
    val names get() = (if (devices.isEmpty()) listOfNotNull((link as? LinkState.Ready)?.name) else connected.map { it.name }) + away.filter { it.link is LinkState.Ready }.map { it.name }

    fun standing(p: Person) = when {
        p.link is LinkState.Ready -> "Connected"
        tor < 100 -> torWords(tor, trouble)
        else -> if (p.computer) "Looking for it" else "Looking for their phone"
    }

    /** The files that were chosen, with those from the same folder together. */
    val bundles get() = Chosen.of(files).bundles

    val scene: Scene
        get() = when {
            code != null -> Scene.CODE
            progress != null -> when {
                !progress.finished -> if (progress.sending) Scene.SENDING else Scene.GETTING
                progress.sending && progress.outcome == Outcome.DONE && progress.failedFiles == 0 -> Scene.SENT
                !progress.sending && progress.doneFiles + progress.already > 0 -> Scene.GOT
                else -> Scene.TROUBLE
            }
            guest != null -> Scene.ASKED
            meet != null && peer == null -> Scene.MEET
            pairingPc && files.isEmpty() && peer == null -> Scene.PAIR_PC
            link is LinkState.Outdated -> Scene.PROBLEM
            files.isNotEmpty() -> if (aim != null) Scene.ARMED else Scene.CHOSEN
            link is LinkState.Ready -> if (peer != null) Scene.PEER_ARMED else Scene.IDLE
            away.isNotEmpty() -> Scene.IDLE
            else -> Scene.SEARCHING
        }

    /** What's on its way here, or would like to be. */
    private val coming get() = if (scene == Scene.ASKED) guest?.second?.stage else peer
    private val comingImages get() = if (scene == Scene.ASKED) guest?.second?.images.orEmpty() else peerImages
    val theirGlow get() = coming?.glow.orEmpty()

    val theirs get() = scene == Scene.PEER_ARMED || scene == Scene.ASKED || scene == Scene.GETTING || scene == Scene.GOT

    val cards: List<Card>
        get() = when {
            !theirs -> bundles.take(Link.MAX_ITEMS).map { Card(it.name, it.mime, images[it.face.ref], it.item.count) }
            coming?.items?.isNotEmpty() == true -> coming!!.items.mapIndexed { i, f -> Card(f.name, f.mime, comingImages[i], f.count) }
            else -> List((progress?.count ?: 1).coerceAtMost(3)) { Card("File", "", null) }
        }

    val stats: String
        get() = when {
            scene == Scene.GOT -> "${files(progress!!.doneFiles)} · ${size(progress.doneBytes)}"
            theirs && progress != null -> "${files(progress.count)} · ${size(progress.totalBytes)}"
            scene == Scene.ASKED -> guest!!.second.ask!!.let { "${files(it.count)} · ${size(it.bytes)}" }
            theirs -> "${files(peer?.count ?: 0)} · ${size(peer?.bytes ?: 0)}"
            else -> "${files(files.size)} · ${size(Chosen.of(files).bytes)}"
        }

    /** Where what has arrived is now. */
    private fun landed(): String {
        val all = received.map { it.folder?.parentFile ?: it.file.parentFile }.distinct()
        if (all.size > 1) return "Saved in ${all.map { it.name }.distinct().list()}."
        val one = all.singleOrNull() ?: folder
        return "Saved in the ${one.name} folder" + (one.parentFile?.name?.ifEmpty { null }?.let { " in $it." } ?: ".")
    }

    /** What the window says: a headline, and a line below it. */
    fun words(): Pair<String, String> {
        val other = other
        val p = progress
        val same = "Both need to be on the same home network."
        return when (scene) {
            Scene.MEET -> meet!!.words()
            Scene.CODE -> if (link !is LinkState.Code) meet!!.words() else link.let {
                "${it.code.take(3)} ${it.code.drop(3)}" to if (it.waiting) "Now say Yes on the other one too." else "Does the other screen show the same code?"
            }
            Scene.PROBLEM -> "Update the other one" to "It has a different version of Filex. Install the same one on both."
            Scene.PAIR_PC -> "Pair another PC" to "Click that on the other PC too, in Settings under Pair a device. $same If Windows asks, allow Filex."
            Scene.ARMED -> "To ${aim!!.name}" to if (aim!!.id < 0) (if (aim!!.there) "They're asked first." else "These go as soon as ${aim!!.name} is there.") else bundles.singleOrNull()?.name ?: "All ${files.size} files go together."
            Scene.CHOSEN -> if (targets.isNotEmpty()) "Who's it for?" to "Click a name." else "Waiting for your phone" to "Open Filex on it and these are ready to go."
            Scene.ASKED -> guest!!.let { (who, g) -> "From ${who.name}" to (g.stage?.items?.singleOrNull()?.name ?: "${files(g.ask!!.count)}, ${size(g.ask.bytes)}") }
            Scene.PEER_ARMED -> "Something's coming" to "Swipe up on $other to send ${if (peer?.count == 1) "it" else "them"} here."
            Scene.SENDING, Scene.GETTING -> if (p!!.checking) "Checking" to "Which of ${files(p.count)} $other already has" else {
                val left = p!!.totalBytes - p.doneBytes
                val pace = if (speed > 0) "${size(speed)}/s, ${time(left / speed)} left" else "Starting"
                val which = (if (p.count > 1) "\n${(p.doneFiles + p.failedFiles + 1).coerceAtMost(p.count)} of ${files(p.count)}" else "\n1 file") + if (people.any { it.id == via && it.straight }) ", direct" else ""
                (if (p.sending) "Sending" else "Getting") to pace + which
            }
            Scene.SENT -> if (p!!.count == 0) "Already there" to "$other has ${if (p.already == 1) "it" else "all ${files(p.already)}"}." else "Sent" to "$other has ${if (p!!.count == 1) "it" else "all ${files(p.count)}"}" + (stops(p).map { it.name }.ifEmpty { null }?.let { ", in ${it.list()}" } ?: "") + "." + p.others()
            Scene.GOT -> when {
                p!!.outcome == Outcome.CANCELLED -> "Stopped" to "${files(p.doneFiles)} of ${p.count} arrived first."
                p.outcome == Outcome.LOST -> "Connection lost" to "${files(p.doneFiles)} of ${p.count} arrived first."
                p.failedFiles > 0 -> "Got ${files(p.doneFiles)}" to "${files(p.failedFiles)} didn't make it, but can be sent again."
                movingTo != null -> "Moving" to "They're on their way to $movingTo."
                p.count == 0 -> "Already here" to if (p.already == 1) "This file was here before." else "All ${files(p.already)} were here before."
                else -> "All yours" to landed() + p.others()
            }
            Scene.TROUBLE -> when (p!!.outcome) {
                Outcome.NO_ROOM -> if (p.sending) {
                    "$other is too full" to "It needs ${size(p.needed)} of free space for this."
                } else {
                    "Not enough space" to "Free up space until you have ${size(p.needed)}, then try again."
                }
                Outcome.CANCELLED -> "Stopped" to if (p.sending) arrived(p) + (if (files.isEmpty()) "" else " Your files are still here.") else "Nothing was saved."
                Outcome.LOST -> "Connection lost" to if (p.sending) arrived(p) + " The rest are still here." else "The files are still chosen on $other."
                Outcome.BUSY -> "$other is busy" to "It's in the middle of something else. Try again in a moment."
                else -> if (p.sending) {
                    "${files(p.failedFiles)} didn't make it" to p.advice(again = files.isEmpty())
                } else {
                    "That didn't work" to "The files are still chosen on $other."
                }
            }
            else -> when {
                adding -> "Opening your files" to "This takes a moment for big ones."
                scene == Scene.IDLE -> "Drop files here" to if (targets.size == 1) "Or whole folders. They'll go to ${targets[0].name}." else "Or whole folders. Then pick who gets them."
                pairing -> "Pair your phone" to "On your phone, open Filex, then Settings, Pair another device, and tap Pair a computer. $same"
                hasPc -> "Looking for your devices" to "Open Filex on them. $same"
                else -> "Looking for your phone" to "Open Filex on it. $same"
            }
        }
    }

    private fun arrived(p: Progress) = if (p.doneFiles == 0) "Nothing arrived." else "${files(p.doneFiles)} of ${p.count} arrived."
}

/** Everything the Windows app does, apart from drawing. Runs on the thread behind [main]. */
class Desk(
    val store: Store,
    private val home: File,
    private val main: (() -> Unit) -> Unit,
    callPort: Int = Lan.CALL_PORT,
    linkPort: Int = Lan.LINK_PORT,
    private val clips: Clips? = null,
    private val startup: Startup = Startup(),
    private val menu: RightClick = RightClick(home),
    /** The private way to people far away, or null where there's no Tor. */
    private val node: Node? = null,
    hearPort: Int = callPort,
    /** The version that's running, or null when it doesn't have a number. */
    me: Itself? = null,
    private val straight: Straight = Router(),
    private val watchMs: Long = 15_000,
    news: List<News> = emptyList(),
) {
    private val work = Executors.newSingleThreadExecutor { Thread(it, "filex-pictures").apply { isDaemon = true } }
    private val recents = Recents(File(home, "recent.json"), { work.execute(it) })

    var state by mutableStateOf(
        DeskState(
            look = store.look, folder = store.folder, staysOpen = store.staysOpen, sharesClips = store.sharesClips, sharesAll = store.sharesAll, twice = store.twice,
            startsWithWindows = if (startup.possible) startup.on else null, farPossible = node != null, myName = store.myName, places = store.places, front = store.front, watches = store.watches, into = store.into, sides = store.sides, shared = store.shared.map { it.first to it.second.path }, recent = recents.all, news = news,
        ),
    )
        private set

    /** How far the phone's pile is below the top of the phone, in dp. Changes with every frame. */
    val peerDrag = mutableFloatStateOf(FAR)

    /** Whether the person can't see the window right now. */
    var isHidden: () -> Boolean = { false }

    /** Called when the window should come to the front. */
    var onWanted: () -> Unit = {}

    /** Says something by the clock, for when the window is closed. */
    var onTell: (title: String, text: String) -> Unit = { _, _ -> }

    /** [from] is who sends what's saved with it. */
    private fun disk(place: String, from: () -> String = { "" }) = FolderDisk(store, home, place) { f ->
        main {
            val peer = if (place.startsWith("far/")) place.removePrefix("far/") else hub[place.removePrefix("inbox").ifEmpty { "1" }.toIntOrNull() ?: 1]?.peerId
            if (peer != null && store.watches.isNotEmpty()) watcher.came(peer, f.file.name, f.file.length())
            state = state.copy(received = state.received.with(f))
            recents.add(place, from(), f.kept())
        }
    }

    /** All of it has arrived, or whatever could. */
    private fun keep(place: String) {
        recents.end(place)
        state = state.copy(recent = recents.all)
    }

    fun clearRecent() {
        recents.clear()
        state = state.copy(recent = emptyList())
    }

    private fun nameOf(id: Int) = (state.devices.firstOrNull { it.id == id }?.name ?: (state.link as? LinkState.Ready)?.name).orEmpty().ifEmpty { hub[id]?.peerId?.let(store::name) ?: "Someone" }

    private fun inbox(id: Int) = "inbox${if (id == 1) "" else id}"
    private val now = { System.nanoTime() / 1_000_000 }
    private val caller: LanCaller = LanCaller(main, callPort, linkPort, taken = { hub.has(it) }, hearPort = hearPort, onLane = { id, s -> hub.lane(id, s) }) { s, first, computer -> hub.attach(s, first, computer) }
    private val hub: Hub = Hub(
        store, caller, main, now, disk = { id -> disk(inbox(id)) { nameOf(id) } },
        // One thing at a time, or the window would have two stories to tell.
        free = { id -> far?.busy != true && hub.ready.none { it.id != id && it.link.busy } },
        events = { id -> Side(id) },
    )
    private val far: Far? = node?.let {
        Far(
            store, it, main, now, disk = { peer -> disk("far/$peer") { store.name(peer) ?: "Someone" } },
            free = { id -> !hub.busy && theFar().everyone.none { p -> p.id != id && p.link.busy } },
            events = { id, _ -> if (id == Far.MINE || id == Far.THEIRS) meeting.events(id) else Away(id) }, onProgress = { percent -> state = state.copy(tor = percent, trouble = it.trouble) },
            computer = true, remember = { peer, secret, computer ->
                store.remember(peer, secret)
                store.setComputer(peer, computer)
            },
            asks = { !store.isNoAsk(it) }, shelf = Shelf(File(home, "waiting"), object : Refs by FileRefs {
                // What was pasted is only there for the moment.
                override fun hold(refs: List<Any>) = refs.filter { it is File && it.startsWith(pasted) }
            }),
            straight = straight, goesStraight = store::isStraight,
        )
    }
    private fun theFar() = far!!
    private val meeting: Meeting = Meeting(::theFar, main, store::name, ::onMeet, onPaired = { peer ->
        // Pairing like this is only for reaching each other from far away, so that's on at once.
        store.setRemote(peer, true)
        setFar(peer, true)
    }, onDone = { name ->
        state = state.copy(flashes = state.flashes + 1)
        say("Paired with $name")
        onTell("Paired with $name", "You can send each other files now.")
    })
    private val busy get() = hub.busy || far?.busy == true
    private val introducer: Introducer by lazy {
        Introducer(object : Introducer.Host {
            override val myId get() = store.myId
            override fun about(id: String) = store.secret(id)?.let { About(id, store.name(id) ?: "Another device", store.isComputer(id), store.isFar(id)) }
            override fun connect(who: About, secret: ByteArray) {
                store.remember(who.id, secret)
                store.rename(who.id, who.name)
                store.setComputer(who.id, who.computer)
                if (who.far && far != null) store.setFar(who.id, true)
                caller.opens = opens
                state = state.copy(hasPc = caller.opens, flashes = state.flashes + 1)
                reach()
                caller.again(connected = state.connected.isNotEmpty())
                say("Connected with ${who.name}")
            }
            override var notes by store::introductions
            override fun onAsked(hello: Hello?) {
                if (hello != null && state.hello == null) onTell("Connect with ${hello.who.list()}?", "${hello.by} asks. Open Filex to answer.")
                state = state.copy(hello = hello)
            }
            override fun onCopying(all: List<Copying>) { state = state.copy(copying = all) }
            override fun say(text: String) = this@Desk.say(text)
            override val now get() = this@Desk.now()
        })
    }
    val connections get() = introducer
    private val updates: Updates? = me?.let {
        Updates(it, object : Updates.Host {
            override val folder = File(home, "updates")
            override val free get() = !busy
            override fun onChange(update: Update?) { state = state.copy(update = update) }
            override fun say(text: String) = this@Desk.say(text)
            override fun later(ms: Long, f: () -> Unit) { timer.schedule({ main(f) }, ms, TimeUnit.MILLISECONDS) }
        }, Executors.newSingleThreadExecutor { r -> Thread(r, "filex-updates").apply { isDaemon = true } }, main)
    }
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "filex-tidy").apply { isDaemon = true } }
    private val previews = HashMap<Any, ByteArray>()
    private var batch: List<OutFile> = emptyList()
    private var tidyRound = 0

    @Volatile private var running = false
    @Volatile private var fromPhone: String? = null
    private var draggedAt = 0L

    fun start() {
        caller.known = store.addresses
        caller.opens = opens
        hub.start()
        if (!store.hasPeers) hub.pair(true)
        state = state.copy(link = LinkState.Searching, pairing = hub.pairing, hasPc = caller.opens)
        reach()
        if (running) return
        running = true
        if (store.watches.isNotEmpty()) watcher.set(store.watches)
        work.execute { disk("").tidy() }
        work.execute { pasted.deleteRecursively() }
        updates?.start()
        carrier.start()
        introducer.start()
        if (startup.possible) work.execute(startup::repair)
        if (menu.possible) work.execute {
            val on = menu.on
            if (on) menu.refresh()
            main {
                state = state.copy(menu = on)
                tellMenu()
            }
        }
        if (clips != null) thread(name = "filex-clips", isDaemon = true) { watch(clips) }
        if (far != null) thread(name = "filex-network", isDaemon = true) { watchNetwork() }
    }

    fun stop() {
        running = false
        hub.stop()
        if (far != null) meeting.stop()
        far?.close()
        far?.written()
        node?.quit()
    }

    private fun watch(clips: Clips) {
        var seen = clips.number()
        while (running) {
            Thread.sleep(400)
            val number = clips.number()
            if (number == seen) continue
            seen = number
            // Filex has put it there itself.
            if (synchronized(putting) { number == ours }) continue
            val s = state
            if (!s.sharesClips || s.connected.isEmpty()) continue
            if (s.sharesAll && clips.read() == null) seen = settled(clips, number)
            if (s.sharesAll && carry(clips)) continue
            val text = runCatching { clips.read()?.replace("\r\n", "\n") }.getOrNull() ?: continue
            // What just came from another device doesn't need to go back.
            if (text == fromPhone) continue
            main { if (Link.tooLong(text)) say("That's too much text to copy across") else hub.clip(text) { store.getsClips(it) } }
        }
    }

    /** The Snipping Tool puts the same picture there again and again for a while. Waits until that's over, and says which one it is then. */
    private fun settled(clips: Clips, first: Int): Int {
        var number = first
        val end = System.currentTimeMillis() + 4_000
        while (running && System.currentTimeMillis() < end) {
            Thread.sleep(500)
            number = clips.number().also { if (it == number) return it }
        }
        return number
    }

    /** The last picture that went across by itself, and when. */
    private var carried = 0 to 0L

    private val pasted get() = File(home, "pasted")
    private val putting = Object()
    private var ours = -1

    /** Puts something on the clipboard here, and remembers that it isn't new. */
    private fun put(what: (Clips) -> Unit) = work.execute {
        val clips = clips ?: return@execute
        synchronized(putting) {
            what(clips)
            ours = clips.number()
        }
    }

    /** Sends what was copied if that's files or a picture. When there's text too, like from a spreadsheet, that's what counts. */
    private fun carry(clips: Clips): Boolean {
        val files = clips.files()
        val goods = if (files.isNotEmpty()) Carrier.files(files) else if (clips.read() != null) return false else clips.picture()?.let {
            val which = it.contentHashCode()
            val now = System.currentTimeMillis()
            if (carried.first == which && now - carried.second < 10_000) return true
            carried = which to now
            Carrier.picture(it, "Picture.png")
        } ?: return false
        main {
            if (goods == null) say("That's too much to copy across. Send it the usual way.")
            else carrier.send(goods, hub.ready.map { it.link }.filter { l -> l.peerId?.let(store::getsClips) == true })
        }
        return true
    }

    private val carrier = Carrier(
        File(home, "clipboard"), Executors.newSingleThreadExecutor { Thread(it, "filex-clipboard").apply { isDaemon = true } }, main,
        // On a phone, the person asked for this. Another computer does it by itself, so that depends on the setting.
        takes = { link -> clips != null && hub.ready.firstOrNull { it.link === link }?.let { !isComputer(it.id) || state.sharesClips && state.sharesAll } == true },
        room = { home.usableSpace - 500_000_000 }, safe = FolderDisk::windowsName,
    ) { link, picture, files, top ->
        val image = if (picture) runCatching { Image.makeFromEncoded(files[0].readBytes()).toComposeImageBitmap().toAwtImage() }.getOrNull() else null
        put { if (image != null) it.put(image) else it.put(top) }
        say("Copied from ${link.peerId?.let(store::name) ?: "your phone"}. Paste it anywhere.")
    }

    /** Tor doesn't notice when a laptop wakes up or changes networks. */
    private fun watchNetwork() {
        var before = Lan.addresses().map { it.address }.toSet()
        var away = false
        var at = System.currentTimeMillis()
        while (running) {
            Thread.sleep(3_000)
            val addresses = Lan.addresses().map { it.address }.toSet()
            val time = System.currentTimeMillis()
            // Also when it's back with the same address, like after the router was off.
            if (addresses.isNotEmpty() && (addresses != before || away) || time - at > 30_000) main { far?.moved() }
            away = addresses.isEmpty()
            if (!away) before = addresses
            at = time
        }
    }

    // --- What the person does --------------------------------------------------------------

    /** Gets the newer version that another device has, or installs it. */
    fun update() { updates?.go() }

    fun readNews() {
        store.newsRead = state.news.maxOf { it.build }
        state = state.copy(news = emptyList())
    }

    /** What to do with a download that has every version in it. */
    fun passOn(yes: Boolean) {
        val all = state.forAll ?: return
        state = state.copy(forAll = null)
        if (!yes) return add(listOf(all), asks = false)
        state = state.copy(adding = true)
        updates?.take(all::inputStream) { new ->
            state = state.copy(adding = false)
            say(Updates.words(new))
        }
    }

    /** Sends what was copied: files as they are, and a picture or text in a file. */
    fun paste() {
        val clips = clips ?: return
        val used = (state.files + state.next?.files.orEmpty() + state.queue.flatMap { it.files }).mapTo(HashSet()) { it.ref }
        work.execute {
            val old = System.currentTimeMillis() - 24 * 3600_000
            pasted.listFiles().orEmpty().filter { d -> d.lastModified() < old && d.listFiles().orEmpty().none { it in used } }.forEach { it.deleteRecursively() }
            val files = clips.files().ifEmpty {
                val text = clips.read()?.takeIf(String::isNotBlank)
                val picture = if (text == null) clips.picture() else null
                runCatching {
                    if (text != null) pastedFile(pasted, FolderDisk.windowsName(noteName(text)), text.toByteArray())
                    else picture?.let { pastedFile(pasted, "Picture ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm"))}.png", it) }
                }.getOrNull().let(::listOfNotNull)
            }
            main { if (files.isEmpty()) say("There's nothing to paste") else add(files) }
        }
    }

    /** Puts what a small text file says on the clipboard here. False when it's too long for that. */
    fun copyText(f: File): Boolean {
        val text = runCatching { if (f.length() > 2_000_000) null else f.readText().removePrefix("\uFEFF") }.getOrNull() ?: return false
        put { it.put(text) }
        return true
    }

    fun add(dropped: List<File>, asks: Boolean = true) {
        if (dropped.isEmpty()) return
        if (busy) return later(dropped)
        if (asks && updates != null) dropped.singleOrNull()?.takeIf { Updates.looksLike(it.name) && it.isFile }?.let {
            state = state.copy(forAll = it)
            return
        }
        state = state.tidied().copy(adding = true)
        work.execute {
            val read = dropped.map(::read).together()
            main {
                // For whoever was picked last time, if they're still there.
                if (state.files.isEmpty() && state.aim == null) state = state.copy(to = null, toPeer = null)
                if (state.files.isEmpty()) state = state.copy(put = emptyMap(), settled = false)
                var files = state.files
                // Something that's chosen again may have changed.
                for (part in read) part.mapTo(HashSet(), OutFile::ref).let { new -> files.filter { it.ref !in new } }.let { rest ->
                    files = rest + if (part.firstOrNull()?.dir.isNullOrEmpty()) part.asFiles(rest) else part.asFolder(rest)
                }
                val many = files.size > MOST
                state = state.copy(
                    adding = false, files = files.take(MOST),
                    notice = if (read.isEmpty()) "Nothing in there could be opened" else if (many) TOO_MANY else null,
                )
                loadImages()
                show()
            }
        }
    }

    /** One thing that was dropped: a file, or a folder with everything in it. */
    private fun read(f: File): List<OutFile> {
        if (!f.isDirectory) return if (f.isFile && f.canRead()) listOf(OutFile(f.absoluteFile, f.name, Pictures.mime(f), f.length())) else emptyList()
        val root = f.absoluteFile
        val name = root.name.ifEmpty { "Drive ${root.path.take(1)}" }
        return root.walkTopDown().filter { it.isFile && it.canRead() && it.name.lowercase() !in NOT_WORTH_SENDING }.take(MOST + 1).map {
            val inside = it.parentFile.relativeTo(root).invariantSeparatorsPath
            OutFile(it, it.name, Pictures.mime(it), it.length(), if (inside.isEmpty()) name else "$name/$inside")
        }.sortedWith(compareBy({ it.dir.lowercase() }, { it.name.lowercase() })).toList()
    }

    /** Something else is on its way, so these go after it. */
    private fun later(dropped: List<File>) = work.execute {
        val read = dropped.map(::read).together().fold(emptyList<OutFile>()) { all, part -> all + if (part.firstOrNull()?.dir.isNullOrEmpty()) part else part.asFolder(all) }.distinctBy(OutFile::ref)
        main {
            if (read.isEmpty()) return@main say("Nothing in there could be opened")
            state = state.copy(next = Next((state.next?.files.orEmpty() + read).distinctBy(OutFile::ref).take(MOST)))
            if (read.size > MOST) say(TOO_MANY)
        }
    }

    /** From the right-click menu: these files go to this one. Whatever is in the way goes first. */
    fun sendTo(peer: String, chosen: List<File>) {
        if (peer == RightClick.SOMEONE) {
            onWanted()
            // Nobody has been picked yet, also not whoever it was the last time.
            if (state.files.isEmpty() && !busy) state = state.copy(to = null, toPeer = null)
            return add(chosen)
        }
        val name = store.name(peer) ?: return
        onWanted()
        work.execute {
            val read = chosen.map(::read).together().fold(emptyList<OutFile>()) { all, part -> all + if (part.firstOrNull()?.dir.isNullOrEmpty()) part.asFiles(all) else part.asFolder(all) }
            main {
                if (read.isEmpty()) return@main say("Nothing in there could be opened")
                if (read.size > MOST) say(TOO_MANY)
                if (state.files.isNotEmpty() && !busy) say("${files(read.size)} for $name go after these.")
                whenFound(peer) { to ->
                    val n = Next(read.take(MOST), to ?: Target(0, name, "", peer = peer))
                    // A question that's already there comes first. These go where they went the last time.
                    if (state.next != null) return@whenFound enqueue(n)
                    state = state.copy(next = n)
                    if (state.nextGoing?.offered.orEmpty().none { it.id.isNotEmpty() }) enqueue()
                }
            }
        }
    }

    private val began = now()

    /** Someone nearby may take a moment to turn up after Filex has started, and shouldn't be reached the long way round. */
    private fun whenFound(peer: String, go: (Target?) -> Unit) {
        val to = state.targets.firstOrNull { it.peer == peer }
        if (to != null && to.id >= 0 || now() - began > 8_000) go(to) else timer.schedule({ main { whenFound(peer, go) } }, 300, TimeUnit.MILLISECONDS)
    }

    private var lastQueued = 0
    private var looking = false
    /** Whether the person here has stopped what's on its way. */
    private var stopped = false
    private var fromQueue = false
    /** Those that a watched folder waits for, by their number in the queue, and the one that's on its way. */
    private val overs = HashMap<Int, (List<OutFile>) -> Unit>()
    private var over: ((List<OutFile>) -> Unit)? = null

    val queue = QueueActions(
        pick = { to ->
            state.next?.let { n -> state = state.copy(next = n.copy(to = to, put = emptyMap())) }
            if (state.nextGoing?.offered.orEmpty().none { it.id.isNotEmpty() }) enqueue()
        },
        putIn = { files, spot -> state.next?.let { n -> state = state.copy(next = n.copy(put = n.put + files.map { it.ref to spot })) } },
        settle = {
            state.next?.let { n -> n.to?.peer?.let { remember(it, state.of(n)) } }
            enqueue()
        },
        unpick = { state = state.copy(next = state.next?.copy(to = null, put = emptyMap())) },
        clear = { state = state.copy(next = null) },
        take = { id ->
            val q = state.queue.firstOrNull { it.id == id }
            state = state.copy(queue = state.queue.filter { it.id != id })
            if (q != null) overs.remove(id)?.invoke(q.files)
        },
        again = { id ->
            state = state.copy(queue = state.queue.map { if (it.id == id) it.copy(why = null) else it })
            goOn()
        },
    )

    private fun enqueue() {
        val n = state.next ?: return
        if (n.to == null) return
        state = state.copy(next = null)
        enqueue(n)
    }

    private fun enqueue(n: Next) {
        val to = n.to ?: return
        // Whoever is far away has a queue of their own, which also waits for them.
        if (to.id < 0) return state.of(n).let { s -> far?.get(to.id)?.send(Parcel(s.placed(), s.stage())) ?: Unit }
        val peer = to.peer ?: hub[to.id]?.peerId ?: return
        state = state.copy(queue = state.queue + Queued(++lastQueued, peer, to.name, n.files, n.put))
        goOn()
    }

    /** Starts with what's next, as soon as nothing else is going on. */
    private fun goOn() {
        val s = state
        // Whatever is in the way is over at some point, and doesn't always say so.
        if (s.queue.any { it.why == null } && !looking) {
            looking = true
            timer.schedule({ main { looking = false; goOn() } }, 3, TimeUnit.SECONDS)
        }
        if (busy || s.files.isNotEmpty() || s.adding || s.peer != null || s.movingTo != null || s.progress?.finished == false) return
        val q = s.queue.firstOrNull { it.why == null && s.there(it.peer) && now() >= it.after } ?: return
        val to = s.connected.first { it.peer == q.peer }
        state = s.tidied().copy(queue = s.queue - q, files = q.files, images = emptyMap(), to = to.id, toPeer = q.peer, put = q.put, settled = true)
        loadImages()
        show()
        send()
        fromQueue = true
        if (busy) {
            over = overs.remove(q.id)
            return
        }
        // Its connection has only just gone. It's its turn again when that's back.
        state = state.copy(queue = listOf(q) + state.queue, files = emptyList(), to = null, toPeer = null, put = emptyMap(), notice = null)
    }

    /** One is over. Whatever didn't get there makes room for the next one, instead of holding it up. */
    private fun afterThat(p: Progress) {
        val s = state
        val waits = fromQueue && (p.outcome == Outcome.LOST || p.outcome == Outcome.BUSY)
        fromQueue = false
        if (p.sending) over?.let { say ->
            over = null
            val left = if (p.outcome == Outcome.DONE && p.failedFiles == 0) emptyList() else s.files
            // They stay in their folder, and go again from there.
            if (left.isNotEmpty()) {
                previews.clear()
                state = state.tidied().copy(files = emptyList(), images = emptyMap(), to = null, toPeer = null, put = emptyMap(), settled = false)
            }
            say(left)
            return goOn()
        }
        if (p.sending && s.via >= 0 && (s.queue.isNotEmpty() || waits)) {
            val good = p.outcome == Outcome.DONE && p.failedFiles == 0
            val peer = s.toPeer
            if (!good && s.files.isNotEmpty() && peer != null) {
                val rest = Queued(++lastQueued, peer, store.name(peer) ?: nameOf(s.via), s.files, s.put)
                previews.clear()
                state = s.copy(
                    progress = null, files = emptyList(), images = emptyMap(), to = null, toPeer = null, put = emptyMap(), settled = false,
                    queue = if (stopped) s.queue else s.queue.putBack(rest, p, now()),
                )
            }
        }
        goOn()
    }

    private fun loadImages() {
        for (f in state.bundles.take(Link.MAX_ITEMS).map { it.face }) if (f.ref !in state.images) work.execute {
            val image = Pictures.of(f.ref as File) ?: return@execute
            val small = Pictures.small(image)
            val bitmap = image.toComposeImageBitmap()
            main {
                if (small != null) previews[f.ref] = small
                state = state.copy(images = state.images + (f.ref to bitmap))
                val at = state.bundles.indexOfFirst { it.face == f }
                if (small != null && at in 0 until Link.MAX_ITEMS && state.scene == Scene.ARMED) aimed()?.preview(at, small)
            }
        }
    }

    /** The connection to whoever the files are for, if that's someone nearby. */
    private fun aimed() = state.aim?.let { hub[it.id] }

    private fun DeskState.stage() = Stage(files.size, files.sumOf { it.size }, bundles.take(Link.MAX_ITEMS).map { it.item }, look.colors.map { it.toArgb() })

    /** Lets the phone show what is on its way. */
    private fun show() {
        val s = state
        if (s.files.isEmpty() || s.aim == null || busy) return
        state = s.copy(toPeer = s.aim?.peer)
        val link = aimed() ?: return
        shown = s.aim?.id
        link.stage(s.stage())
        s.bundles.take(Link.MAX_ITEMS).forEachIndexed { i, b -> previews[b.face.ref]?.let { link.preview(i, it) } }
        state = state.copy(flashes = s.flashes + 1)
    }

    private var shown: Int? = null

    /** They were shown to someone, but aren't for them after all. */
    private fun hide() {
        shown?.let { hub[it]?.stage(null) }
        shown = null
    }

    /** Picks who the files are for, or lets the person pick again. */
    fun aim(id: Int?) {
        if (busy) return
        hide()
        val peer = state.targets.firstOrNull { it.id == id }?.peer
        state = state.copy(to = id, toPeer = peer, open = id == null, put = if (peer == state.toPeer) state.put else emptyMap(), settled = false, flashes = state.flashes + if (id != null && id < 0) 1 else 0)
        show()
    }

    fun clear() {
        if (busy) return
        hide()
        previews.clear()
        state = state.tidied().copy(files = emptyList(), images = emptyMap(), to = null, toPeer = null, open = false, put = emptyMap(), settled = false)
        goOn()
    }

    /** [position] is how far the middle of the pile is above the bottom of the window, in dp. */
    fun drag(position: Float) {
        val now = System.nanoTime() / 1_000_000
        if (now - draggedAt < 12 && position > -150f) return
        draggedAt = now
        aimed()?.drag(position)
    }

    fun send() {
        val id = state.aim?.id ?: return
        state.aim?.peer?.let { setFront(store.front.used(it)) }
        if (id < 0) return sendFar(id)
        batch = state.files
        val placed = state.placed()
        shown = null
        state = state.copy(via = id)
        val going = hub[id]?.session?.send(placed) == true
        if (!going) state = state.copy(notice = "The connection dropped. Try again in a moment.")
    }

    /** Whether files are on their way right now. */
    val moving get() = busy

    /** False when files are on their way. Then the person is asked first. */
    fun mayQuit(): Boolean {
        if (!busy && !queued) return true
        state = state.copy(quitting = true)
        onWanted()
        return false
    }

    fun keepGoing() {
        state = state.copy(quitting = false)
    }

    fun cancel() {
        stopped = true
        hub.cancel()
        far?.everyone?.forEach { if (it.link.busy) it.link.session?.cancel() }
    }

    fun finish() {
        state = state.tidied()
        goOn()
    }

    /** The window has been closed, so it opens at home the next time. What didn't get there stays, and so does all that's going on. */
    fun goHome() {
        val failed = state.scene == Scene.TROUBLE
        state = state.tidied().copy(next = null, forAll = null, quitting = false)
        if (failed || state.files.isEmpty()) goOn() else clear()
    }

    private fun DeskState.tidied() = if (progress?.finished != true) this else {
        copy(progress = null, received = emptyList(), peer = null, peerImages = emptyMap(), notice = null)
    }

    fun answerCode(same: Boolean) {
        val asking = state.devices.firstOrNull { it.link is LinkState.Code }
        if (asking != null) hub[asking.id]?.answerCode(same) else if (state.meet != null) meeting.answer(same)
    }

    /** Lets one new phone in, or one new computer. Whoever is connected stays connected. */
    fun pairNew(computer: Boolean = false) {
        if (computer) caller.opens = true
        hub.pair(true)
        state = state.tidied().copy(pairing = !computer, pairingPc = computer)
    }

    fun stopPairing() {
        hub.pair(!store.hasPeers)
        caller.opens = opens
        state = state.copy(pairing = hub.pairing, pairingPc = false)
    }

    /** Whether others may be let in. Windows asks the person about that, so it isn't done for computers that are only ever far away. */
    private val opens get() = store.everyone.any { store.isComputer(it) && !store.isRemote(it) }

    /** Forgets one device, which can't connect after that. */
    fun forget(peer: String) {
        if (store.everyone.singleOrNull() == peer) return forgetAll()
        introducer.forget(peer)
        setFront(store.front.without(listOf(peer)))
        store.forget(peer)
        hub.ready.map { it.link }.filter { it.peerId == peer }.forEach(Link::disconnect)
        state = state.copy(queue = state.queue.filter { it.peer != peer }, offers = state.offers - peer)
        setWatches(store.watches.map { if (it.peer == peer) it.copy(peer = "", spot = "", far = false) else it })
        if (state.toPeer == peer) state = state.copy(to = null, toPeer = null)
        reach()
    }

    fun setSides(sides: Sides) {
        store.sides = sides
        state = state.copy(sides = sides)
    }

    /** They were let go right above that device. */
    fun dropOn(peer: String, files: List<File>) {
        if (!state.there(peer) && state.people.none { it.peer == peer && it.on }) return say("${store.name(peer) ?: "That one"} isn't connected right now.")
        sendTo(peer, files)
    }

    fun setFront(front: Front) {
        store.front = front
        state = state.copy(front = front)
    }

    // --- Getting files from other devices, and letting them ---------------------------------

    private val finder: Finder by lazy {
        Finder(
            Executors.newSingleThreadExecutor { Thread(it, "filex-folders").apply { isDaemon = true } }, main, { ms, f -> timer.schedule({ main(f) }, ms, TimeUnit.MILLISECONDS) },
            OpenFolders(store, home), { store.name(it) ?: "Other device" }, ::give,
            onOffers = { state = state.copy(offers = it) }, onBrowse = { state = state.copy(browse = it) },
            mine = { store.places.takeIf { it.isNotEmpty() }?.let { all -> listOf(Spot("", store.folder.name)) + all.map { it.spot } }.orEmpty() to store.into },
        )
    }

    private fun give(peer: String, parcel: String, files: List<OutFile>) {
        if (!state.there(peer)) {
            val kinds = Chosen.of(files)
            far?.person(peer)?.send(Parcel(files, Stage(files.size, kinds.bytes, kinds.bundles.take(Link.MAX_ITEMS).map { it.item }, state.look.colors.map { it.toArgb() }), id = parcel))
            return
        }
        // They go to the usual folder over there, whatever was picked for other files the last time.
        state = state.copy(queue = state.queue + Queued(++lastQueued, peer, store.name(peer) ?: "Other device", files, files.associate { it.ref to it.place }))
        goOn()
    }

    /** Where files that this computer asks for go, unless the person says otherwise right then. */
    fun setInto(spot: String) {
        store.into = spot
        state = state.copy(into = spot)
    }

    // --- Watched folders ---------------------------------------------------------------------

    private val watcher: Watcher by lazy {
        Watcher(
            File(home, "watched"), Executors.newSingleThreadScheduledExecutor { Thread(it, "filex-watcher").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }, main,
            DeskGrounds(home), ::takesWatched, ::giveWatched, { state = state.copy(watched = it) }, watchMs, pollMs = 20 * watchMs,
        )
    }

    private fun takesWatched(w: Watch): Boolean {
        if (w.spot.isNotEmpty() && state.spots[w.peer].orEmpty().none { it.id == w.spot }) return false
        if (busy || state.queue.any { it.peer == w.peer }) return false
        return state.there(w.peer) || w.far && far?.person(w.peer)?.run { idle && state is LinkState.Ready } == true
    }

    private fun giveWatched(w: Watch, files: List<OutFile>, over: (List<OutFile>) -> Unit): Boolean {
        if (!state.there(w.peer)) {
            val kinds = Chosen.of(files)
            far?.person(w.peer)?.send(Parcel(files, Stage(files.size, kinds.bytes, kinds.bundles.take(Link.MAX_ITEMS).map { it.item }, state.look.colors.map { it.toArgb() }), over = over)) ?: return false
            return true
        }
        val id = ++lastQueued
        overs[id] = over
        state = state.copy(queue = state.queue + Queued(id, w.peer, store.name(w.peer) ?: "Other device", files, files.associate { it.ref to it.place }))
        goOn()
        return true
    }

    val watch = WatchActions(
        set = { w -> setWatches(store.watches.map { if (it.id == w.id) w else it }) },
        stop = { id -> setWatches(store.watches.filter { it.id != id }) },
        everything = { watcher.everything(it) },
    )

    fun watch(folder: File) {
        if (store.watches.size >= Watch.MOST) return
        if (store.watches.any { File(it.folder) == folder }) return say("That one is watched already")
        val place = Place.of(folder)
        // With only one device, there's nothing to choose.
        setWatches(store.watches + Watch(place.spot.id, place.spot.name.ifEmpty { folder.path }, folder.path, state.people.singleOrNull()?.peer.orEmpty()))
    }

    private fun setWatches(all: List<Watch>) {
        store.watches = all
        state = state.copy(watches = all)
        watcher.set(all)
    }

    val get = GetActions(
        open = { finder.open(it) }, into = { finder.into(it) }, enter = { finder.into(it) }, back = { if (!finder.back()) finder.close() }, pick = { finder.pick(it) },
        get = {
            val name = state.browse?.name
            finder.get { n -> if (state.progress == null) say("${files(n)} from $name on the way") }
        },
        again = { finder.again() }, close = { finder.close() }, put = { files, spot -> finder.put(files, spot) },
        unshare = { id -> setShared(store.shared.filter { it.first.id != id }) },
        setMayGet = { peer, may ->
            store.setMayGet(peer, may)
            reach()
            finder.tell()
        },
    )

    /** Lets others get files from [folder], as soon as the person says who. */
    fun share(folder: File) {
        if (store.shared.size >= MOST_PLACES || store.shared.any { it.second == folder }) return
        setShared(store.shared + Place.of(folder).let { Shared(it.spot.id, it.spot.name.ifEmpty { "Folder" }) to folder })
    }

    private fun setShared(all: List<Pair<Shared, File>>) {
        store.shared = all
        state = state.copy(shared = all.map { it.first to it.second.path })
        finder.tell()
    }

    // --- A page for someone without Filex ---------------------------------------------------

    private var handout: Handout? = null
    private var way = 0
    private var handRound = 0

    /** Puts the chosen files on a page nearby. With [other], on the other network that this computer is on. */
    fun hand(other: Boolean = false) {
        val files = state.files
        if (files.isEmpty()) return
        way = if (other) way + 1 else 0
        val mine = ++handRound
        handout?.close()
        handout = null
        val from = store.myName.ifEmpty { "a computer" }
        thread(name = "filex-hand", isDaemon = true) {
            val all = Handout.addresses()
            val at = all.getOrNull(way % all.size.coerceAtLeast(1))
            val page = at?.let { a -> runCatching { Handout(files, from, a, { (it as? File)?.inputStream() }) { t -> main { if (mine == handRound) state = state.copy(hand = state.hand?.copy(taken = t)) } } }.getOrNull() }
            main {
                if (mine != handRound) return@main page?.close() ?: Unit
                handout = page
                state = state.copy(hand = Handing(page?.url, files.size, others = all.size > 1))
            }
            // Gone with the network that it was on.
            while (page != null && mine == handRound) {
                Thread.sleep(5_000)
                if (at !in Handout.addresses()) return@thread main { if (mine == handRound) hand() }
            }
        }
    }

    fun unhand() {
        handRound++
        handout?.close()
        handout = null
        state = state.copy(hand = null)
    }

    fun forgetAll() {
        if (far != null) meeting.stop()
        store.everyone.forEach(introducer::forget)
        setFront(store.front.without(store.everyone))
        if (store.watches.isNotEmpty()) setWatches(store.watches.map { it.copy(peer = "", spot = "", far = false) })
        store.forgetAll()
        reach()
        hub.stop()
        caller.known = emptyList()
        caller.opens = false
        hub.start()
        state = state.copy(devices = emptyList(), link = LinkState.Searching, hasPc = false, to = null, toPeer = null)
        pairNew()
    }

    fun setLook(look: Look) {
        store.look = look
        state = state.copy(look = look)
    }

    fun setFolder(folder: File) {
        store.folder = folder
        state = state.copy(folder = folder)
        tellSpots()
    }

    fun addPlace(folder: File) {
        if (store.places.size >= MOST_PLACES || store.places.any { it.folder == folder }) return
        setPlaces(store.places + Place.of(folder))
    }

    fun renamePlace(id: String, name: String) {
        val new = Place.name(name)
        if (new.isNotEmpty() && store.places.any { it.spot.id == id && it.spot.name != new }) setPlaces(store.places.map { if (it.spot.id == id) it.copy(spot = it.spot.copy(name = new)) else it })
    }

    fun removePlace(id: String) = setPlaces(store.places.filter { it.spot.id != id })

    private fun setPlaces(places: List<Place>) {
        store.places = places
        state = state.copy(places = places)
        tellSpots()
    }

    /** Whether a device may pick one of the places here for what it sends. */
    fun setMayPick(peer: String, may: Boolean) {
        store.setMayPick(peer, may)
        reach()
        tellSpots()
    }

    private fun tellSpots() {
        hub.tellSpots()
        far?.tellSpots()
    }

    /** The chosen files with the folder that each one goes to. Those for the same one go after each other. */
    private fun DeskState.placed() = files.map { it.copy(place = it.place.ifEmpty { going.spot(it) }) }.let { all -> all.groupBy { it.place }.values.flatten() }

    /** Sends [files] to one of the folders on the other computer. The usual one has no name. */
    fun putIn(files: List<OutFile>, spot: String) {
        state = state.copy(put = state.put + files.map { it.ref to spot })
    }

    /** The person is done choosing folders, or wants to choose again. */
    fun settle(done: Boolean) {
        val peer = state.aim?.peer
        if (done && peer != null) remember(peer, state)
        state = state.copy(settled = done)
    }

    /** What went where, for the next time. */
    private fun remember(peer: String, s: DeskState) {
        val went = s.going.remember(s.files)
        store.setWentOf(peer, went)
        state = state.copy(went = state.went + (peer to went))
    }

    /** Gives a device another name here, or this computer everywhere, which [peer] is null for. Nothing at all brings back its own. */
    fun call(peer: String?, name: String) {
        if (peer == null) store.setMyName(name) else store.setName(peer, name)
        state = state.copy(myName = store.myName)
        hub.tellName()
        far?.tellName()
        reach()
    }

    fun cantOpen(name: String) = say("Windows can't open $name")

    /** Moves what has just arrived. */
    fun move(name: String, folder: File) {
        val all = state.received
        if (all.isEmpty() || state.movingTo != null || busy) return
        state = state.copy(movingTo = name)
        work.execute {
            val moved = disk("").move(all, folder)
            main {
                recents.moved(all.zip(moved).associate { (from, to) -> from.file.path to to.kept() })
                state = state.copy(movingTo = null, received = if (state.received == all) moved else state.received, recent = recents.all)
                val left = moved.count { it in all && it.file.parentFile != folder && it.folder?.parentFile != folder }
                if (left > 0) say("${files(left)} couldn't be moved")
            }
        }
    }

    private fun onSpots(peer: String?, spots: List<Spot>) {
        if (peer == null) return
        store.setSpotsOf(peer, spots)
        state = state.copy(spots = state.spots + (peer to spots))
    }

    /** What happens to files that are there already, in one folder. The usual one has no number. */
    fun setTwice(folder: String, twice: Twice) {
        if (folder.isEmpty()) store.twice = twice else store.places = store.places.map { if (it.spot.id == folder) it.copy(twice = twice) else it }
        state = state.copy(twice = store.twice, places = store.places)
        hub.tellSpots()
        far?.tellSpots()
    }

    fun setStaysOpen(stays: Boolean) {
        store.staysOpen = stays
        state = state.copy(staysOpen = stays)
    }

    /** Whether what's copied here goes to the others: text, and with [all] also pictures and files. */
    fun setSharesClips(shares: Boolean, all: Boolean) {
        store.sharesClips = shares
        store.sharesAll = all
        state = state.copy(sharesClips = shares, sharesAll = all)
    }

    /** Whether what's copied here goes to this device too. */
    fun setGetsClips(peer: String, gets: Boolean) {
        store.setGetsClips(peer, gets)
        reach()
    }

    /** Puts Filex on the right-click menu of Windows, or takes it off. */
    fun setMenu(on: Boolean) {
        state = state.copy(menuNote = "One moment.")
        work.execute {
            val now = menu.set(on)
            main {
                state = state.copy(menu = now, menuNote = if (now == on) null else if (on) "Windows didn't allow it." else "Windows didn't take it off. Try again.")
                tellMenu()
            }
        }
    }

    fun setOnMenu(peer: String, on: Boolean) {
        store.setOnMenu(peer, on)
        reach()
    }

    private fun tellMenu() {
        if (state.menu == true) state.people.filter { it.onMenu }.map { it.peer to it.name }.let { work.execute { menu.show(it) } }
    }

    fun setStartsWithWindows(starts: Boolean) {
        work.execute {
            startup.set(starts)
            val now = startup.on
            main { state = state.copy(startsWithWindows = now) }
        }
    }

    /** Tries an address that the person typed in. Returns false when it can't be a phone at home. */
    fun tryAddress(text: String): Boolean {
        // Only plain numbers: a name would have to be looked up on the internet.
        if (!text.trim().matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}"))) return false
        val a = runCatching { InetAddress.getByName(text.trim()) }.getOrNull()?.takeIf(Lan::isPrivate) ?: return false
        caller.known = (listOf(a) + caller.known).distinct().take(3)
        return true
    }

    // --- Far away --------------------------------------------------------------------------

    /** Turns someone on or off. It takes both sides to do that before anything happens. */
    fun setFar(peer: String, on: Boolean) {
        store.setFar(peer, on)
        reach()
    }

    /** Whether files from this device are saved without asking. */
    fun setNoAsk(peer: String, on: Boolean) {
        store.setNoAsk(peer, on)
        reach()
    }

    /** Whether files go straight to this device, where that's possible. It has to be turned on there too. */
    fun setStraight(peer: String, on: Boolean) {
        store.setStraight(peer, on)
        reach()
        far?.person(peer)?.link?.tellStraight()
    }

    // To pair with someone who can't come here: see [Meeting].
    fun meet() {
        if (far == null || busy) return
        if (state.pairingPc) stopPairing()
        state = state.tidied()
        meeting.start()
    }
    fun enter(code: String) = meeting.enter(code)
    fun stopMeeting() = meeting.stop()

    private fun onMeet(m: Meet?) {
        val before = state.meet
        state = state.copy(meet = m)
        if ((m?.over == false) != (before?.over == false)) reach()
        if (m?.link is LinkState.Code && before?.link !is LinkState.Code) {
            onWanted()
            onTell("Someone is there", "Check the number to pair.")
        }
    }

    /** Opens or closes the way to people far away, depending on who is turned on. */
    private fun reach() {
        val far = far
        val everyone = store.everyone
        far?.set(everyone.filter(store::isFar))
        state = state.copy(
            people = everyone.map { peer ->
                val id = far?.person(peer)?.id ?: 0
                (state.people.firstOrNull { it.peer == peer && it.id == id } ?: Person(peer, "", id)).copy(name = store.name(peer) ?: "Other device", link = far?.person(peer)?.state ?: LinkState.Off, computer = store.isComputer(peer), noAsk = store.isNoAsk(peer), getsClips = store.getsClips(peer), mayPick = store.mayPick(peer), mayGet = store.mayGet(peer), onMenu = store.onMenu(peer), mayStraight = store.isStraight(peer))
            }.sortedBy { it.name },
            guests = state.guests.filterKeys { far?.get(it) != null },
            spots = everyone.associateWith(store::spotsOf).filterValues { it.isNotEmpty() }, went = everyone.associateWith(store::wentOf),
        )
        tellMenu()
        if (far == null) return
        if (state.people.any { it.on } || state.meet?.over == false) far.open() else far.close()
    }

    /** Whether something is waiting for someone, so that Filex shouldn't be quit just by closing the window. */
    val waits get() = far?.waits == true || queued
    private val queued get() = state.queue.any { it.why == null && it.id !in overs }

    private fun sendFar(id: Int) {
        val s = state
        if (s.files.isEmpty()) return
        val pictures = s.bundles.take(Link.MAX_ITEMS).mapIndexedNotNull { i, b -> previews[b.face.ref]?.let { i to it } }.toMap()
        far?.get(id)?.send(Parcel(s.placed(), s.stage(), pictures))
        previews.clear()
        // Not from [s]: what's waiting has just been added.
        state = state.tidied().copy(files = emptyList(), images = emptyMap(), to = null, toPeer = null, via = id, put = emptyMap(), settled = false)
    }

    /** What didn't get to someone goes once more. */
    fun again(id: Int) {
        far?.get(id)?.again()
        finish()
    }

    /** Takes back what's waiting for someone. */
    fun takeBack(id: Int) = far?.get(id)?.cancel()

    /** What the person says to files from far away. */
    fun answer(yes: Boolean) {
        val (who, guest) = state.guest ?: return
        val rest = state.guests - who.id
        state = if (yes) state.tidied().copy(guests = rest, via = who.id, peer = guest.stage, peerImages = guest.images, notice = null) else state.copy(guests = rest)
        far?.get(who.id)?.link?.session?.answer(yes)
        // Gone at the very last moment.
        if (yes && state.progress == null) state = state.copy(peer = null, peerImages = emptyMap())
    }

    private fun picture(index: Int, image: ByteArray, show: (ImageBitmap) -> Unit) {
        if (index !in 0 until Link.MAX_ITEMS) return
        work.execute {
            val picture = runCatching {
                Image.makeFromEncoded(image).takeIf { it.width in 1..1024 && it.height in 1..1024 }?.toComposeImageBitmap()
            }.getOrNull() ?: return@execute
            main { show(picture) }
        }
    }

    /** What each person far away has to say. */
    private inner class Away(private val id: Int) : FarEvents {
        override fun onPeerUpdate(data: ByteArray) { far?.get(id)?.link?.let { updates?.onMessage(it, data) } }
        override fun onPeerFinds(data: ByteArray) { far?.get(id)?.link?.let { finder.onMessage(it, data) } }
        override fun onPeerHello(data: ByteArray) { far?.get(id)?.link?.let { introducer.onMessage(it, data) } }

        override fun onPeerSpots(spots: List<Spot>) = onSpots(far?.get(id)?.peer, spots)

        private val mine get() = state.via == id
        private val name get() = state.people.firstOrNull { it.id == id }?.name ?: "Someone"
        private val getting get() = mine && state.progress?.let { !it.sending && !it.finished } == true

        private fun person(change: (Person) -> Person) { state = state.copy(people = state.people.map { if (it.id == id) change(it) else it }) }
        private fun guest(change: (Guest) -> Guest) { state = state.copy(guests = state.guests + (id to change(state.guests[id] ?: Guest()))) }

        override fun onLink(state: LinkState) {
            person { it.copy(link = state, name = store.name(it.peer) ?: it.name) }
            updates?.onLink(id, far?.get(id)?.link, state)
            introducer.onLink(id, far?.get(id)?.link, state)
            finder.onLink(far?.get(id)?.link, state)
            if (state is LinkState.Ready && store.watches.isNotEmpty()) watcher.hurry()
        }

        override fun onStraight(on: Boolean) = person { it.copy(straight = on) }

        override fun onWaiting(parcels: List<Parcel>) = person { p ->
            p.copy(waiting = parcels.sumOf { it.files.size }, asked = parcels.firstOrNull()?.arrived == true, stuck = parcels.firstOrNull()?.stuck)
        }

        override fun onRefused(parcel: Parcel) {
            say("$name said no to ${files(parcel.files.size)}")
            onTell("$name said no", files(parcel.files.size))
        }

        override fun onAsked(ask: Ask?) {
            if (ask == null) {
                state = state.copy(guests = state.guests - id)
                return
            }
            guest { it.copy(ask = ask) }
            if (!ask.again) onTell("$name has ${files(ask.count)} for you", "Open Filex to take a look.")
        }

        override fun onPeerStage(stage: Stage?) {
            if (stage == null) {
                if (state.guests[id]?.ask == null) state = state.copy(guests = state.guests - id)
            } else if (getting) {
                state = state.copy(peer = stage, peerImages = emptyMap())
            } else {
                guest { it.copy(stage = stage, images = emptyMap()) }
            }
        }

        override fun onPeerPreview(index: Int, image: ByteArray) = picture(index, image) { p ->
            if (id in state.guests) guest { it.copy(images = it.images + (index to p)) }
            else if (mine && state.peer != null) state = state.copy(peerImages = state.peerImages + (index to p))
        }

        override fun onProgress(progress: Progress) {
            if (progress.finished && !progress.sending) far?.get(id)?.peer?.let { keep("far/$it") }
            if (!mine) {
                if (progress.finished) return ended(progress)
                state = state.copy(via = id, peer = null, peerImages = emptyMap())
            }
            if (!progress.sending || progress.outcome != Outcome.LOST) return this@Desk.onProgress(progress)
            // Nothing for the person to do about it. It goes on by itself.
            state = state.copy(progress = null, notice = "The connection dropped. The rest goes when it's back.")
            main(::showAside)
        }

        override fun onUnsent(unsent: List<OutFile>) = Unit
        override fun onBump() = Unit
        override fun onPeerDrag(position: Float) = Unit
    }

    // --- News from the connections ---------------------------------------------------------

    /** What each device nearby has to say. */
    private inner class Side(private val id: Int) : Link.Events {
        private val mine get() = state.via == id

        override fun onPeerUpdate(data: ByteArray) { hub[id]?.let { updates?.onMessage(it, data) } }
        override fun onPeerGoods(data: ByteArray) { hub[id]?.let { carrier.onMessage(it, data) } }
        override fun onPeerFinds(data: ByteArray) { hub[id]?.let { finder.onMessage(it, data) } }
        override fun onPeerHello(data: ByteArray) { hub[id]?.let { introducer.onMessage(it, data) } }

        override fun onLink(state: LinkState) {
            updates?.onLink(id, hub[id], state)
            introducer.onLink(id, hub[id], state)
            finder.onLink(hub[id], state)
            if (state is LinkState.Ready && store.watches.isNotEmpty()) watcher.hurry()
            if (state !is LinkState.Ready) hub[id]?.let(carrier::gone)
            val before = this@Desk.state
            val there = state is LinkState.Ready || state is LinkState.Code || state is LinkState.Outdated
            val new = state is LinkState.Ready && before.devices.none { it.id == id && it.link is LinkState.Ready }
            val peer = hub[id]?.peerId
            val devices = before.devices.filter { it.id != id } + listOfNotNull(Device(id, state, peer, isComputer(id)).takeIf { there })
            val ready = devices.filter { it.link is LinkState.Ready }.sortedBy { it.id }
            this@Desk.state = before.copy(
                devices = devices.sortedBy { it.id }, pairing = hub.pairing && before.pairing, pairingPc = hub.pairing && before.pairingPc,
                link = (devices.firstOrNull { it.link is LinkState.Code } ?: ready.firstOrNull { it.id == before.via } ?: ready.firstOrNull() ?: devices.firstOrNull())?.link ?: LinkState.Searching,
                peer = before.peer.takeIf { !mine || there }, flashes = before.flashes + if (new) 1 else 0,
            )
            caller.again(connected = ready.isNotEmpty())
            if (state is LinkState.Code) onWanted()
            if (!new) {
                if (shown == id && !there) shown = null
                return
            }
            if (peer != null && hub.isComputer(id)) store.setComputer(peer, true)
            if (peer != null) store.setRemote(peer, false)
            caller.opens = opens || this@Desk.state.pairingPc
            this@Desk.state = this@Desk.state.copy(hasPc = caller.opens)
            hub.at(id)?.let { a -> store.addresses = (listOf(a) + store.addresses).distinct().take(4).also { caller.known = it } }
            reach()
            // Its connection is still settling in, so let that finish first.
            main {
                if (this@Desk.state.aim?.id == id && shown != id) show()
                goOn()
            }
        }

        override fun onBump() = Unit

        override fun onPeerStage(stage: Stage?) {
            if (stage != null) {
                if (busy || state.peer != null && !mine) return
                peerDrag.floatValue = FAR
                state = state.tidied().copy(via = id, peer = stage, peerImages = emptyMap(), flashes = state.flashes + 1)
                if (!quiet(hub[id]?.peerId)) onWanted()
            } else if (mine && state.progress?.sending != false) {
                state = state.copy(peer = null, peerImages = emptyMap())
            }
        }

        override fun onPeerPreview(index: Int, image: ByteArray) {
            if (mine && state.peer != null) picture(index, image) { p -> if (state.peer != null) state = state.copy(peerImages = state.peerImages + (index to p)) }
        }

        override fun onPeerDrag(position: Float) {
            if (mine) peerDrag.floatValue = position
        }

        override fun onPeerSpots(spots: List<Spot>) = onSpots(hub[id]?.peerId, spots)

        override fun onPeerClip(text: String) {
            // On a phone, the person tapped something to send this. Another computer does it by itself, so that depends on the setting.
            if (isComputer(id) && !state.sharesClips) return
            fromPhone = text.replace("\r\n", "\n")
            put { it.put(text) }
            say("Copied from ${state.devices.firstOrNull { it.id == id }?.name ?: "your phone"}. Paste it anywhere.")
        }

        override fun onUnsent(unsent: List<OutFile>) = this@Desk.onUnsent(unsent)

        override fun onProgress(progress: Progress) {
            if (progress.finished && !progress.sending) keep(inbox(id))
            if (!mine) {
                if (progress.finished) return ended(progress)
                state = state.copy(via = id, peer = null, peerImages = emptyMap())
            }
            this@Desk.onProgress(progress)
        }
    }

    /** One that was found by its address alone doesn't say, but it may have before. */
    private fun isComputer(id: Int) = hub.isComputer(id) || hub[id]?.peerId?.let(store::isComputer) == true

    /** Whether files from this one come in without a word. */
    private fun quiet(peer: String?) = peer != null && store.isNoAsk(peer)

    private fun say(text: String) {
        state = state.copy(notice = text)
        val round = ++noticeRound
        timer.schedule({ main { if (round == noticeRound) state = state.copy(notice = null) } }, 5, TimeUnit.SECONDS)
    }

    private fun onUnsent(unsent: List<OutFile>) {
        // What didn't arrive stays, so that sending again sends only that.
        val gone = batch.toHashSet()
        val files = unsent + state.files.filter { it !in gone }
        val kept = files.mapTo(HashSet(), OutFile::ref)
        state = state.copy(files = files, images = state.images.filterKeys { it in kept }, put = state.put.filterKeys { it in kept }, settled = state.settled && files.isNotEmpty())
    }

    private var noticeRound = 0
    /** The other way, while both send at once. Its turn on the screen comes when the first one is over. */
    private var aside: Progress? = null
    private var getting = false
    private val pace = ArrayDeque<Pair<Long, Long>>()
    private var shownAt = 0L

    private fun onProgress(progress: Progress) {
        if (!progress.sending) {
            // After the connection dropped, the rest joins what's there already.
            if (!getting && !progress.again) state = state.copy(received = emptyList())
            getting = !progress.finished
        }
        show(progress)
    }

    /** The end of something that isn't on the screen any more. */
    private fun ended(progress: Progress) {
        if (!progress.sending) getting = false
    }

    private fun showAside() {
        val next = aside ?: return
        aside = null
        show(next)
    }

    private fun show(progress: Progress) {
        val before = state.progress
        if (before?.finished == false && before.sending != progress.sending) {
            aside = progress
            return
        }
        // This is newer than what was put aside.
        if (aside?.sending == progress.sending) aside = null
        val now = System.nanoTime() / 1_000_000
        val starting = before == null || before.finished
        if (starting) {
            pace.clear()
            shownAt = 0
            tidyRound++
            stopped = false
        }
        pace.addLast(now to progress.doneBytes)
        while (pace.size > 2 && now - pace.first().first > 3_000) pace.removeFirst()
        val speed = if (now - shownAt > 700) {
            shownAt = now
            val (t, b) = pace.first()
            if (now - t > 300) (progress.doneBytes - b) * 1000 / (now - t) else 0
        } else {
            state.speed
        }
        state = state.copy(
            progress = progress, speed = if (starting) 0 else speed, notice = null, quitting = state.quitting && !progress.finished,
        )
        if (progress.finished) {
            // Someone far away may have been waiting for this one to finish.
            main {
                afterThat(progress)
                far?.go()
            }
            val bad = state.scene == Scene.TROUBLE
            val partly = !progress.sending && (progress.outcome != Outcome.DONE || progress.failedFiles > 0)
            if (bad || partly) state.words().let { (title, detail) -> onTell(title, detail) }
            // Nobody was looking, so there's nothing to click away later. It's in Recent.
            else if (!progress.sending && isHidden() && quiet(state.devices.firstOrNull { it.id == state.via }?.peer ?: state.people.firstOrNull { it.id == state.via }?.peer)) main(::finish)
            if (!bad || aside?.finished == false) main(::showAside)
        }
        // "Sent" has nothing left to do, so it goes by itself.
        if (progress.sending && progress.outcome == Outcome.DONE && progress.failedFiles == 0) {
            val round = ++tidyRound
            timer.schedule({ main { if (round == tidyRound) finish() } }, 6, TimeUnit.SECONDS)
        }
    }

    private companion object {
        /** Well below the top edge of the phone, which is out of sight here. */
        const val FAR = 1000f
        const val MOST = MOST_FILES_AT_ONCE
        const val MOST_PLACES = 30
    }
}

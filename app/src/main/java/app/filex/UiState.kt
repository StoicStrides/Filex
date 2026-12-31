package app.filex

import app.filex.core.Watched
import app.filex.core.Watch
import app.filex.core.Browse
import app.filex.core.Shared
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import app.filex.core.Ask
import app.filex.core.BumpDetector
import app.filex.core.Copying
import app.filex.core.Going
import app.filex.core.Hello
import app.filex.core.Kept
import app.filex.core.Link
import app.filex.core.LinkState
import app.filex.core.News
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Part
import app.filex.core.Progress
import app.filex.core.Recent
import app.filex.core.Spot
import app.filex.core.Stage
import app.filex.core.Update
import app.filex.core.top
import app.filex.core.Twice
import app.filex.core.Chosen

/** One of the computers, with its connection's number. */
data class Computer(val id: Int, val link: LinkState, val peer: String? = null) {
    val name get() = (link as? LinkState.Ready)?.name.orEmpty()
}

/** [dir] is the folder that it came in, if any, and [where] is what people call the place it's saved in. */
data class Received(
    val uri: Uri, val name: String, val mime: String,
    val dir: String = "", val where: String = "", val kind: Kind = Kind.FILES,
    /** The connection that it came over. */
    val over: String = "", val size: Long = -1,
) {
    val isApp get() = name.endsWith(".apk", ignoreCase = true)
    /** What it says may be all that matters. */
    val isText get() = name.endsWith(".txt", ignoreCase = true)
    fun kept() = Kept(uri.toString(), name, mime, top(dir), where)
}

/** Where the things that just arrived were moved to. [kind] is what they are, if they're all the same. */
data class Moved(val folder: Uri, val name: String, val kind: Kind?, val always: Boolean = false)

/** One of several phones nearby that can all get the same files. */
data class Friend(
    val peer: String, val name: String,
    /** Their connection's number. */
    val id: Int,
    val link: LinkState,
    /** Left out by the person. */
    val out: Boolean = false,
    val progress: Progress? = null,
) {
    val there get() = link is LinkState.Ready
    val moving get() = progress?.finished == false
    val done get() = progress?.outcome == Outcome.DONE && progress.failedFiles == 0
    /** Can have the files now, for the first time or once more. */
    val open get() = there && !moving && !done

    /** What it says below their name. */
    fun words() = when {
        moving -> if (progress!!.doneBytes > 0) "${(progress.share * 100).toInt()}%" else if ((link as? LinkState.Ready)?.joining == true) "Connecting" else "Starting"
        done -> "Got it"
        progress?.outcome == Outcome.CANCELLED -> "Stopped"
        progress?.outcome == Outcome.NO_ROOM -> "Too full"
        progress?.outcome == Outcome.BUSY -> "Busy"
        progress != null -> if (there) "Try again" else "Gone"
        link is LinkState.Code -> "Waiting for a yes"
        out -> "Left out"
        link is LinkState.Ready -> if (link.fast) "Ready" else if (link.joining) "Connecting" else "Ready, but slow"
        else -> "Connecting"
    }
}

data class UiState(
    val allowed: Boolean = true,
    /** The other phone. */
    val link: LinkState = LinkState.Off,
    val pcs: List<Computer> = emptyList(),
    val hasPc: Boolean = false,
    val pairingPc: Boolean = false,
    /** Pairing with someone far away, by a code. */
    val meet: Meet? = null,
    /** Everyone that this phone is paired with. */
    val people: List<Person> = emptyList(),
    val guests: Map<Int, Guest> = emptyMap(),
    /** Several phones nearby are asked to come, and [friends] have. */
    val gathering: Boolean = false,
    val friends: List<Friend> = emptyList(),
    val farMobile: Boolean = false,
    val farAlways: Boolean = false,
    /** How far this phone is with connecting to Tor. It's there at 100. */
    val tor: Int = 0,
    val trouble: Trouble? = null,
    /** Someone is turned on, but there's no Wi-Fi, and mobile data isn't allowed. */
    val farPaused: Boolean = false,
    /** Who the files on the screen are for, or from: a computer's or a person's number, or [Engine.PHONE]. */
    val via: Int = Engine.PHONE,
    /** Whether computers can reach this phone while Filex is closed. */
    val background: Boolean = false,
    /** Whether what's copied on a computer ends up on this phone's clipboard. */
    val takesClips: Boolean = true,
    /** Whether what's copied here goes to computers when Filex opens. */
    val sendsClips: Boolean = false,
    /** What happens to files that are there already. */
    val twice: Map<Kind, Twice> = emptyMap(),
    /** Where this phone is on the home network, for typing in on a computer that can't find it. */
    val address: String? = null,
    val pairing: Boolean = false,
    val files: List<OutFile> = emptyList(),
    val images: Map<Any, ImageBitmap> = emptyMap(),
    /** Who the other phone is, while it's nearby. */
    val nearby: String? = null,
    val adding: Boolean = false,
    val armed: Boolean = false,
    /** Bumped with nothing chosen yet, so choosing something goes straight on. */
    val waitingForFiles: Boolean = false,
    val progress: Progress? = null,
    /** Bytes per second, or 0 while that isn't known. */
    val speed: Long = 0,
    /** Why it's slower than before, if that's clear. */
    val slow: String? = null,
    val peer: Stage? = null,
    val peerImages: Map<Int, ImageBitmap> = emptyMap(),
    val received: List<Received> = emptyList(),
    /** What arrived lately, also after it has left the screen. */
    val recent: List<Recent> = emptyList(),
    /** How many of them have been moved to another folder so far, while that goes on. */
    val moving: Int? = null,
    val moved: Moved? = null,
    /** The folders on computers, by who they belong to, and which ones were picked there the last time. */
    val spots: Map<String, List<Spot>> = emptyMap(),
    val went: Map<String, Map<String, String>> = emptyMap(),
    /** Which of those the chosen files go to, and whether the person is done with that. */
    val put: Map<Any, String> = emptyMap(),
    val settled: Boolean = false,
    /** What this phone is called on the others. */
    val myName: String = "",
    /** The folders that the person picked for saving things in. */
    val places: Map<Kind, String> = emptyMap(),
    /** Those that others can pick for what they send. */
    val own: List<Own> = emptyList(),
    /** Those that others can get files from, with what people call the folder. */
    val shared: List<Pair<Shared, String>> = emptyList(),
    /** The folders on devices that are connected, by who they belong to, and what the person sees while looking there. */
    val offers: Map<String, List<Shared>> = emptyMap(), val browse: Browse? = null,
    val front: Front = Front(),
    /** Folders whose new files go to another device, and how each of them is doing. */
    val watches: List<Watch> = emptyList(), val watched: Map<String, Watched> = emptyMap(),
    /** Where files that this phone asks for usually go. */
    val into: String = "",
    /** A page with the chosen files, for someone without Filex. */
    val hand: Handing? = null,
    /** Goes up by one with every bump, to set off the glow. */
    val bumps: Int = 0,
    val threshold: Float = BumpDetector.NORMAL,
    val look: Look = Look(),
    /** Another device would like this one to be paired with someone, and what's being copied from here. */
    val hello: Hello? = null, val copying: List<Copying> = emptyList(),
    /** What goes next, in this order, and what the person is adding to that right now. */
    val queue: List<Queued> = emptyList(),
    val next: Next? = null,
    /** A newer version of Filex, and what changed in this one if the person hasn't seen that yet. */
    val update: Update? = null,
    val news: List<News> = emptyList(),
    /** A download with every version in it, until the person says what to do with it. */
    val forAll: Uri? = null,
    /** The photos on this phone, while the person picks some. */
    val gallery: Gallery? = null,
    /** Whether there's something to paste. */
    val pastes: Boolean = false,
    val notice: String? = null,
    val version: String = "",
) {
    /** Nothing is going on, and nothing is chosen. */
    val home get() = files.isEmpty() && (scene == Scene.IDLE || scene == Scene.SEARCHING)

    val scene: Scene
        get() = when {
            !allowed -> Scene.PERMISSION
            code != null -> Scene.CODE
            gathering -> if (friends.any { it.moving }) Scene.SHARING else if (friends.any { it.progress != null }) Scene.SHARED else Scene.GATHERING
            progress != null -> when {
                !progress.finished -> if (progress.sending) Scene.SENDING else Scene.GETTING
                progress.sending && progress.outcome == Outcome.DONE && progress.failedFiles == 0 -> Scene.SENT
                !progress.sending && progress.doneFiles + progress.already > 0 -> Scene.GOT
                else -> Scene.TROUBLE
            }
            meet != null && peer == null && !armed -> Scene.MEET
            pairingPc -> Scene.PAIR_PC
            armed -> Scene.ARMED
            peer != null -> Scene.PEER_ARMED
            guest != null -> Scene.ASKED
            oldPc || computers.isEmpty() && (away.isEmpty() || pairing) && (link is LinkState.Outdated || link is LinkState.Problem) -> Scene.PROBLEM
            computers.isEmpty() && (away.isEmpty() || pairing) && link !is LinkState.Ready -> Scene.SEARCHING
            files.isNotEmpty() -> Scene.CHOSEN
            else -> Scene.IDLE
        }

    /** Where things stand with someone far away. Never blames them for something on this side. */
    fun standing(p: Person) = when {
        p.link is LinkState.Ready -> "Connected"
        farPaused -> "Waiting for Wi-Fi"
        tor < 100 -> torWords(tor, trouble)
        else -> if (p.computer) "Looking for it" else "Looking for their phone"
    }

    /** The computers that are connected. */
    val computers get() = pcs.filter { it.link is LinkState.Ready }

    /** Those who can be sent something from far away. Whoever is nearby is better off with a bump. */
    val away get() = people.filter { p -> p.on && p.peer != nearby && computers.none { it.peer == p.peer } }

    /** The first one who would like to send something. */
    val guest get() = guests.entries.firstOrNull { it.value.ask != null }?.let { (id, g) -> people.firstOrNull { it.id == id }?.let { it to g } }
    private val oldPc get() = pcs.any { it.link is LinkState.Outdated }
    private val pcCode get() = pcs.firstNotNullOfOrNull { it.link as? LinkState.Code }
    /** Someone new among several, whose code hasn't been looked at yet. Never in the middle of sending. */
    val newFriend get() = friends.firstOrNull { (it.link as? LinkState.Code)?.waiting == false }?.takeIf { friends.none { f -> f.moving } }
    val code get() = pcCode ?: (newFriend?.link as? LinkState.Code) ?: (link as? LinkState.Code) ?: (meet?.link as? LinkState.Code)

    /** Whether the person is looking at what they've chosen, and hasn't said who it's for. */
    val choosing get() = files.isNotEmpty() && scene.let { it == Scene.CHOSEN || it == Scene.SEARCHING || it == Scene.TROUBLE || it == Scene.PROBLEM }

    val targets: List<Target>
        get() {
            val near = (link as? LinkState.Ready)?.let { Target(Engine.PHONE, it.name, if (it.fast) "Nearby" else if (it.joining) "Connecting" else "Nearby, slow", peer = nearby) }
            return listOfNotNull(near) + computers.map { Target(it.id, it.name, "Computer", screen = true, peer = it.peer) } +
                away.map { Target(it.id, it.name, if (it.link is LinkState.Ready) "Far away" else "Not here yet", it.link is LinkState.Ready, it.computer, it.peer) }
        }

    /** Which devices have something to get. */
    val gets get() = offers.keys.map { p -> p to (people.firstOrNull { it.peer == p }?.name ?: "Other device") }.sortedBy { it.second }

    /** The places that the chosen files can go to on the computer that they're for. */
    val toPeer get() = if (via == Engine.PHONE) nearby else if (via > 0) pcs.firstOrNull { it.id == via }?.peer else people.firstOrNull { it.id == via }?.peer
    private fun sentTo(p: Progress) = if (going.offered.isEmpty() || p.parts.isEmpty()) "" else ", in ${p.stops { going.name(it.place) ?: going.name("") ?: USUAL }.map { it.name.replaceFirstChar { c -> if (it.name == USUAL) c.lowercaseChar() else c } }.list()}"
    val going by lazy { Going(toPeer?.let { spots[it] }.orEmpty(), put, toPeer?.let { went[it] }.orEmpty()) }
    /** The same as if [n] was all that's chosen. */
    fun of(n: Next) = copy(files = n.files, put = n.put, via = n.to?.id ?: Engine.PHONE, progress = null, settled = false)
    val nextGoing get() = next?.takeIf { it.to != null }?.let { of(it).going }
    /** The number of a device that's nearby and connected. */
    fun near(peer: String) = if (nearby == peer && link is LinkState.Ready) Engine.PHONE else computers.firstOrNull { it.peer == peer }?.id
    val queued get() = queue.any { it.why == null }

    /** Whether there are folders to choose from. The usual one alone isn't a choice. */
    val picks get() = going.offered.any { it.id.isNotEmpty() }
    val asksFolder get() = scene == Scene.ARMED && picks && !settled

    /** The folders that files are flowing into right now, here or on the computer. Empty when it isn't known where they go. */
    val stops: List<Stop>
        get() = progress?.takeIf { !it.finished && !gathering }?.let { p ->
            if (!p.sending) p.stops(::folderFor) else if (going.offered.isEmpty()) emptyList() else p.stops { going.name(it.place) ?: going.name("") ?: USUAL }
        }.orEmpty()

    /** What people call the folder where something of this kind is saved. */
    private fun folderFor(p: Part): String {
        own.firstOrNull { it.spot.id == p.place }?.let { return it.spot.name }
        val kind = if (p.kind == "audio") Kind.MUSIC else if (p.kind == "image" || p.kind == "video") Kind.PICTURES else Kind.FILES
        return places[kind]?.substringAfterLast('/') ?: when (p.kind) {
            "audio" -> "Music"
            "image" -> "Pictures"
            "video" -> "Movies"
            else -> "Download"
        }
    }

    /** Who's still to get what didn't make it, when that's on the screen. */
    val retry get() = people.firstOrNull { it.id == via && it.stuck != null }?.takeIf { scene == Scene.TROUBLE }

    /** Those who get the files with the next swipe. */
    val chosen get() = friends.filter { it.there && !it.out }
    private val sharing get() = friends.mapNotNull { it.progress }.filter { !it.finished || it.outcome == Outcome.DONE }

    /** How far whatever is on its way has come, from 0 to 1. */
    val share get() = if (!gathering) progress?.share ?: 0f else sharing.sumOf { it.totalBytes }.let { all -> if (all > 0) (sharing.sumOf { it.doneBytes }.toFloat() / all).coerceIn(0f, 1f) else 0f }

    /** Whether this phone is connected and has nothing to do, so that it can join someone who asks several to come. */
    /** Whether the chosen files are still needed. */
    val holds get() = files.isNotEmpty() || next != null || queue.isNotEmpty() || adding || progress?.let { it.sending && !it.finished } == true || people.any { it.waiting > 0 }
    val idle get() = link is LinkState.Ready && !gathering && files.isEmpty() && !armed && peer == null && progress?.finished != false && moving == null
    private val connectingWifi get() = via == Engine.PHONE && (link as? LinkState.Ready)?.joining == true
    val phoneName get() = (link as? LinkState.Ready)?.name

    /** What to call whoever the files are for, or from. */
    val other get() = if (scene == Scene.ASKED) guest!!.first.name else if (via < 0) people.firstOrNull { it.id == via }?.name ?: "the other phone"
        else if (via == Engine.PHONE) phoneName ?: "the other phone" else computers.firstOrNull { it.id == via }?.name ?: "your computer"

    private val theirs get() = scene == Scene.PEER_ARMED || scene == Scene.ASKED || scene == Scene.GETTING || scene == Scene.GOT
    private val shown get() = if (scene == Scene.ASKED) guest?.second?.stage else peer

    val peerGlow get() = shown?.glow.orEmpty()

    /** The files that were chosen, with those from the same folder together. */
    val bundles get() = Chosen.of(files).bundles

    val cards: List<Card>
        get() = when {
            !theirs -> bundles.take(Link.MAX_ITEMS).map { Card(it.name, it.mime, images[it.face.ref], it.item.count) }
            shown?.items?.isNotEmpty() == true -> {
                val pictures = if (scene == Scene.ASKED) guest!!.second.images else peerImages
                shown!!.items.mapIndexed { i, f -> Card(f.name, f.mime, pictures[i], f.count) }
            }
            // The files came without previews.
            else -> List((progress?.count ?: guest?.second?.ask?.count ?: 1).coerceAtMost(3)) { Card("File", "", null) }
        }

    /** Changes when a different pile appears, so that it makes an entrance. */
    val cardsKey get() = if (theirs) "theirs" else "mine"

    val stats: String
        get() = when {
            // The first part came before the connection dropped.
            scene == Scene.GOT && progress!!.again -> files(received.size)
            scene == Scene.GOT -> "${files(progress!!.doneFiles)} · ${size(progress.doneBytes)}"
            scene == Scene.ASKED -> guest!!.second.ask!!.let { "${files(it.count)} · ${size(it.bytes)}" }
            theirs && progress != null -> "${files(progress.count)} · ${size(progress.totalBytes)}"
            theirs -> "${files(peer?.count ?: 0)} · ${size(peer?.bytes ?: 0)}"
            else -> "${files(files.size)} · ${size(Chosen.of(files).bytes)}"
        }

    /** What the screen says: a headline, and a line below it. */
    fun words(): Pair<String, String> {
        val names = computers.map { it.name }.list()
        val p = progress
        return when (scene) {
            Scene.PERMISSION -> "Let Filex find the other phone" to
                "Android calls this permission Nearby devices. Nothing goes through the internet."
            Scene.PAIR_PC -> "Pair your computer" to if (address == null) {
                "Connect this phone to your home Wi-Fi first."
            } else {
                "Open Filex on it, on the same Wi-Fi. If it can't find this phone, type in $address there."
            }
            Scene.PROBLEM -> if (oldPc) {
                "Update your computer" to "It has a different version of Filex. Install the same one on both."
            } else if (link is LinkState.Outdated) {
                "Update the other phone" to "It has a different version of Filex. Install the same one on both phones."
            } else {
                "Can't connect yet" to (link as LinkState.Problem).text
            }
            Scene.MEET -> meet!!.words()
            Scene.CODE -> if (code == meet?.link) meet!!.words() else code!!.let {
                "${it.code.take(3)} ${it.code.drop(3)}" to
                    if (pcCode != null) {
                        if (it.waiting) "Now click Yes on the computer." else "Does the computer show the same code?"
                    } else if (newFriend != null) {
                        "Does someone's phone show the same code?"
                    } else {
                        if (it.waiting) "Now tap Yes on the other phone." else "Does the other phone show the same code?"
                    }
            }
            Scene.SEARCHING -> if (pairing) {
                "Pair your phones" to "Open Filex on the other phone and hold them close together. You only do this once."
            } else {
                "Looking for your other phone" to "Open Filex on it too, and keep it nearby."
            }
            Scene.IDLE -> when {
                adding -> "Opening your files" to "This takes a moment for big ones."
                waitingForFiles -> "Connected" to "Now choose what to send to $phoneName."
                phoneName == null && computers.isEmpty() -> "Choose something" to ((link as? LinkState.Problem)?.text ?: "Then bump a phone nearby, or pick someone far away.")
                phoneName == null -> "Connected to $names" to "Choose something to send, or drop files on Filex there."
                else -> "Ready to bump" to "Choose something to send, or wait for $phoneName to bump you."
            }
            Scene.CHOSEN -> if (phoneName == null) {
                "Ready to send" to "Tap who it's for, or bump a phone."
            } else {
                "Bump to send" to "Or tap who it's for."
            }
            Scene.ARMED -> "To $other" to (bundles.singleOrNull()?.name ?: "All ${files.size} files go in one swipe.")
            Scene.GATHERING -> when {
                friends.isEmpty() -> "Who's it for?" to "Ask your friends to open Filex nearby."
                chosen.isEmpty() -> "Who's it for?" to if (friends.any { it.there }) "Tap a name to add them." else "Connecting."
                else -> "To ${group(chosen)}" to "Tap a name to leave someone out."
            }
            Scene.SHARING -> {
                val left = sharing.sumOf { it.totalBytes - it.doneBytes }
                val busy = friends.filter { it.moving }
                "Sending" to (if (speed > 0) "${size(speed)}/s, ${time(left / speed)} left" else "Starting") + "\n${files(files.size)} to ${group(busy)}"
            }
            Scene.SHARED -> {
                val (good, bad) = friends.filter { it.progress != null }.partition { it.done }
                if (bad.isEmpty()) "Sent" to "${group(good).replaceFirstChar(Char::uppercase)} ${if (good.size == 1) "has" else "have"} ${if (files.size == 1) "it" else "all ${files(files.size)}"}."
                else (if (good.isEmpty()) "Nobody got it" else "Sent to ${good.size} of ${good.size + bad.size}") to
                    if (bad.size == 1) "${bad[0].name} ${bad[0].trouble()}" else "${bad.map { it.name }.list()} didn't get ${if (files.size == 1) "it" else "everything"}."
            }
            Scene.ASKED -> "From $other" to guest!!.second.ask!!.let { "${files(it.count)}, ${size(it.bytes)}, from far away." }
            Scene.PEER_ARMED -> "Something's coming" to "$other has ${files(peer?.count ?: 0)} for you."
            Scene.SENDING, Scene.GETTING -> if (p!!.checking) "Checking" to "Which of ${files(p.count)} $other already has" else {
                val left = p!!.totalBytes - p.doneBytes
                val pace = if (speed > 0) "${size(speed)}/s, ${time(left / speed)} left" else if (connectingWifi && p.doneBytes == 0L) "Connecting Wi-Fi first" else "Starting"
                val which = (if (p.count > 1) "\n${(p.doneFiles + p.failedFiles + 1).coerceAtMost(p.count)} of ${files(p.count)}" else "\n1 file") + if (people.any { it.id == via && it.straight }) ", direct" else ""
                (if (p.sending) "Sending" else "Getting") to pace + which + (slow?.let { "\n$it" } ?: "")
            }
            Scene.SENT -> if (p!!.count == 0) "Already there" to "$other has ${if (p.already == 1) "it" else "all ${files(p.already)}"}." else "Sent" to "$other has ${if (p!!.count == 1) "it" else "all ${files(p.count)}"}" + sentTo(p) + "." + p.others()
            Scene.GOT -> when {
                moving != null -> "Moving" to "${files(moving)} of ${received.size}"
                moved != null -> "Moved" to "Now in ${moved.name}." + if (moved.always && moved.kind != null) " From now on, ${moved.kind.noun} will go straight there." else ""
                p!!.outcome == Outcome.CANCELLED -> "Stopped" to "${files(p.doneFiles)} of ${p.count} arrived first."
                p.outcome == Outcome.LOST -> "Connection lost" to "${files(p.doneFiles)} of ${p.count} arrived first." + if (via < 0) " The rest will follow." else ""
                p.failedFiles > 0 -> "Got ${files(p.doneFiles)}" to "${files(p.failedFiles)} didn't make it, but can be sent again."
                p.count == 0 -> "Already here" to if (p.already == 1) "This file was here before." else "All ${files(p.already)} were here before."
                else -> "All yours" to received.map { it.where }.distinct().filter(String::isNotEmpty).let {
                    if (it.isEmpty()) "Saved on this phone, in the Filex folder." else "Saved in ${it.list()}."
                } + p.others()
            }
            Scene.TROUBLE -> when (p!!.outcome) {
                Outcome.NO_ROOM -> if (p.sending) {
                    "$other is too full" to "It needs ${size(p.needed)} of free space for this."
                } else {
                    "Not enough space" to "Free up space until you have ${size(p.needed)}, then try again."
                }
                Outcome.CANCELLED -> "Stopped" to if (p.sending) arrived(p) + (if (files.isEmpty()) "" else " Your files are still chosen.") else "Nothing was saved."
                Outcome.LOST -> "Connection lost" to if (p.sending) arrived(p) + " The rest are still chosen." else if (via < 0) "The files will follow by themselves." else "The rest are still chosen on $other."
                Outcome.BUSY -> "$other is busy" to "It's in the middle of something else. Try again in a moment."
                else -> if (p.sending) {
                    "${files(p.failedFiles)} didn't make it" to p.advice(again = files.isEmpty())
                } else {
                    "That didn't work" to "The files are still chosen on $other."
                }
            }
        }
    }

    private fun group(who: List<Friend>) = if (who.size > 2) "${who.size} phones" else who.map { it.name }.list()
    private fun Friend.trouble() = when (progress!!.outcome) {
        Outcome.NO_ROOM -> "needs ${size(progress.needed)} of free space."
        Outcome.LOST -> "lost the connection."
        Outcome.CANCELLED -> "stopped halfway."
        Outcome.BUSY -> "is busy."
        else -> "didn't get ${if (files.size == 1) "it" else "everything"}."
    }

    private fun arrived(p: Progress) = if (p.doneFiles == 0) "Nothing arrived." else "${files(p.doneFiles)} of ${p.count} arrived."
}

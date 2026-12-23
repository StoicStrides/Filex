package app.filex.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.filex.Card
import app.filex.Look
import app.filex.Scene
import app.filex.core.Lan
import app.filex.core.LanCaller
import app.filex.core.Link
import app.filex.core.LinkState
import app.filex.core.NoWifi
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Progress
import app.filex.core.Stage
import app.filex.core.NOT_WORTH_SENDING
import app.filex.core.asFolder
import app.filex.core.bundles
import app.filex.files
import app.filex.size
import app.filex.time
import org.jetbrains.skia.Image
import java.io.File
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class DeskState(
    val link: LinkState = LinkState.Off,
    val pairing: Boolean = false,
    val files: List<OutFile> = emptyList(),
    val images: Map<Any, ImageBitmap> = emptyMap(),
    val adding: Boolean = false,
    val progress: Progress? = null,
    val speed: Long = 0,
    val peer: Stage? = null,
    val peerImages: Map<Int, ImageBitmap> = emptyMap(),
    val received: List<Arrival> = emptyList(),
    /** Goes up to play the glow all the way around. */
    val flashes: Int = 0,
    val look: Look = Look(),
    val folder: File = File("."),
    val staysOpen: Boolean = true,
    val sharesClips: Boolean = false,
    /** Null where that isn't possible. */
    val startsWithWindows: Boolean? = null,
    val notice: String? = null,
) {
    val phone get() = (link as? LinkState.Ready)?.name

    /** The files that were chosen, with those from the same folder together. */
    val bundles by lazy { files.bundles() }

    val scene: Scene
        get() = when {
            link is LinkState.Code -> Scene.CODE
            progress != null -> when {
                !progress.finished -> if (progress.sending) Scene.SENDING else Scene.GETTING
                progress.sending && progress.outcome == Outcome.DONE && progress.failedFiles == 0 -> Scene.SENT
                !progress.sending && progress.doneFiles > 0 -> Scene.GOT
                else -> Scene.TROUBLE
            }
            link is LinkState.Outdated -> Scene.PROBLEM
            link is LinkState.Ready -> if (files.isNotEmpty()) Scene.ARMED else if (peer != null) Scene.PEER_ARMED else Scene.IDLE
            files.isNotEmpty() -> Scene.CHOSEN
            else -> Scene.SEARCHING
        }

    val theirs get() = scene == Scene.PEER_ARMED || scene == Scene.GETTING || scene == Scene.GOT

    val cards: List<Card>
        get() = when {
            !theirs -> bundles.take(Link.MAX_ITEMS).map { Card(it.name, it.mime, images[it.face.ref], it.item.count) }
            peer != null && peer.items.isNotEmpty() -> peer.items.mapIndexed { i, f -> Card(f.name, f.mime, peerImages[i], f.count) }
            else -> List((progress?.count ?: 1).coerceAtMost(3)) { Card("File", "", null) }
        }

    val stats: String
        get() = when {
            scene == Scene.GOT -> "${files(progress!!.doneFiles)} · ${size(progress.doneBytes)}"
            theirs && progress != null -> "${files(progress.count)} · ${size(progress.totalBytes)}"
            theirs -> "${files(peer?.count ?: 0)} · ${size(peer?.bytes ?: 0)}"
            else -> "${files(files.size)} · ${size(files.sumOf { it.size })}"
        }

    /** What the window says: a headline, and a line below it. */
    fun words(): Pair<String, String> {
        val other = phone ?: "your phone"
        val p = progress
        val same = "Both need to be on the same home network."
        return when (scene) {
            Scene.CODE -> (link as LinkState.Code).let {
                "${it.code.take(3)} ${it.code.drop(3)}" to if (it.waiting) "Now tap Yes on the phone." else "Does the phone show the same code?"
            }
            Scene.PROBLEM -> "Update your phone" to "It has a different version of Filex. Install the same one on both."
            Scene.ARMED -> "To $other" to (bundles.singleOrNull()?.name ?: "All ${files.size} files go together.")
            Scene.CHOSEN -> "Waiting for your phone" to "Open Filex on it and these are ready to go."
            Scene.PEER_ARMED -> "Something's coming" to "Swipe up on $other to send ${if (peer?.count == 1) "it" else "them"} here."
            Scene.SENDING, Scene.GETTING -> {
                val left = p!!.totalBytes - p.doneBytes
                val pace = if (speed > 0) "${size(speed)}/s, ${time(left / speed)} left" else "Starting"
                val which = if (p.count > 1) "\n${(p.doneFiles + p.failedFiles + 1).coerceAtMost(p.count)} of ${files(p.count)}" else "\n1 file"
                (if (p.sending) "Sending" else "Getting") to pace + which
            }
            Scene.SENT -> "Sent" to "$other has ${if (p!!.count == 1) "it" else "all ${files(p.count)}"}."
            Scene.GOT -> when {
                p!!.outcome == Outcome.CANCELLED -> "Stopped" to "${files(p.doneFiles)} of ${p.count} arrived first."
                p.outcome == Outcome.LOST -> "Connection lost" to "${files(p.doneFiles)} of ${p.count} arrived first."
                p.failedFiles > 0 -> "Got ${files(p.doneFiles)}" to "${files(p.failedFiles)} didn't make it, but can be sent again."
                else -> "All yours" to "Saved in the ${folder.name} folder" + (folder.parentFile?.name?.ifEmpty { null }?.let { " in $it." } ?: ".")
            }
            Scene.TROUBLE -> when (p!!.outcome) {
                Outcome.NO_ROOM -> if (p.sending) {
                    "$other is too full" to "It needs ${size(p.needed)} of free space for this."
                } else {
                    "Not enough space" to "Free up space until you have ${size(p.needed)}, then try again."
                }
                Outcome.CANCELLED -> "Stopped" to if (p.sending) arrived(p) + " Your files are still here." else "Nothing was saved."
                Outcome.LOST -> "Connection lost" to if (p.sending) arrived(p) + " The rest are still here." else "The files are still chosen on $other."
                Outcome.BUSY -> "$other is busy" to "It's in the middle of something else. Try again in a moment."
                else -> if (p.sending) {
                    "${files(p.failedFiles)} didn't make it" to "Send again and only ${if (p.failedFiles == 1) "that one goes" else "those go"}."
                } else {
                    "That didn't work" to "The files are still chosen on $other."
                }
            }
            else -> when {
                adding -> "Opening your files" to "This takes a moment for big ones."
                scene == Scene.IDLE -> "Drop files here" to "Or whole folders. They'll go to $other. To send from the phone, choose files there and swipe up."
                pairing -> "Pair your phone" to "On your phone, open Filex, then Settings, and tap Pair a computer. $same"
                else -> "Looking for your phone" to "Open Filex on it. $same"
            }
        }
    }

    private fun arrived(p: Progress) = if (p.doneFiles == 0) "Nothing arrived." else "${files(p.doneFiles)} of ${p.count} arrived."
}

/** Everything the Windows app does, apart from drawing. Runs on the thread behind [main]. */
class Desk(
    val store: Store,
    home: File,
    private val main: (() -> Unit) -> Unit,
    callPort: Int = Lan.CALL_PORT,
    linkPort: Int = Lan.LINK_PORT,
    private val clips: Clips? = null,
    private val startup: Startup = Startup(),
) : Link.Events {
    var state by mutableStateOf(
        DeskState(
            look = store.look, folder = store.folder, staysOpen = store.staysOpen, sharesClips = store.sharesClips,
            startsWithWindows = if (startup.possible) startup.on else null,
        ),
    )
        private set

    /** How far the phone's pile is below the top of the phone, in dp. Changes with every frame. */
    val peerDrag = mutableFloatStateOf(FAR)

    /** Called when the window should come to the front. */
    var onWanted: () -> Unit = {}

    private val caller = LanCaller(main, callPort, linkPort) { s, first -> link.attach(s, first) }
    private val disk = FolderDisk(store, home) { f -> main { state = state.copy(received = state.received + f) } }
    private val link: Link = Link(store, disk, caller, NoWifi, main, { System.nanoTime() / 1_000_000 }, this, direct = true)
    private val work = Executors.newSingleThreadExecutor { Thread(it, "filex-pictures").apply { isDaemon = true } }
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "filex-tidy").apply { isDaemon = true } }
    private val previews = HashMap<Any, ByteArray>()
    private var batch: List<OutFile> = emptyList()
    private var tidyRound = 0

    @Volatile private var running = false
    @Volatile private var fromPhone: String? = null
    private var draggedAt = 0L

    fun start() {
        caller.known = listOfNotNull(store.address)
        link.start()
        state = state.copy(pairing = link.pairing)
        if (clips != null && !running) {
            running = true
            thread(name = "filex-clips", isDaemon = true) { watch(clips) }
        }
    }

    fun stop() {
        running = false
        link.stop()
    }

    private fun watch(clips: Clips) {
        var seen = clips.number()
        while (running) {
            Thread.sleep(400)
            val number = clips.number()
            if (number == seen) continue
            seen = number
            val s = state
            if (!s.sharesClips || s.link !is LinkState.Ready) continue
            val text = clips.read()?.replace("\r\n", "\n") ?: continue
            // What just came from the phone doesn't need to go back.
            if (text != fromPhone) main { link.clip(text) }
        }
    }

    // --- What the person does --------------------------------------------------------------

    fun add(dropped: List<File>) {
        if (dropped.isEmpty() || link.busy) return
        state = state.tidied().copy(adding = true)
        work.execute {
            val read = dropped.map(::read)
            main {
                var files = state.files
                for (part in read) files = (files + if (part.firstOrNull()?.dir.isNullOrEmpty()) part else part.asFolder(files)).distinctBy(OutFile::ref)
                val many = files.size > MOST
                state = state.copy(
                    adding = false, files = files.take(MOST),
                    notice = if (read.all { it.isEmpty() }) "Nothing in there could be opened" else if (many) "That's a lot, so only the first $MOST files are here" else null,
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

    private fun loadImages() {
        for (f in state.bundles.take(Link.MAX_ITEMS).map { it.face }) if (f.ref !in state.images) work.execute {
            val image = Pictures.of(f.ref as File) ?: return@execute
            val small = Pictures.small(image)
            val bitmap = image.toComposeImageBitmap()
            main {
                if (small != null) previews[f.ref] = small
                state = state.copy(images = state.images + (f.ref to bitmap))
                val at = state.bundles.indexOfFirst { it.face == f }
                if (small != null && at in 0 until Link.MAX_ITEMS && state.scene == Scene.ARMED) link.preview(at, small)
            }
        }
    }

    /** Lets the phone show what is on its way. */
    private fun show() {
        val s = state
        if (s.files.isEmpty() || s.link !is LinkState.Ready || link.busy) return
        link.stage(
            Stage(
                s.files.size, s.files.sumOf { it.size }, s.bundles.take(Link.MAX_ITEMS).map { it.item },
                s.look.colors.map { it.toArgb() },
            ),
        )
        s.bundles.take(Link.MAX_ITEMS).forEachIndexed { i, b -> previews[b.face.ref]?.let { link.preview(i, it) } }
        state = state.copy(flashes = s.flashes + 1)
    }

    fun clear() {
        if (link.busy) return
        link.stage(null)
        previews.clear()
        state = state.tidied().copy(files = emptyList(), images = emptyMap())
    }

    /** [position] is how far the middle of the pile is above the bottom of the window, in dp. */
    fun drag(position: Float) {
        val now = System.nanoTime() / 1_000_000
        if (now - draggedAt < 12 && position > -150f) return
        draggedAt = now
        link.drag(position)
    }

    fun send() {
        batch = state.files
        val going = link.session?.send(state.files) == true
        if (!going) state = state.copy(notice = "The connection dropped. Try again in a moment.")
    }

    fun cancel() {
        link.session?.cancel()
    }

    fun finish() {
        state = state.tidied()
    }

    private fun DeskState.tidied() = if (progress?.finished != true) this else {
        copy(progress = null, received = emptyList(), peer = null, peerImages = emptyMap(), notice = null)
    }

    fun answerCode(same: Boolean) = link.answerCode(same)

    fun pairNew() {
        link.pairNew()
        state = state.copy(pairing = true)
    }

    fun forgetAll() {
        store.forgetAll()
        caller.known = emptyList()
        pairNew()
    }

    fun setLook(look: Look) {
        store.look = look
        state = state.copy(look = look)
    }

    fun setFolder(folder: File) {
        store.folder = folder
        state = state.copy(folder = folder)
    }

    fun setStaysOpen(stays: Boolean) {
        store.staysOpen = stays
        state = state.copy(staysOpen = stays)
    }

    fun setSharesClips(shares: Boolean) {
        store.sharesClips = shares
        state = state.copy(sharesClips = shares)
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

    // --- News from the connection ----------------------------------------------------------

    override fun onLink(state: LinkState) {
        val before = this.state
        this.state = before.copy(link = state, pairing = link.pairing)
        if (state is LinkState.Ready && before.link !is LinkState.Ready) {
            store.address = caller.last
            caller.known = listOfNotNull(caller.last)
            this.state = this.state.copy(flashes = before.flashes + 1)
            show()
        }
        if (state is LinkState.Code) onWanted()
    }

    override fun onBump() = Unit

    override fun onPeerStage(stage: Stage?) {
        if (stage != null) {
            if (link.busy) return
            peerDrag.floatValue = FAR
            state = state.tidied().copy(peer = stage, peerImages = emptyMap(), flashes = state.flashes + 1)
            onWanted()
        } else if (state.progress?.sending != false) {
            state = state.copy(peer = null, peerImages = emptyMap())
        }
    }

    override fun onPeerPreview(index: Int, image: ByteArray) {
        if (state.peer == null || index !in 0 until Link.MAX_ITEMS) return
        work.execute {
            val picture = runCatching {
                Image.makeFromEncoded(image).takeIf { it.width in 1..1024 && it.height in 1..1024 }?.toComposeImageBitmap()
            }.getOrNull() ?: return@execute
            main { if (state.peer != null) state = state.copy(peerImages = state.peerImages + (index to picture)) }
        }
    }

    override fun onPeerDrag(position: Float) {
        peerDrag.floatValue = position
    }

    override fun onPeerClip(text: String) {
        // The person tapped something on the phone to send this, so it doesn't depend on the setting.
        fromPhone = text.replace("\r\n", "\n")
        work.execute { clips?.put(text) }
        state = state.copy(notice = "Copied from ${state.phone ?: "your phone"}. Paste it anywhere.")
        val round = ++noticeRound
        timer.schedule({ main { if (round == noticeRound) state = state.copy(notice = null) } }, 5, TimeUnit.SECONDS)
    }

    override fun onUnsent(unsent: List<OutFile>) {
        // What didn't arrive stays, so that sending again sends only that.
        val gone = batch.toHashSet()
        val files = unsent + state.files.filter { it !in gone }
        val kept = files.mapTo(HashSet(), OutFile::ref)
        state = state.copy(files = files, images = state.images.filterKeys { it in kept })
    }

    private var noticeRound = 0
    private val pace = ArrayDeque<Pair<Long, Long>>()
    private var shownAt = 0L

    override fun onProgress(progress: Progress) {
        val before = state.progress
        val now = System.nanoTime() / 1_000_000
        val starting = before == null || before.finished || before.sending != progress.sending
        if (starting) {
            pace.clear()
            shownAt = 0
            tidyRound++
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
            progress = progress, speed = if (starting) 0 else speed, notice = null,
            received = if (starting && !progress.sending) emptyList() else state.received,
        )
        // "Sent" has nothing left to do, so it goes by itself.
        if (progress.sending && progress.outcome == Outcome.DONE && progress.failedFiles == 0) {
            val round = ++tidyRound
            timer.schedule({ main { if (round == tidyRound) finish() } }, 6, TimeUnit.SECONDS)
        }
    }

    private companion object {
        /** Well below the top edge of the phone, which is out of sight here. */
        const val FAR = 1000f
        const val MOST = 5_000
    }
}

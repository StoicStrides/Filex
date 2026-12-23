package app.filex

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import app.filex.core.BumpDetector
import app.filex.core.Hub
import app.filex.core.Lan
import app.filex.core.LanDoor
import app.filex.core.Link
import app.filex.core.LinkState
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Progress
import app.filex.core.Stage
import app.filex.core.asFolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Holds the engine, which goes on when the screen is closed so that computers can stay connected. */
class FilexApp : Application() {
    val engine by lazy { Engine(this) }
}

/** Everything that Filex does, apart from drawing it. Runs on the main thread. */
class Engine(private val app: Application) : SensorEventListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = Prefs(app)
    private val storage = Storage(app, { prefs.place(it) }) { file -> _state.update { it.copy(received = it.received + file) } }
    private val handler = Handler(Looper.getMainLooper())
    private val radio = BleRadio(app, { s, first -> link.attach(s, first) }, { link.onProblem(it) })
    private val link: Link = Link(
        prefs, storage, radio, WifiDirect(app), { handler.post(it) }, SystemClock::elapsedRealtime, Side(PHONE),
        free = { !hub.busy },
    )

    // Computers have connections of their own, so that they never keep the other phone out.
    private val pcs = Prefs(app, computers = true)
    private val calls = app.getSystemService(WifiManager::class.java).createMulticastLock("filex").apply { setReferenceCounted(false) }
    private val door = LanDoor(
        { handler.post(it) }, listening = { on -> runCatching { if (on) calls.acquire() else calls.release() } }, stays = true,
    ) { s, first -> hub.attach(s, first) }
    private val hub: Hub = Hub(
        pcs, door, { handler.post(it) }, SystemClock::elapsedRealtime,
        disk = { id -> storage.inboxFor("pc$id") },
        free = { id -> !link.busy && hub.ready.none { it.id != id && it.link.busy } },
        events = { id -> Side(id) },
    )
    private val active get() = _state.value.via.let { if (it == PHONE) link else hub[it] }
    private val busy get() = link.busy || hub.busy
    private val sensors = app.getSystemService(SensorManager::class.java)
    private val detector = BumpDetector(prefs.threshold)
    val haptics = Haptics(app).apply { level = prefs.look.haptics }

    private val _state = MutableStateFlow(
        UiState(
            threshold = prefs.threshold, look = prefs.look, hasPc = pcs.hasPeers,
            background = prefs.background, takesClips = prefs.takesClips, places = places(),
            version = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty(),
        ),
    )
    val state = _state.asStateFlow()

    /** Asks once, for people who gave the other permissions before this one existed. */
    fun shouldAskToNotify() = !prefs.askedToNotify.also { prefs.askedToNotify = true }

    /** Where the other phone's pile is. Apart from the rest, because it changes with every frame. */
    val peerDrag = mutableFloatStateOf(FAR)

    /** Small pictures of the chosen files, for the other phone. */
    private val previews = HashMap<Any, ByteArray>()

    private var visible = false
    private var stopping: Job? = null
    private var sync: Job? = null
    private var tidy: Job? = null
    private var batch: List<OutFile> = emptyList()
    private var draggedAt = 0L

    /** Something copied while no computer was connected, kept for a moment in case one turns up. */
    private var clipWaiting: String? = null

    init {
        LinkService.onCancel = ::cancel
        storage.clearInboxes()
    }

    // --- Lifecycle -------------------------------------------------------------------------

    fun onVisible(allowed: Boolean) {
        visible = true
        stopping?.cancel()
        _state.update { it.copy(allowed = allowed) }
        if (!allowed) return
        if (_state.value.link == LinkState.Off) radio.renew()
        link.start()
        link.retryWifi()
        if (pcs.hasPeers) hub.start()
        hub.rest(false)
        keepConnected(again = true)
        _state.update { it.copy(pairing = link.pairing) }
        sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            // 200 readings a second. The jolt of a bump is over in a few milliseconds.
            sensors.registerListener(this, it, 5_000)
        }
        sync?.cancel()
        sync = scope.launch {
            while (true) {
                delay(60_000)
                if (!link.busy) link.session?.syncClocks()
            }
        }
    }

    fun onHidden() {
        visible = false
        sensors.unregisterListener(this)
        sync?.cancel()
        // Choosing photos hides the app for a moment, so keep the connection for a while. A transfer
        // carries on for as long as it takes, with LinkService keeping the phone awake.
        stopping = scope.launch {
            do delay(60_000) while (busy)
            link.stop()
            stopPairingPc()
            if (prefs.background) hub.rest(true) else hub.stop()
        }
    }

    /** Called when Android starts Filex by itself, after a restart or an update. */
    fun onWokenUp() {
        if (visible || !prefs.background || !pcs.hasPeers) return
        hub.start()
        hub.rest(true)
        keepConnected()
    }

    /**
     * Has the service stay for as long as computers should be able to reach this phone. With [again], it's
     * started even if it should be there already, in case Android shut it down.
     */
    private fun keepConnected(again: Boolean = false) {
        val names = _state.value.computers.map { it.name }
        val before = LinkService.standby.value
        LinkService.standby.value = if (!prefs.background || !pcs.hasPeers) null else {
            LinkService.Standby(if (names.isEmpty()) "Ready for your computer" else "Connected to ${names.list()}", names.isNotEmpty())
        }
        if ((again || before == null) && LinkService.standby.value != null) LinkService.start(app)
    }

    fun setBackground(on: Boolean) {
        prefs.background = on
        _state.update { it.copy(background = on) }
        keepConnected()
    }

    /** The screen is gone for good, and with it Android's permission to read the files that were chosen. */
    fun onClosed() {
        if (busy) return
        clearFiles()
        finish()
    }

    // --- Bumps -----------------------------------------------------------------------------

    override fun onSensorChanged(e: SensorEvent) {
        val at = SystemClock.elapsedRealtime()
        val knock = detector.onReading(e.values[0], e.values[1], e.values[2], at)
        if (knock && at > haptics.quietUntil && !busy) link.session?.onLocalBump(at)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun onBump() {
        if (busy) return
        if (_state.value.armed && _state.value.via != PHONE) active?.stage(null)
        haptics.bump()
        tidy?.cancel()
        _state.update { s ->
            s.tidied().let { it.copy(
                bumps = it.bumps + 1, progress = null, received = emptyList(), notice = null, pairingPc = false,
                via = PHONE, waitingForFiles = it.files.isEmpty() && it.peer == null,
            ) }
        }
        if (_state.value.files.isNotEmpty()) show() else later(120_000) { it.copy(waitingForFiles = false) }
    }

    // --- What the person does --------------------------------------------------------------

    fun add(uris: List<Uri>) {
        if (uris.isNotEmpty()) add {
            val files = uris.distinct().map(storage::describe)
            val missing = files.count { it == null }
            files.filterNotNull() to if (missing > 0) "${files(missing)} couldn't be opened" else null
        }
    }

    /** A folder goes with everything in it, and arrives the same way. */
    fun addFolder(tree: Uri) = add {
        val files = storage.readFolder(tree)
        files.take(Storage.MOST) to when {
            files.isEmpty() -> "There's nothing in that folder"
            files.size > Storage.MOST -> "That's a lot, so only the first ${Storage.MOST} files are here"
            else -> null
        }
    }

    /** [read] finds the files, and has something to say if that didn't go well. */
    private fun add(read: () -> Pair<List<OutFile>, String?>) {
        scope.launch {
            _state.update { it.tidied().copy(adding = true) }
            val (found, problem) = withContext(Dispatchers.IO) { read() }
            _state.update {
                it.copy(
                    adding = false, notice = problem ?: it.notice,
                    files = (it.files + if (found.firstOrNull()?.dir.isNullOrEmpty()) found else found.asFolder(it.files)).distinctBy(OutFile::ref),
                )
            }
            loadImages()
            val now = _state.value
            if (now.files.isEmpty() || now.armed) return@launch
            // With only one computer around, there's nothing to bump or choose, so go straight on.
            if (now.waitingForFiles) arm() else if (now.phoneName == null) now.computers.singleOrNull()?.let { arm(it.id) }
        }
    }

    /** Pictures for the cards. The files themselves are never opened for changing. */
    private suspend fun loadImages() {
        for (f in _state.value.bundles.take(Link.MAX_ITEMS).map { it.face }) {
            if (f.ref in _state.value.images) continue
            val picture = withContext(Dispatchers.IO) {
                storage.picture(f)?.let { it.asImageBitmap() to storage.small(it) }
            } ?: continue
            previews[f.ref] = picture.second
            _state.update { it.copy(images = it.images + (f.ref to picture.first)) }
            if (_state.value.armed) sendPreview(_state.value.bundles.indexOfFirst { it.face == f })
        }
    }

    /** Whether whoever the files are going to is on a fast connection. */
    private val fast get() = _state.value.let { it.via != PHONE || (it.link as? LinkState.Ready)?.fast == true }

    private fun sendPreview(index: Int) {
        val f = _state.value.bundles.getOrNull(index)?.face ?: return
        // Over Bluetooth, more pictures would hold up the files.
        if (index < if (fast) Link.MAX_ITEMS else 2) previews[f.ref]?.let { active?.preview(index, it) }
    }

    fun clearFiles() {
        if (busy) return
        disarm()
        previews.clear()
        _state.update { it.copy(files = emptyList(), images = emptyMap(), progress = null) }
        scope.launch(Dispatchers.IO) { storage.clearOutbox() }
    }

    /** Gets the files ready to swipe, with the glow but without a bump. */
    fun arm() = arm(PHONE)

    /** The same for [to], which is a computer's number or [PHONE]. */
    fun arm(to: Int) {
        val s = _state.value
        if (busy || if (to == PHONE) s.phoneName == null else s.computers.none { it.id == to }) return
        haptics.launch()
        _state.update { it.copy(bumps = it.bumps + 1, via = to) }
        show()
    }

    private fun show() {
        val s = _state.value
        active?.stage(
            Stage(
                s.files.size, s.files.sumOf { it.size.coerceAtLeast(0) },
                s.bundles.take(Link.MAX_ITEMS).map { it.item }, s.look.colors.map { it.toArgb() },
            ),
        )
        repeat(Link.MAX_ITEMS, ::sendPreview)
        _state.update { it.copy(armed = true, waitingForFiles = false, progress = null) }
        tidy?.cancel()
        tidy = scope.launch {
            delay(120_000)
            disarm()
        }
    }

    fun disarm() {
        if (!_state.value.armed) return
        tidy?.cancel()
        active?.stage(null)
        _state.update { it.copy(armed = false) }
    }

    fun drag(position: Float) {
        val now = SystemClock.elapsedRealtime()
        val gap = if (fast) 12 else 70
        // The last position matters most: the pile has to be all the way across.
        if (now - draggedAt < gap && position > -150f) return
        draggedAt = now
        active?.drag(position)
    }

    fun send() {
        val files = _state.value.files
        tidy?.cancel()
        batch = files
        val going = active?.session?.send(files) == true
        if (!going) active?.stage(null)
        _state.update { it.copy(armed = false, notice = if (going) null else "The connection dropped. Try again in a moment.") }
    }

    fun cancel() {
        link.session?.cancel()
        hub.cancel()
    }

    /** Puts away what the last transfer left on the screen. */
    fun finish() {
        tidy?.cancel()
        _state.update { it.tidied() }
    }

    private fun UiState.tidied() = if (progress?.finished != true) this else {
        copy(progress = null, received = emptyList(), peer = null, peerImages = emptyMap(), notice = null, moved = null)
    }

    // --- Where things are saved ------------------------------------------------------------

    /** Moves what just arrived into [folder]. */
    fun move(folder: Uri) {
        val s = _state.value
        val files = s.received
        if (files.isEmpty() || s.moving != null) return
        tidy?.cancel()
        _state.update { it.copy(moving = 0, moved = null, notice = null) }
        scope.launch {
            val now = withContext(Dispatchers.IO) { storage.move(files, folder) { n -> _state.update { it.copy(moving = n) } } }
            val stuck = now.zip(files).count { (a, b) -> a === b }
            _state.update {
                // Something new may have arrived in the meantime.
                if (it.received !== files) it.copy(moving = null) else it.copy(
                    moving = null, received = now,
                    moved = if (stuck == files.size) null else Moved(folder, TreeDocs.label(folder), files.map { f -> f.kind }.distinct().singleOrNull()),
                    notice = if (stuck > 0) "${files(stuck)} couldn't be moved, and stayed where they were" else null,
                )
            }
            if (stuck == 0) haptics.done() else haptics.trouble()
        }
    }

    /** From now on, things like what was just moved go straight to the same folder. */
    fun alwaysThere() {
        val m = _state.value.moved ?: return
        if (setPlace(m.kind ?: return, m.folder)) _state.update { it.copy(moved = m.copy(always = true)) }
    }

    /** Picks the folder where [kind] is saved, or goes back to the usual one. */
    fun setPlace(kind: Kind, folder: Uri?): Boolean {
        val both = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        // Without this, Android would forget about it as soon as Filex closes.
        if (folder != null && runCatching { app.contentResolver.takePersistableUriPermission(folder, both) }.isFailure) {
            notice("Android doesn't let Filex keep using that folder. Try another one.")
            return false
        }
        val before = prefs.place(kind)
        prefs.setPlace(kind, folder)
        if (before != null && Kind.entries.none { prefs.place(it) == before }) {
            runCatching { app.contentResolver.releasePersistableUriPermission(before, both) }
        }
        _state.update { it.copy(places = places()) }
        return true
    }

    private fun places() = Kind.entries.mapNotNull { k -> prefs.place(k)?.let { k to TreeDocs.label(it) } }.toMap()

    fun answerCode(same: Boolean) {
        val asking = _state.value.pcs.firstOrNull { it.link is LinkState.Code }
        (if (asking != null) hub[asking.id] else link)?.answerCode(same)
    }

    fun pairPc() {
        hub.pair(true)
        _state.update { it.tidied().copy(pairingPc = true, address = Lan.addresses().firstOrNull()?.address?.hostAddress) }
    }

    fun stopPairingPc() {
        if (!_state.value.pairingPc) return
        _state.update { it.copy(pairingPc = false) }
        hub.pair(false)
        if (!pcs.hasPeers) hub.stop()
    }

    fun forgetPcs() {
        pcs.forgetAll()
        hub.stop()
        _state.update { it.copy(hasPc = false, pairingPc = false, pcs = emptyList()) }
        keepConnected()
    }

    // --- What gets copied ------------------------------------------------------------------

    /** Puts [text] on the clipboard of every computer. Needs a tap: Android lets no app do it alone. */
    fun sendClip(text: String) {
        if (text.isBlank()) return say("There's no text to send")
        if (text.length > 300_000) return say("That's too long to send as text")
        val names = hub.clip(text)
        if (names.isNotEmpty()) return say("Copied to ${names.list()}")
        if (!pcs.hasPeers) return say("Pair a computer in Filex first")
        // Filex may have been closed, so give the computers a moment to find it.
        clipWaiting = text
        hub.start()
        if (!visible) hub.rest(false)
        scope.launch {
            delay(9_000)
            if (clipWaiting == text) {
                clipWaiting = null
                say("No computer is connected right now")
            }
            delay(3_000)
            if (!visible && !busy) if (prefs.background) hub.rest(true) else hub.stop()
        }
    }

    fun setTakesClips(takes: Boolean) {
        prefs.takesClips = takes
        _state.update { it.copy(takesClips = takes) }
    }

    private fun say(text: String) = Toast.makeText(app, text, Toast.LENGTH_SHORT).show()

    fun pairNew() {
        radio.renew()
        link.pairNew()
        _state.update { it.copy(pairing = true) }
    }

    fun forgetAll() {
        prefs.forgetAll()
        pairNew()
    }

    fun setThreshold(value: Float) {
        prefs.threshold = value
        detector.threshold = value
        _state.update { it.copy(threshold = value) }
    }

    fun setLook(look: Look) {
        prefs.look = look
        haptics.level = look.haptics
        _state.update { it.copy(look = look) }
    }

    fun notice(text: String?) = _state.update { it.copy(notice = text) }

    private fun later(ms: Long, change: (UiState) -> UiState) {
        tidy?.cancel()
        tidy = scope.launch {
            delay(ms)
            _state.update(change)
        }
    }

    // --- News from the connections --------------------------------------------------------

    /** What each connection has to say, with which one it is. */
    private inner class Side(private val id: Int) : Link.Events {
        private val pc = id != PHONE
        private val mine get() = _state.value.via == id

        override fun onLink(state: LinkState) {
            val gone = mine && _state.value.armed && state !is LinkState.Ready
            if (gone) tidy?.cancel()
            _state.update {
                val s = if (gone) it.copy(armed = false) else it
                if (pc) {
                    val others = s.pcs.filter { p -> p.id != id }
                    val there = state is LinkState.Ready || state is LinkState.Code || state is LinkState.Outdated
                    s.copy(
                        pcs = if (there) (others + Computer(id, state)).sortedBy(Computer::name) else others,
                        hasPc = pcs.hasPeers, pairingPc = s.pairingPc && hub.pairing,
                    )
                } else {
                    s.copy(link = state, pairing = link.pairing)
                }
            }
            if (!pc) return
            keepConnected()
            // Its connection is still settling in, so let that finish first.
            if (state is LinkState.Ready) handler.post {
                val text = clipWaiting ?: return@post
                clipWaiting = null
                sendClip(text)
            }
        }

        override fun onPeerClip(text: String) {
            if (!pc || !prefs.takesClips) return
            app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("From your computer", text))
        }

        override fun onBump() {
            if (!pc) this@Engine.onBump()
        }

        override fun onPeerStage(stage: Stage?) {
            if (stage != null) {
                // One thing at a time on the screen.
                if (busy || _state.value.armed) return
                peerDrag.floatValue = FAR
                _state.update {
                    it.copy(
                        via = id, peer = stage, peerImages = emptyMap(), waitingForFiles = false,
                        progress = it.progress?.takeIf { p -> !p.finished },
                    )
                }
            } else if (mine && _state.value.progress?.sending != false) {
                // While files arrive, and after, their previews stay on the screen.
                _state.update { it.copy(peer = null, peerImages = emptyMap()) }
            }
        }

        override fun onPeerPreview(index: Int, image: ByteArray) {
            if (mine) showPreview(index, image)
        }

        override fun onPeerDrag(position: Float) {
            if (mine) peerDrag.floatValue = position
        }

        override fun onUnsent(unsent: List<OutFile>) = this@Engine.onUnsent(unsent)

        override fun onProgress(progress: Progress) {
            if (!mine) {
                // The end of something that has already left the screen.
                if (progress.finished) return
                _state.update { it.copy(via = id, peer = null, peerImages = emptyMap()) }
            }
            this@Engine.onProgress(progress)
        }
    }

    private fun showPreview(index: Int, image: ByteArray) {
        if (_state.value.peer == null || index !in 0 until Link.MAX_ITEMS) return
        scope.launch {
            val picture: ImageBitmap = withContext(Dispatchers.Default) {
                val shape = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(image, 0, image.size, shape)
                if (shape.outWidth !in 1..1024 || shape.outHeight !in 1..1024) null
                else BitmapFactory.decodeByteArray(image, 0, image.size)?.asImageBitmap()
            } ?: return@launch
            _state.update { if (it.peer == null) it else it.copy(peerImages = it.peerImages + (index to picture)) }
        }
    }

    private fun onUnsent(unsent: List<OutFile>) = _state.update { s ->
        // What didn't arrive stays chosen, so that another bump sends only that.
        val gone = batch.toHashSet()
        val files = unsent + s.files.filter { it !in gone }
        val kept = files.mapTo(HashSet(), OutFile::ref)
        s.copy(files = files, images = s.images.filterKeys { it in kept })
    }

    private val pace = ArrayDeque<Pair<Long, Long>>()
    private var shownAt = 0L

    private fun onProgress(progress: Progress) {
        val before = _state.value.progress
        val now = SystemClock.elapsedRealtime()
        val starting = before == null || before.finished || before.sending != progress.sending
        if (starting) {
            pace.clear()
            shownAt = 0
            tidy?.cancel()
            if (!progress.sending) storage.lookAgain()
            // In a pocket, one buzz at the end is enough.
            if (visible && !progress.sending && !progress.finished) haptics.land()
        } else if (visible && progress.doneFiles > before!!.doneFiles && !progress.finished) {
            haptics.fileDone()
        }
        pace.addLast(now to progress.doneBytes)
        while (pace.size > 2 && now - pace.first().first > 3_000) pace.removeFirst()
        // Often enough to look smooth, but not so often that the numbers can't be read.
        val speed = if (now - shownAt > 700) {
            shownAt = now
            val (t, b) = pace.first()
            if (now - t > 300) (progress.doneBytes - b) * 1000 / (now - t) else 0
        } else {
            _state.value.speed
        }
        _state.update {
            it.copy(
                progress = progress, speed = if (starting) 0 else speed, notice = null,
                armed = it.armed && progress.sending && !progress.finished,
                received = if (starting && !progress.sending) emptyList() else it.received, moved = if (starting) null else it.moved,
            )
        }
        if (progress.finished) ended(progress) else showOutside(progress)
    }

    private fun ended(p: Progress) {
        LinkService.note.value = null
        val good = p.outcome == Outcome.DONE && p.failedFiles == 0
        if (good) haptics.done() else haptics.trouble()
        if (!visible) _state.value.words().let { (title, detail) -> LinkService.tell(app, title, detail) }
        // "Sent" has nothing left to do, so it goes by itself.
        if (good && p.sending) later(6_000) { it.tidied() }
    }

    private fun showOutside(p: Progress) {
        val s = _state.value
        val other = s.other
        val title = if (p.sending) "Sending ${files(p.count)} to $other" else "Getting ${files(p.count)} from $other"
        val note = LinkService.Note(title, s.words().second.substringBefore('\n'), (p.share * 100).toInt())
        val start = LinkService.note.value == null
        LinkService.note.value = note
        if (start) LinkService.start(app)
    }

    companion object {
        /** The other phone, among the numbers that computers have. */
        const val PHONE = 0

        /** Well below the top edge of the other screen, which is out of sight on this one. */
        private const val FAR = 1000f
    }
}

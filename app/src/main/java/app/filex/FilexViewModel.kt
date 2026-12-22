package app.filex

import android.app.Application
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.filex.core.BumpDetector
import app.filex.core.Lan
import app.filex.core.LanDoor
import app.filex.core.Link
import app.filex.core.LinkState
import app.filex.core.NoWifi
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Progress
import app.filex.core.Stage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FilexViewModel(app: Application) : AndroidViewModel(app), SensorEventListener {
    private val prefs = Prefs(app)
    private val storage = Storage(app) { file -> _state.update { it.copy(received = it.received + file) } }
    private val handler = Handler(Looper.getMainLooper())
    private val radio = BleRadio(app, { s, first -> link.attach(s, first) }, { link.onProblem(it) })
    private val link: Link = Link(
        prefs, storage, radio, WifiDirect(app), { handler.post(it) }, SystemClock::elapsedRealtime, Side(pc = false),
        free = { !pcLink.busy },
    )

    // The computer has a connection of its own, so that it never keeps the other phone out.
    private val pcs = Prefs(app, computers = true)
    private val calls = app.getSystemService(WifiManager::class.java).createMulticastLock("filex").apply { setReferenceCounted(false) }
    private val door = LanDoor(
        { handler.post(it) }, listening = { on -> runCatching { if (on) calls.acquire() else calls.release() } },
    ) { s, first -> pcLink.attach(s, first) }
    private val pcLink: Link = Link(
        pcs, storage.inboxFor("pc"), door, NoWifi, { handler.post(it) }, SystemClock::elapsedRealtime, Side(pc = true),
        direct = true, pairsByItself = false, free = { !link.busy },
    )
    private val active get() = if (_state.value.viaPc) pcLink else link
    private val busy get() = link.busy || pcLink.busy
    private val sensors = app.getSystemService(SensorManager::class.java)
    private val detector = BumpDetector(prefs.threshold)
    val haptics = Haptics(app).apply { level = prefs.look.haptics }

    private val _state = MutableStateFlow(
        UiState(
            threshold = prefs.threshold, look = prefs.look, hasPc = Prefs(app, computers = true).hasPeers,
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

    init {
        TransferService.onCancel = ::cancel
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
        if (pcs.hasPeers) pcLink.start()
        _state.update { it.copy(pairing = link.pairing) }
        sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            // 200 readings a second. The jolt of a bump is over in a few milliseconds.
            sensors.registerListener(this, it, 5_000)
        }
        sync?.cancel()
        sync = viewModelScope.launch {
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
        // carries on for as long as it takes, with TransferService keeping the phone awake.
        stopping = viewModelScope.launch {
            do delay(60_000) while (busy)
            link.stop()
            stopPairingPc()
            pcLink.stop()
        }
    }

    override fun onCleared() {
        sensors.unregisterListener(this)
        link.stop()
        pcLink.stop()
        TransferService.note.value = null
        TransferService.onCancel = {}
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
        if (_state.value.armed && _state.value.viaPc) pcLink.stage(null)
        haptics.bump()
        tidy?.cancel()
        _state.update { s ->
            s.tidied().let { it.copy(
                bumps = it.bumps + 1, progress = null, received = emptyList(), notice = null, pairingPc = false,
                viaPc = false, waitingForFiles = it.files.isEmpty() && it.peer == null,
            ) }
        }
        if (_state.value.files.isNotEmpty()) show() else later(120_000) { it.copy(waitingForFiles = false) }
    }

    // --- What the person does --------------------------------------------------------------

    fun add(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.tidied().copy(adding = true) }
            val files = withContext(Dispatchers.IO) { uris.distinct().map(storage::describe) }
            val missing = files.count { it == null }
            _state.update {
                it.copy(
                    adding = false,
                    files = (it.files + files.filterNotNull()).distinctBy(OutFile::ref),
                    notice = if (missing > 0) "${files(missing)} couldn't be opened" else it.notice,
                )
            }
            loadImages()
            val now = _state.value
            if (now.files.isEmpty() || now.armed) return@launch
            // With only the computer around, there's nothing to bump, so go straight on.
            if (now.waitingForFiles) arm() else if (now.phoneName == null && now.pcName != null) armPc()
        }
    }

    /** Pictures for the cards. The files themselves are never opened for changing. */
    private suspend fun loadImages() {
        for (f in _state.value.files.take(Link.MAX_ITEMS)) {
            if (f.ref in _state.value.images) continue
            val picture = withContext(Dispatchers.IO) {
                storage.picture(f)?.let { it.asImageBitmap() to storage.small(it) }
            } ?: continue
            previews[f.ref] = picture.second
            _state.update { it.copy(images = it.images + (f.ref to picture.first)) }
            if (_state.value.armed) sendPreview(_state.value.files.indexOf(f))
        }
    }

    /** Whether whoever the files are going to is on a fast connection. */
    private val fast get() = _state.value.let { (if (it.viaPc) it.pc else it.link) as? LinkState.Ready }?.fast == true

    private fun sendPreview(index: Int) {
        val f = _state.value.files.getOrNull(index) ?: return
        // Over Bluetooth, more pictures would hold up the files.
        if (index < if (fast) Link.MAX_ITEMS else 2) previews[f.ref]?.let { active.preview(index, it) }
    }

    fun clearFiles() {
        if (busy) return
        disarm()
        previews.clear()
        _state.update { it.copy(files = emptyList(), images = emptyMap(), progress = null) }
        viewModelScope.launch(Dispatchers.IO) { storage.clearOutbox() }
    }

    /** Gets the files ready to swipe, with the glow but without a bump. */
    fun arm() = arm(pc = false)
    fun armPc() = arm(pc = true)

    private fun arm(pc: Boolean) {
        if (busy || (if (pc) _state.value.pc else _state.value.link) !is LinkState.Ready) return
        haptics.launch()
        _state.update { it.copy(bumps = it.bumps + 1, viaPc = pc) }
        show()
    }

    private fun show() {
        val s = _state.value
        active.stage(
            Stage(
                s.files.size, s.files.sumOf { it.size.coerceAtLeast(0) },
                s.files.take(Link.MAX_ITEMS).map { Stage.Item(it.name, it.mime) }, s.look.colors.map { it.toArgb() },
            ),
        )
        repeat(Link.MAX_ITEMS, ::sendPreview)
        _state.update { it.copy(armed = true, waitingForFiles = false, progress = null) }
        tidy?.cancel()
        tidy = viewModelScope.launch {
            delay(120_000)
            disarm()
        }
    }

    fun disarm() {
        if (!_state.value.armed) return
        tidy?.cancel()
        active.stage(null)
        _state.update { it.copy(armed = false) }
    }

    fun drag(position: Float) {
        val now = SystemClock.elapsedRealtime()
        val gap = if (fast) 12 else 70
        // The last position matters most: the pile has to be all the way across.
        if (now - draggedAt < gap && position > -150f) return
        draggedAt = now
        active.drag(position)
    }

    fun send() {
        val files = _state.value.files
        tidy?.cancel()
        batch = files
        val going = active.session?.send(files) == true
        if (!going) active.stage(null)
        _state.update { it.copy(armed = false, notice = if (going) null else "The connection dropped. Try again in a moment.") }
    }

    fun cancel() {
        link.session?.cancel()
        pcLink.session?.cancel()
    }

    /** Puts away what the last transfer left on the screen. */
    fun finish() {
        tidy?.cancel()
        _state.update { it.tidied() }
    }

    private fun UiState.tidied() = if (progress?.finished != true) this else {
        copy(progress = null, received = emptyList(), peer = null, peerImages = emptyMap(), notice = null)
    }

    fun answerCode(same: Boolean) = (if (_state.value.pc is LinkState.Code) pcLink else link).answerCode(same)

    fun pairPc() {
        pcLink.pairNew()
        _state.update { it.tidied().copy(pairingPc = true, address = Lan.addresses().firstOrNull()?.address?.hostAddress) }
    }

    fun stopPairingPc() {
        if (!_state.value.pairingPc) return
        _state.update { it.copy(pairingPc = false) }
        pcLink.stop()
        if (pcs.hasPeers) pcLink.start()
    }

    fun forgetPcs() {
        pcs.forgetAll()
        pcLink.stop()
        _state.update { it.copy(hasPc = false, pairingPc = false) }
    }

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
        tidy = viewModelScope.launch {
            delay(ms)
            _state.update(change)
        }
    }

    // --- News from the connections --------------------------------------------------------

    /** What each connection has to say, with which one it is. */
    private inner class Side(private val pc: Boolean) : Link.Events {
        private val mine get() = _state.value.viaPc == pc

        override fun onLink(state: LinkState) {
            val gone = mine && _state.value.armed && state !is LinkState.Ready
            if (gone) tidy?.cancel()
            _state.update {
                val s = if (gone) it.copy(armed = false) else it
                if (pc) {
                    val paired = state is LinkState.Ready
                    s.copy(pc = state, hasPc = pcs.hasPeers, pairingPc = s.pairingPc && !paired)
                } else {
                    s.copy(link = state, pairing = link.pairing)
                }
            }
        }

        override fun onBump() {
            if (!pc) this@FilexViewModel.onBump()
        }

        override fun onPeerStage(stage: Stage?) {
            if (stage != null) {
                // One thing at a time on the screen.
                if (busy || _state.value.armed) return
                peerDrag.floatValue = FAR
                _state.update {
                    it.copy(
                        viaPc = pc, peer = stage, peerImages = emptyMap(), waitingForFiles = false,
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

        override fun onUnsent(unsent: List<OutFile>) = this@FilexViewModel.onUnsent(unsent)

        override fun onProgress(progress: Progress) {
            if (!mine) {
                // The end of something that has already left the screen.
                if (progress.finished) return
                _state.update { it.copy(viaPc = pc, peer = null, peerImages = emptyMap()) }
            }
            this@FilexViewModel.onProgress(progress)
        }
    }

    private fun showPreview(index: Int, image: ByteArray) {
        if (_state.value.peer == null || index !in 0 until Link.MAX_ITEMS) return
        viewModelScope.launch {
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
        val files = unsent + s.files.filter { it !in batch }
        s.copy(files = files, images = s.images.filterKeys { ref -> files.any { it.ref == ref } })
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
            if (!progress.sending && !progress.finished) haptics.land()
        } else if (progress.doneFiles > before!!.doneFiles && !progress.finished) {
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
                received = if (starting && !progress.sending) emptyList() else it.received,
            )
        }
        if (progress.finished) ended(progress) else showOutside(progress)
    }

    private fun ended(p: Progress) {
        TransferService.note.value = null
        val good = p.outcome == Outcome.DONE && p.failedFiles == 0
        if (good) haptics.done() else haptics.trouble()
        if (!visible) _state.value.words().let { (title, detail) -> TransferService.tell(getApplication(), title, detail) }
        // "Sent" has nothing left to do, so it goes by itself.
        if (good && p.sending) later(6_000) { it.tidied() }
    }

    private fun showOutside(p: Progress) {
        val s = _state.value
        val other = if (s.viaPc) s.pcName ?: "your computer" else s.phoneName ?: "the other phone"
        val title = if (p.sending) "Sending ${files(p.count)} to $other" else "Getting ${files(p.count)} from $other"
        val note = TransferService.Note(title, s.words().second.substringBefore('\n'), (p.share * 100).toInt())
        val start = TransferService.note.value == null
        TransferService.note.value = note
        if (start) TransferService.start(getApplication())
    }

    private companion object {
        /** Well below the top edge of the other screen, which is out of sight on this one. */
        const val FAR = 1000f
    }
}

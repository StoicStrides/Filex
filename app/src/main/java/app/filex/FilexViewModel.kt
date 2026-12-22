package app.filex

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.VibratorManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.filex.core.BumpDetector
import app.filex.core.Link
import app.filex.core.LinkState
import app.filex.core.OutFile
import app.filex.core.Progress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class UiState(
    val allowed: Boolean = true,
    val link: LinkState = LinkState.Off,
    val pairing: Boolean = false,
    val files: List<OutFile> = emptyList(),
    val adding: Boolean = false,
    val progress: Progress? = null,
    val received: List<Received> = emptyList(),
    /** Goes up by one with every bump, to set off the ripple. */
    val bumps: Int = 0,
    val threshold: Float = BumpDetector.NORMAL,
    val notice: String? = null,
)

class FilexViewModel(app: Application) : AndroidViewModel(app), Link.Events, SensorEventListener {
    private val prefs = Prefs(app)
    private val storage = Storage(app) { file -> _state.update { it.copy(received = it.received + file) } }
    private val handler = Handler(Looper.getMainLooper())
    private val radio = BleRadio(app, { s, first -> link.attach(s, first) }, { link.onProblem(it) })
    private val link: Link = Link(prefs, storage, radio, WifiDirect(app), { handler.post(it) }, SystemClock::elapsedRealtime, this)
    private val sensors = app.getSystemService(SensorManager::class.java)
    private val vibrator = app.getSystemService(VibratorManager::class.java).defaultVibrator
    private val detector = BumpDetector(prefs.threshold)

    private val _state = MutableStateFlow(UiState(threshold = prefs.threshold))
    val state = _state.asStateFlow()

    private var stopping: Job? = null
    private var sync: Job? = null
    private var batch: List<OutFile> = emptyList()

    // --- Lifecycle -------------------------------------------------------------------------

    fun onVisible(allowed: Boolean) {
        stopping?.cancel()
        _state.update { it.copy(allowed = allowed) }
        if (!allowed) return
        if (_state.value.link == LinkState.Off) radio.renew()
        link.start()
        link.retryWifi()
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
        sensors.unregisterListener(this)
        sync?.cancel()
        // Choosing photos hides the app for a moment, so keep the connection for a while.
        stopping = viewModelScope.launch {
            do delay(60_000) while (link.busy)
            link.stop()
        }
    }

    override fun onCleared() {
        sensors.unregisterListener(this)
        link.stop()
    }

    // --- Bumps -----------------------------------------------------------------------------

    override fun onSensorChanged(e: SensorEvent) {
        val at = SystemClock.elapsedRealtime()
        if (detector.onReading(e.values[0], e.values[1], e.values[2], at)) link.session?.onLocalBump(at)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onBump() {
        vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
        _state.update { it.copy(bumps = it.bumps + 1) }
        send()
    }

    // --- What the person does --------------------------------------------------------------

    fun add(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(adding = true, received = emptyList()) }
            val files = withContext(Dispatchers.IO) { uris.map(storage::describe) }
            val missing = files.count { it == null }
            _state.update {
                it.copy(
                    adding = false,
                    files = (it.files + files.filterNotNull()).distinctBy(OutFile::ref),
                    progress = it.progress?.takeIf { p -> !p.finished },
                    notice = if (missing > 0) "${files(missing)} couldn't be opened" else it.notice,
                )
            }
        }
    }

    fun clearFiles() {
        if (link.session?.sending == true) return
        _state.update { it.copy(files = emptyList()) }
        viewModelScope.launch(Dispatchers.IO) { storage.clearOutbox() }
    }

    fun send() {
        val files = _state.value.files
        if (link.session?.send(files) == true) batch = files
    }

    fun answerCode(same: Boolean) = link.answerCode(same)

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

    fun notice(text: String?) = _state.update { it.copy(notice = text) }

    // --- News from the connection ---------------------------------------------------------

    override fun onLink(state: LinkState) = _state.update { it.copy(link = state, pairing = link.pairing) }

    override fun onProgress(progress: Progress) = _state.update {
        val starting = !progress.sending && progress.doneFiles == 0 && progress.failedFiles == 0 && progress.doneBytes == 0L
        val sent = progress.sending && progress.finished && progress.failedFiles == 0
        it.copy(
            progress = progress,
            notice = null,
            received = if (starting) emptyList() else it.received,
            // Files that didn't all get there stay chosen, ready for another try.
            files = if (sent) it.files - batch.toSet() else it.files,
        )
    }
}

fun files(n: Int) = if (n == 1) "1 file" else "$n files"

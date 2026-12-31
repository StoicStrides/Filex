package app.filex

import app.filex.core.Grounds
import app.filex.core.Watcher
import app.filex.core.Watched
import app.filex.core.Watch
import kotlinx.coroutines.isActive
import app.filex.core.Chosen
import app.filex.core.Handout
import app.filex.core.Finder
import app.filex.core.Shelves
import app.filex.core.Shared
import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.DocumentsContract
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import app.filex.core.Ask
import app.filex.core.BumpDetector
import app.filex.core.Crowd
import app.filex.core.Hub
import app.filex.core.Lan
import app.filex.core.LanDoor
import app.filex.core.Link
import app.filex.core.About
import app.filex.core.Carrier
import app.filex.core.Copying
import app.filex.core.Hello
import app.filex.core.Introducer
import app.filex.core.Itself
import app.filex.core.Msg
import app.filex.core.LinkState
import app.filex.core.Straight
import app.filex.core.Update
import app.filex.core.Updates
import app.filex.core.Net
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Peers
import app.filex.core.Progress
import app.filex.core.Radio
import app.filex.core.Recents
import app.filex.core.Spot
import app.filex.core.Stage
import app.filex.core.Streams
import app.filex.core.Wifi
import app.filex.core.asFiles
import app.filex.core.asFolder
import app.filex.core.Twice
import app.filex.core.Growing.Companion.with
import app.filex.core.MOST_FILES_AT_ONCE
import app.filex.core.TOO_MANY
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import android.content.Context
import java.lang.ref.WeakReference
import java.net.Inet4Address
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Holds the engine, which goes on when the screen is closed so that computers can stay connected. */
class FilexApp : Application() {
    val engine by lazy { Engine(this) }
}

/** Everything that Filex does, apart from drawing it. Runs on the main thread. */
class Engine(
    private val app: Application, node: Node = Tor(app),
    nearby: (onStreams: (Streams, Boolean, Boolean) -> Unit, onProblem: (String?) -> Unit, onGathering: () -> Unit) -> Nearby = { a, b, c -> BleRadio(app, a, b, c) },
    direct: WifiDirect = WifiDirect(app), wifi: Wifi = direct, net: Net = direct, me: Itself = itself(app) { Engine.screen?.get() }, private val straight: Straight = router(app),
) : SensorEventListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = Prefs(app)
    private val names = ShareNames(app)
    private val handler = Handler(Looper.getMainLooper())
    private val recents = Recents(File(app.filesDir, "recent.json"), Dispatchers.IO.limitedParallelism(1).let { one -> { scope.launch(one) { it() } } })
    private val storage = Storage(app, { prefs.place(it) }) { file ->
        if (!file.over.startsWith(CLIP)) _state.update { it.copy(received = it.received.with(file)) }
        handler.post {
            recents.add(file.over, nameOf(file.over), file.kept())
            val from = file.over.removePrefix(CLIP)
            val peer = if (from.isEmpty()) link.peerId else from.removePrefix("pc").toIntOrNull()?.takeIf { from.startsWith("pc") }?.let { hub[it]?.peerId } ?: from
            if (peer != null && prefs.watches.isNotEmpty()) watcher.came(peer, file.name, file.size)
        }
    }
    private val radio = nearby(
        { s, first, gathers -> if (crowd.running) crowd.attach(s, first) else link.attach(s, first, stranger = gathers) },
        { if (crowd.running) notice(it) else link.onProblem(it) },
        { if (_state.value.idle) link.disconnect() },
    )
    private val link: Link = Link(
        prefs, storage, radio, wifi, { handler.post(it) }, SystemClock::elapsedRealtime, Side(PHONE),
        free = { !hub.busy && !far.busy },
    )

    // Several phones nearby at once, for as long as the person is sending something to them. Meanwhile [link] rests.
    private val crowd: Crowd = Crowd(
        prefs,
        object : Radio by radio {
            override fun search() {
                radio.gathers = true
                radio.search()
            }

            override fun rest() {
                radio.rest()
                radio.gathers = false
            }
        },
        net, { handler.post(it) }, SystemClock::elapsedRealtime,
        disk = { id -> storage.inboxFor("near$id") }, events = { id -> Among(id) },
    )
    /** What each of them still has to get, if that isn't everything. */
    private val rest = HashMap<String, List<OutFile>>()

    // Computers have connections of their own, so that they never keep the other phone out.
    private val pcs = Prefs(app, computers = true)
    private val calls = app.getSystemService(WifiManager::class.java).createMulticastLock("filex").apply { setReferenceCounted(false) }
    private val door = LanDoor(
        { handler.post(it) }, listening = { on -> runCatching { if (on) calls.acquire() else calls.release() } }, stays = true,
        onLane = { id, s -> hub.lane(id, s) },
    ) { s, first -> hub.attach(s, first) }
    private val hub: Hub = Hub(
        pcs, door, { handler.post(it) }, SystemClock::elapsedRealtime,
        disk = { id -> storage.inboxFor("pc$id") },
        free = { id -> !link.busy && !crowd.busy && !far.busy && hub.ready.none { it.id != id && it.link.busy } },
        events = { id -> Side(id) },
    )

    // People far away come over Tor, which doesn't start before someone is turned on.
    /** Phones and computers together, because both can be far away. */
    private val both = object : Peers by prefs {
        private fun book(id: String) = if (pcs.secret(id) != null) pcs else prefs
        override val hasPeers get() = prefs.hasPeers || pcs.hasPeers
        override fun secret(id: String) = book(id).secret(id)
        override fun name(id: String) = book(id).name(id)
        override fun remember(id: String, secret: ByteArray) = book(id).remember(id, secret)
        override fun rename(id: String, name: String) = book(id).rename(id, name)
        val everyone get() = prefs.everyone + pcs.everyone
    }
    private val far: Far = Far(
        both, node, { handler.post(it) }, SystemClock::elapsedRealtime,
        disk = { peer -> storage.inboxFrom(peer) },
        free = { id -> !link.busy && !crowd.busy && !hub.busy && far.everyone.none { it.id != id && it.link.busy } },
        events = { id, _ -> if (id == Far.MINE || id == Far.THEIRS) meeting.events(id) else Away(id) },
        onProgress = { percent -> _state.update { it.copy(tor = percent, trouble = node.trouble) } },
        remember = { peer, secret, computer -> (if (computer) pcs else prefs).remember(peer, secret) },
        asks = { it !in prefs.noAsk }, straight = straight, goesStraight = { it in prefs.straight },
        shelf = Shelf(File(app.filesDir, "waiting"), HeldUris(app.contentResolver, app::mayRead) { Kind.entries.mapNotNull(prefs::place) + prefs.own.map { it.folder } + prefs.shared.map { it.second } + prefs.watches.map { Uri.parse(it.folder) } }),
    )
    private val meeting: Meeting = Meeting({ far }, { handler.post(it) }, { both.name(it) }, ::onMeet, onPaired = { peer ->
        // Pairing like this is only for reaching each other from far away, so that's on at once.
        setFar(peer, true)
        _state.update { it.copy(hasPc = pcs.hasPeers) }
    }, onDone = { name ->
        haptics.bump()
        _state.update { it.copy(bumps = it.bumps + 1) }
        say("Paired with $name")
        if (pcs.hasPeers) hub.start()
    })
    private val network = app.getSystemService(ConnectivityManager::class.java)
    private var watching: ConnectivityManager.NetworkCallback? = null
    private var leaving: Job? = null
    /** The network in use, and whether it costs nothing. */
    private var online: Pair<Network, Boolean>? = null

    private val active get() = _state.value.via.let { if (it == PHONE) link else if (it > 0) hub[it] else null }
    private val busy get() = link.busy || crowd.busy || hub.busy || far.busy
    private val introducer: Introducer by lazy {
        Introducer(object : Introducer.Host {
            override val myId get() = prefs.myId
            override fun about(id: String) = both.secret(id)?.let { About(id, both.name(id) ?: "Another device", pcs.secret(id) != null, id in prefs.far) }
            override fun connect(who: About, secret: ByteArray) {
                (if (who.computer) pcs else prefs).run { remember(who.id, secret); rename(who.id, who.name) }
                if (who.far) prefs.far = prefs.far + who.id
                _state.update { it.copy(hasPc = pcs.hasPeers, bumps = it.bumps + 1) }
                haptics.bump()
                reach()
                keepConnected()
                if (visible && pcs.hasPeers) hub.start()
                say("Connected with ${who.name}")
            }
            override var notes by prefs::introductions
            override fun onAsked(hello: Hello?) {
                if (hello != null && _state.value.hello == null) {
                    if (visible) haptics.land() else LinkService.tell(app, "Connect with ${hello.who.list()}?", "${hello.by} asks.", asks = true)
                }
                _state.update { it.copy(hello = hello) }
            }
            override fun onCopying(all: List<Copying>) = _state.update { it.copy(copying = all) }
            override fun say(text: String) = this@Engine.say(text)
            override val now get() = SystemClock.elapsedRealtime()
        })
    }
    val connections get() = introducer
    private val updates: Updates = Updates(me, object : Updates.Host {
        override val folder = File(app.filesDir, "updates")
        override val free get() = !busy
        override fun onChange(update: Update?) = _state.update { it.copy(update = update) }
        override fun say(text: String) { if (visible) notice(text) }
        override fun later(ms: Long, f: () -> Unit) { handler.postDelayed(f, ms) }
    }, Executors.newSingleThreadExecutor()) { handler.post(it) }
    private val sensors = app.getSystemService(SensorManager::class.java)
    private val detector = BumpDetector(prefs.threshold)
    private val slow = Slow(app)
    val haptics = Haptics(app).apply { level = prefs.look.haptics }

    private val _state = MutableStateFlow(
        UiState(
            threshold = prefs.threshold, look = prefs.look, hasPc = pcs.hasPeers,
            background = prefs.background, takesClips = prefs.takesClips, sendsClips = prefs.sendsClips, twice = twice(), places = places(), own = prefs.own, watches = prefs.watches, into = prefs.into, front = prefs.front, shared = sharedNames(),
            news = unread(app, prefs), farMobile = prefs.farMobile, farAlways = prefs.farAlways, recent = recents.all, myName = prefs.myName,
            version = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty(),
        ),
    )
    val state = _state.asStateFlow()

    /** Asks once, for people who gave the other permissions before this one existed. */
    fun shouldAskToNotify() = !prefs.askedToNotify.also { prefs.askedToNotify = true }

    /** Whether the person has answered if the place can stay in photos that are shared. */
    var askedForPlaces by prefs::askedForPlaces

    /** Where the other phone's pile is. Apart from the rest, because it changes with every frame. */
    val peerDrag = mutableFloatStateOf(FAR)

    /** Small pictures of the chosen files, for the other phone. */
    private val previews = HashMap<Any, ByteArray>()

    private var visible = false
    /** Also for a moment after it isn't [visible] any more, and until transfers are over. */
    private var around = false
    private var stopping: Job? = null
    private var sync: Job? = null
    private var tidy: Job? = null
    private var batch: List<OutFile> = emptyList()
    private var draggedAt = 0L

    /** Something copied while no computer was connected, kept for a moment in case one turns up. */
    private var clipWaiting: (() -> List<String>)? = null

    init {
        LinkService.onCancel = ::cancel
        storage.clearInboxes(both.everyone)
        storage.freshOutbox().let { tidy -> scope.launch(Dispatchers.IO) { tidy() } }
        updates.start()
        introducer.start()
        if (prefs.watches.isNotEmpty()) handler.post { watcher.set(prefs.watches) }
        scope.launch { state.map { it.idle }.distinctUntilChanged().collect { radio.watch(it && visible) } }
        scope.launch { state.map { it.holds }.distinctUntilChanged().collect { if (!it) Grip.letGo(app) } }
        // Not before it's known who there is.
        scope.launch { state.map { it.people }.distinctUntilChanged().drop(1).collect(names::show) }
    }

    // --- Lifecycle -------------------------------------------------------------------------

    fun onVisible(allowed: Boolean) {
        visible = true
        around = true
        stopping?.cancel()
        _state.update { it.copy(allowed = allowed) }
        if (!allowed) return
        if (!crowd.running) {
            if (_state.value.link == LinkState.Off) radio.renew()
            link.start()
            link.retryWifi()
            radio.watch(_state.value.idle)
        }
        if (pcs.hasPeers) hub.start()
        hub.rest(false)
        far.rest(false)
        reach()
        LinkService.seen(app)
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
        radio.watch(false)
        sensors.unregisterListener(this)
        sync?.cancel()
        // Choosing photos hides the app for a moment, so keep the connection for a while. A transfer
        // carries on for as long as it takes, with LinkService keeping the phone awake.
        stopping = scope.launch {
            do delay(60_000) while (busy || _state.value.queued || _state.value.meet?.over == false)
            disperse()
            link.stop()
            stopPairingPc()
            if (prefs.background) hub.rest(true) else hub.stop()
            around = false
            far.rest(true)
            reach()
        }
    }

    /** Called when Android starts Filex by itself, after a restart or an update. */
    fun onWokenUp() {
        if (visible) return
        if (prefs.background && pcs.hasPeers) {
            hub.start()
            hub.rest(true)
        }
        far.rest(true)
        // Someone may be waiting for something, too, which only shows once everyone is there.
        reach()
        keepConnected()
    }

    /**
     * Has the service stay for as long as computers should be able to reach this phone. With [again], it's
     * started even if it should be there already, in case Android shut it down.
     */
    private fun keepConnected(again: Boolean = false) {
        val s = _state.value
        val home = prefs.background && pcs.hasPeers
        val away = if (prefs.farAlways) s.people.filter { it.on } else emptyList()
        val there = (if (home) s.computers.map { it.name } else emptyList()) + away.filter { it.link is LinkState.Ready }.map { it.name }
        val hoped = (if (home) listOf("your computer") else emptyList()) + away.map { it.name }
        val queue = s.people.filter { it.waiting > 0 && it.stuck == null }
        val before = LinkService.standby.value
        LinkService.standby.value = if (s.hand?.url != null) LinkService.Standby("Sharing with a QR code", false) else if (s.meet?.over == false) LinkService.Standby("Pairing far away", false) else if (hoped.isEmpty() && !far.waits && !s.queued) null else {
            LinkService.Standby(if (queue.isNotEmpty()) "${files(queue.sumOf { it.waiting })} waiting for ${queue.map { it.name }.list()}" else if (hoped.isEmpty()) "Files are waiting" else if (there.isEmpty()) "Ready for ${hoped.list()}" else "Connected to ${there.list()}", home && s.computers.isNotEmpty())
        }
        if ((again || before == null) && LinkService.standby.value != null) LinkService.start(app)
        WaitingJob.set(app, far.waits)
    }

    fun setBackground(on: Boolean) {
        prefs.background = on
        _state.update { it.copy(background = on) }
        keepConnected()
    }

    /** The screen is gone for good, and with it Android's permission to read the files that were chosen. */
    fun onClosed() {
        unhand()
        if (busy) return
        disperse()
        // The others are on the shelf.
        far.everyone.forEach { it.cancel(onlyLoose = true) }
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

    /** [to] is who they're for, if that's clear already. */
    fun add(uris: List<Uri>, to: String? = null, asks: Boolean = true) {
        if (uris.isNotEmpty()) add(to) {
            Grip.hold(app, uris.filterNot(app::mayRead))
            val files = uris.distinct().map(storage::describe)
            files.singleOrNull()?.takeIf { asks && Updates.looksLike(it.name) }?.let { all ->
                _state.update { it.copy(forAll = all.ref as Uri) }
                return@add emptyList<OutFile>() to null
            }
            val missing = files.count { it == null }
            files.filterNotNull() to if (missing > 0) "${files(missing)} couldn't be opened" else null
        }
    }

    val thumbs: Thumbs = PhoneThumbs(app.contentResolver)

    /** Shows the photos on this phone, to pick some. */
    fun openGallery() {
        val some = app.sees() == Sees.SOME
        _state.update { it.copy(gallery = Gallery(it.gallery?.shots, some)) }
        scope.launch {
            val shots = withContext(Dispatchers.IO) { runCatching { app.contentResolver.shots() }.getOrDefault(emptyList()) }
            _state.update { if (it.gallery == null) it else it.copy(gallery = Gallery(shots, some)) }
        }
    }

    fun closeGallery() = _state.update { it.copy(gallery = null) }

    fun addShots(uris: List<Uri>) {
        closeGallery()
        add(uris)
    }

    /** Sends what was copied: pictures and files as they are, and text as a small file. */
    fun paste() {
        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip
        val items = List(clip?.itemCount ?: 0) { clip!!.getItemAt(it) }
        add {
            // Read right away, because the permission for it ends with the next thing that's copied.
            val files = storage.pasted(items.mapNotNull { it.uri })
            val text = if (files.isNotEmpty()) "" else items.mapNotNull { i -> (i.text ?: i.uri?.takeIf { it.scheme?.startsWith("http") == true })?.toString() }.joinToString("\n")
            files.ifEmpty { listOfNotNull(storage.note(text)) }.let { it to if (it.isEmpty()) "There's nothing to paste" else null }
        }
    }

    fun addText(text: String) = add { listOfNotNull(storage.note(text)) to null }

    /** Puts what a small text file says on the clipboard here. False when it's too long for that. */
    fun copyText(file: Received): Boolean {
        val text = storage.text(file.uri) ?: return false
        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(FROM_PC, text))
        return true
    }

    /** What to do with a download that has every version in it. */
    fun passOn(yes: Boolean) {
        val all = _state.value.forAll ?: return
        _state.update { it.copy(forAll = null) }
        if (!yes) return add(listOf(all), asks = false)
        _state.update { it.copy(adding = true) }
        updates.take({ app.contentResolver.openInputStream(all)!! }) { new ->
            _state.update { it.copy(adding = false, notice = Updates.words(new)) }
        }
    }

    /** This is a new version, and the person was just looking at Filex when it was installed. */
    fun onUpdated() {
        if (System.currentTimeMillis() - prefs.updatingAt !in 0..600_000) return
        prefs.updatingAt = 0
        runCatching { app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        // Most phones don't allow that, and say nothing. Their installer has a button for it, and this is for when that was missed.
        handler.postDelayed({ if (!visible) LinkService.tell(app, "Filex is up to date", "Tap to open it.", asks = true) }, 15_000)
    }

    /** Gets the newer version that another device has, or installs it. */
    fun update() = updates.go()

    fun readNews() {
        prefs.newsRead = _state.value.news.maxOf { it.build }
        _state.update { it.copy(news = emptyList()) }
    }

    /** A folder goes with everything in it, and arrives the same way. */
    fun addFolder(tree: Uri) = add {
        Grip.hold(app, listOf(tree))
        val files = storage.readFolder(tree)
        files to when {
            files.isEmpty() -> "There's nothing in that folder"
            else -> null
        }
    }

    /** [read] finds the files, and has something to say if that didn't go well. */
    private fun add(to: String? = null, read: () -> Pair<List<OutFile>, String?>) {
        // Something else is on its way, so these go after it.
        if (busy && !_state.value.gathering) return later(to, read)
        scope.launch {
            _state.update { it.tidied().copy(adding = true) }
            val (found, problem) = withContext(Dispatchers.IO) { read() }
            _state.update {
                // Something that's chosen again may have changed.
                val new = found.mapTo(HashSet(), OutFile::ref)
                val rest = it.files.filter { f -> f.ref !in new }
                val all = rest + if (found.firstOrNull()?.dir.isNullOrEmpty()) found.asFiles(rest) else found.asFolder(rest)
                it.copy(adding = false, notice = problem ?: if (all.size > MOST_FILES_AT_ONCE) TOO_MANY else it.notice, files = all.take(MOST_FILES_AT_ONCE))
            }
            loadImages()
            val now = _state.value
            if (now.gathering) now.chosen.forEach(::show)
            if (now.files.isEmpty() || now.armed || now.gathering) return@launch
            if (to != null) return@launch aimFor(to)
            // With only one computer around, there's nothing to bump or choose, so go straight on.
            if (now.waitingForFiles) arm() else if (now.phoneName == null) now.computers.singleOrNull()?.takeIf { now.away.isEmpty() }?.let { arm(it.id) }
        }
    }

    private fun later(to: String?, read: () -> Pair<List<OutFile>, String?>) {
        scope.launch {
            val (found, problem) = withContext(Dispatchers.IO) { read() }
            if (problem != null) say(problem)
            if (found.isEmpty()) return@launch
            _state.update { s ->
                val all = s.next?.files.orEmpty()
                val there = all.mapTo(HashSet(), OutFile::ref)
                s.copy(next = Next((all + if (found[0].dir.isEmpty()) found.filter { it.ref !in there }.asFiles(all) else found.asFolder(all)).distinctBy(OutFile::ref).take(MOST_FILES_AT_ONCE)))
            }
            if (found.size > MOST_FILES_AT_ONCE) say(TOO_MANY)
            // Picked in the share menu already.
            if (to != null) _state.value.run { targets.firstOrNull { if (it.id == PHONE) nearby == to else (computers.firstOrNull { c -> c.id == it.id }?.peer ?: people.firstOrNull { p -> p.id == it.id && it.id != 0 }?.peer) == to } }?.let(queue.pick)
        }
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
            _state.update { s -> s.copy(next = s.next?.copy(to = to, put = emptyMap())) }
            if (_state.value.nextGoing?.offered.orEmpty().none { it.id.isNotEmpty() }) enqueue()
        },
        putIn = { files, spot -> _state.update { s -> s.copy(next = s.next?.let { n -> n.copy(put = n.put + files.map { it.ref to spot }) }) } },
        settle = {
            val s = _state.value
            s.next?.let { n -> s.of(n).let { of -> of.toPeer?.let { remember(it, of) } } }
            enqueue()
        },
        unpick = { _state.update { it.copy(next = it.next?.copy(to = null, put = emptyMap())) } },
        clear = { _state.update { it.copy(next = null) } },
        take = { id ->
            val q = _state.value.queue.firstOrNull { it.id == id }
            _state.update { s -> s.copy(queue = s.queue.filter { it.id != id }) }
            if (q != null) overs.remove(id)?.invoke(q.files)
            keepConnected()
        },
        again = { id ->
            _state.update { s -> s.copy(queue = s.queue.map { if (it.id == id) it.copy(why = null) else it }) }
            goOn()
        },
    )

    private fun enqueue() {
        val s = _state.value
        val n = s.next ?: return
        val to = n.to ?: return
        _state.update { it.copy(next = null) }
        val of = s.of(n)
        // Whoever is far away has a queue of their own, which also waits for them.
        if (to.id < 0) return far[to.id]?.send(Parcel(of.placed(), of.stage())) ?: Unit
        val peer = of.toPeer ?: return
        _state.update { it.copy(queue = it.queue + Queued(++lastQueued, peer, to.name, n.files, n.put)) }
        keepConnected()
        goOn()
    }

    /** Starts with what's next, as soon as nothing else is going on. */
    private fun goOn() {
        val s = _state.value
        // Whatever is in the way is over at some point, and doesn't always say so.
        if (s.queued && !looking) {
            looking = true
            handler.postDelayed({ looking = false; goOn() }, 3_000)
        }
        if (busy || s.gathering || s.files.isNotEmpty() || s.adding || s.peer != null || s.moving != null || s.progress?.finished == false) return
        val q = s.queue.firstOrNull { it.why == null && s.near(it.peer) != null && SystemClock.elapsedRealtime() >= it.after } ?: return
        tidy?.cancel()
        _state.update { it.tidied().copy(queue = it.queue - q, files = q.files, images = emptyMap(), via = s.near(q.peer)!!, put = q.put, settled = true) }
        show()
        send()
        fromQueue = true
        scope.launch { loadImages() }
        if (busy) {
            over = overs.remove(q.id)
            return
        }
        // Its connection has only just gone. It's its turn again when that's back.
        _state.update { it.copy(queue = listOf(q) + it.queue, files = emptyList(), images = emptyMap(), put = emptyMap(), settled = false, notice = null) }
    }

    /** One is over. Whatever didn't get there makes room for the next one, instead of holding it up. */
    private fun afterThat(p: Progress) {
        val s = _state.value
        val waits = fromQueue && (p.outcome == Outcome.LOST || p.outcome == Outcome.BUSY)
        fromQueue = false
        if (p.sending) over?.let { say ->
            over = null
            val left = if (p.outcome == Outcome.DONE && p.failedFiles == 0) emptyList() else s.files
            // They stay in their folder, and go again from there.
            if (left.isNotEmpty()) {
                previews.clear()
                _state.update { it.tidied().copy(files = emptyList(), images = emptyMap(), put = emptyMap(), settled = false) }
            }
            say(left)
            return goOn()
        }
        if (p.sending && s.via >= 0 && !s.gathering && (s.queue.isNotEmpty() || waits)) {
            val peer = s.toPeer ?: batchFor
            if (!(p.outcome == Outcome.DONE && p.failedFiles == 0) && s.files.isNotEmpty() && peer != null) {
                val rest = Queued(++lastQueued, peer, both.name(peer) ?: s.other, s.files, s.put)
                val mine = stopped
                previews.clear()
                _state.update {
                    it.copy(
                        progress = null, files = emptyList(), images = emptyMap(), put = emptyMap(), settled = false,
                        queue = if (mine) it.queue else it.queue.putBack(rest, p, SystemClock.elapsedRealtime()),
                    )
                }
            }
        }
        goOn()
    }
    /** Who the last files were for, in case they've gone. */
    private var batchFor: String? = null

    /** Goes on as soon as whoever was picked in the share menu is there. Android may have started Filex only just now. */
    private suspend fun aimFor(peer: String) {
        repeat(60) { n ->
            val s = _state.value
            // The person has gone on in the meantime.
            if (s.files.isEmpty() || s.armed || s.gathering || busy) return
            val id = if (s.nearby == peer) PHONE else s.computers.firstOrNull { it.peer == peer }?.id
                ?: s.away.firstOrNull { it.peer == peer }?.takeIf { it.link is LinkState.Ready || n > 20 }?.id
            if (id != null) return arm(id)
            delay(250)
        }
    }

    private fun nameOf(over: String) = (if (over.isEmpty()) _state.value.phoneName else _state.value.computers.firstOrNull { "pc${it.id}" == over }?.name ?: both.name(over.removePrefix(CLIP))) ?: "Someone"

    /** All of it has arrived, or whatever could. */
    private fun keep(over: String) {
        recents.end(over)
        showRecent()
    }

    /** Folders that something was moved to are only kept for as long as they're in the list. */
    private fun showRecent() {
        _state.update { it.copy(recent = recents.all) }
        val trees = recentTrees()
        for (tree in prefs.movedTo.filter { it !in trees && it != _state.value.moved?.folder }) {
            prefs.movedTo -= tree
            if (!prefs.uses(tree)) runCatching { app.contentResolver.releasePersistableUriPermission(tree, BOTH) }
        }
    }

    private fun recentTrees() = recents.all.flatMap { it.files }.mapNotNullTo(HashSet()) { k -> Uri.parse(k.ref).takeIf(DocumentsContract::isTreeUri)?.let(::treeOf) }

    private fun treeOf(uri: Uri) = DocumentsContract.buildTreeDocumentUri(uri.authority, DocumentsContract.getTreeDocumentId(uri))

    fun clearRecent() {
        recents.clear()
        showRecent()
    }

    /** Whether something that arrived earlier is still there, and the folder that it's in. */
    fun has(uri: Uri) = storage.has(uri)
    fun folderOf(uri: Uri) = storage.folderOf(uri)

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
        _state.update { it.copy(files = emptyList(), images = emptyMap(), progress = null, put = emptyMap(), settled = false) }
        // Something that's waiting for someone may still need it.
        if (_state.value.run { people.none { it.waiting > 0 } && queue.isEmpty() && next == null }) scope.launch(Dispatchers.IO) { storage.clearOutbox() }
    }

    // --- Several phones at once ------------------------------------------------------------

    /** Asks phones nearby to come, so that all of them can get what's chosen. */
    fun gather() {
        val s = _state.value
        if (busy || s.gathering || s.files.isEmpty()) return
        disarm()
        haptics.launch()
        link.stop()
        rest.clear()
        _state.update { it.tidied().copy(gathering = true, friends = emptyList(), waitingForFiles = false, notice = null, bumps = it.bumps + 1) }
        crowd.start()
    }

    /** Back to one phone at a time. What everyone has got isn't chosen any more. */
    fun disperse() {
        val s = _state.value
        if (!s.gathering) return
        crowd.stop()
        rest.clear()
        LinkService.note.value = null
        _state.update { it.copy(gathering = false, friends = emptyList(), speed = 0) }
        if (s.friends.any { it.done } && s.friends.none { it.progress != null && !it.done }) clearFiles()
        if (visible) link.start()
    }

    /** Leaves someone out, or not. Once the others have been sent something, a tap sends it to this one too. */
    fun tap(peer: String) {
        val s = _state.value
        val f = s.friends.firstOrNull { it.peer == peer && it.open } ?: return
        if (s.scene == Scene.SHARING || s.scene == Scene.SHARED) return share(listOf(f))
        val now = f.copy(out = !f.out)
        _state.update { it.copy(friends = it.friends.map { x -> if (x.peer == peer) now else x }) }
        if (now.out) crowd[f.id]?.stage(null) else show(now)
    }

    /** Lets someone see what's coming. */
    private fun show(f: Friend) {
        val s = _state.value
        crowd[f.id]?.stage(s.stage())
        // Over Bluetooth, more pictures would hold up the files.
        val most = if ((f.link as? LinkState.Ready)?.fast == true) Link.MAX_ITEMS else 2
        s.bundles.take(most).forEachIndexed { i, b -> previews[b.face.ref]?.let { crowd[f.id]?.preview(i, it) } }
    }

    fun shareAgain() = share(_state.value.friends.filter { it.progress != null && it.open })

    private fun share(who: List<Friend>) {
        crowdPace.clear()
        _state.update { it.copy(speed = 0) }
        who.forEach { f -> crowd[f.id]?.session?.send(rest[f.peer]?.ifEmpty { null } ?: _state.value.files) }
    }

    private val crowdPace = ArrayDeque<Pair<Long, Long>>()

    /** What each of several phones has to say. */
    private inner class Among(private val id: Int) : Link.Events {
        private var peer: String? = null

        private fun friend(change: (Friend) -> Friend) = _state.update { s -> s.copy(friends = s.friends.map { if (it.peer == peer) change(it) else it }) }

        override fun onLink(state: LinkState) {
            val link = crowd[id]
            if (state is LinkState.Ready || state is LinkState.Code) {
                val who = link?.peerId ?: return
                peer = who
                val name = (state as? LinkState.Ready)?.name ?: prefs.name(who) ?: "New phone"
                val before = _state.value.friends.firstOrNull { it.peer == who }
                val now = (before ?: Friend(who, name, id, state)).copy(name = name, id = id, link = state)
                _state.update { s -> s.copy(friends = if (before == null) s.friends + now else s.friends.map { if (it.peer == who) now else it }) }
                if (!now.there || before?.there == true) return
                // Somebody new, or back again.
                if (visible) haptics.fileDone()
                reach()
                if (!now.out && now.progress == null && _state.value.scene != Scene.SHARING) show(now)
            } else if (state !is LinkState.Connecting) {
                val gone = peer ?: return
                peer = null
                // Whoever has got something stays on the screen, unless they're back already.
                _state.update { s ->
                    s.copy(friends = s.friends.mapNotNull { if (it.peer != gone || it.id != id) it else if (it.progress == null) null else it.copy(link = LinkState.Searching) })
                }
            }
        }

        override fun onUnsent(unsent: List<OutFile>) {
            peer?.let { rest[it] = unsent }
        }

        override fun onProgress(progress: Progress) {
            if (peer == null || !progress.sending) return
            friend { it.copy(progress = progress) }
            val now = SystemClock.elapsedRealtime()
            val s = _state.value
            crowdPace.addLast(now to s.friends.sumOf { it.progress?.doneBytes ?: 0 })
            while (crowdPace.size > 2 && now - crowdPace.first().first > 3_000) crowdPace.removeFirst()
            if (now - shownAt > 700) {
                shownAt = now
                val (t, b) = crowdPace.first()
                if (now - t > 300) _state.update { it.copy(speed = ((crowdPace.last().second - b) * 1000 / (now - t)).coerceAtLeast(0)) }
            }
            if (!progress.finished) return tellCrowd()
            // Each of them gets a tick and a buzz of their own.
            if (progress.outcome == Outcome.DONE && progress.failedFiles == 0) haptics.done() else haptics.trouble()
            crowdPace.clear()
            if (_state.value.scene == Scene.SHARING) return tellCrowd()
            LinkService.note.value = null
            handler.post { far.go() }
            if (!visible) _state.value.words().let { (title, detail) -> LinkService.tell(app, title, detail) }
        }

        override fun onBump() = Unit
        override fun onPeerStage(stage: Stage?) = Unit
        override fun onPeerPreview(index: Int, image: ByteArray) = Unit
        override fun onPeerDrag(position: Float) = Unit
    }

    private fun tellCrowd() {
        val s = _state.value
        val n = s.friends.count { it.moving }
        val start = LinkService.note.value == null
        LinkService.note.value = LinkService.Note(
            "Sending ${files(s.files.size)} to ${if (n == 1) s.friends.first { it.moving }.name else "$n phones"}", s.words().second.substringBefore('\n'), (s.share * 100).toInt(),
        )
        if (start) LinkService.start(app)
    }

    /** Gets the files ready to swipe, with the glow but without a bump. */
    fun arm() = arm(PHONE)

    /** The same for [to], which is a computer's or a person's number, or [PHONE]. */
    fun arm(to: Int) {
        val s = _state.value
        if (busy || if (to == PHONE) s.phoneName == null else if (to < 0) s.people.none { it.id == to } else s.computers.none { it.id == to }) return
        haptics.launch()
        _state.update { it.copy(bumps = it.bumps + 1, via = to, put = if (it.via == to) it.put else emptyMap(), settled = false) }
        show()
    }

    private fun show() {
        val s = _state.value
        active?.stage(s.stage())
        repeat(Link.MAX_ITEMS, ::sendPreview)
        _state.update { it.copy(armed = true, waitingForFiles = false, progress = null) }
        waitForSwipe()
    }

    private fun waitForSwipe() {
        tidy?.cancel()
        tidy = scope.launch {
            // Choosing folders can take longer than a swipe.
            do delay(120_000) while (_state.value.asksFolder)
            disarm()
        }
    }

    /** What the other person gets to see of the files. */
    private fun UiState.stage() = Stage(
        files.size, files.sumOf { it.size.coerceAtLeast(0) }, bundles.take(Link.MAX_ITEMS).map { it.item }, look.colors.map { it.toArgb() },
    )

    fun disarm() {
        if (!_state.value.armed) return
        tidy?.cancel()
        active?.stage(null)
        _state.update { it.copy(armed = false) }
    }

    fun drag(position: Float) {
        val now = SystemClock.elapsedRealtime()
        val s = _state.value
        val gap = if (if (s.gathering) s.chosen.all { (it.link as LinkState.Ready).fast } else fast) 12 else 70
        // The last position matters most: the pile has to be all the way across.
        if (now - draggedAt < gap && position > -150f) return
        draggedAt = now
        if (s.gathering) s.chosen.forEach { crowd[it.id]?.drag(position) } else active?.drag(position)
    }

    fun send() {
        if (_state.value.gathering) return share(_state.value.chosen)
        val files = _state.value.files
        // Whoever it was for has gone just now.
        if (!_state.value.armed) return
        tidy?.cancel()
        val s = _state.value
        s.toPeer?.let {
            names.used(it)
            setFront(prefs.front.used(it))
        }
        if (s.via < 0) return sendFar()
        batch = files
        batchFor = s.toPeer
        val going = active?.session?.send(s.placed()) == true
        if (!going) active?.stage(null)
        _state.update { it.copy(armed = false, notice = if (going) null else "The connection dropped. Try again in a moment.") }
    }

    /** Leaves the files with the connection, which sends them when the other person is there and says yes. */
    private fun sendFar() {
        val s = _state.value
        if (s.files.isEmpty()) return
        val pictures = s.bundles.take(Link.MAX_ITEMS).mapIndexedNotNull { i, b -> previews[b.face.ref]?.let { i to it } }.toMap()
        far[s.via]?.send(Parcel(s.placed(), s.stage(), pictures))
        previews.clear()
        _state.update { it.copy(armed = false, files = emptyList(), images = emptyMap(), progress = null, notice = null, put = emptyMap(), settled = false) }
    }

    /** The chosen files with the folder that each one goes to. Those for the same one go after each other. */
    private fun UiState.placed() = files.map { it.copy(place = it.place.ifEmpty { going.spot(it) }) }.let { all -> all.groupBy { it.place }.values.flatten() }

    /** Sends [files] to one of the folders on the computer. The usual one has no name. */
    fun putIn(files: List<OutFile>, spot: String) = _state.update { s -> s.copy(put = s.put + files.map { it.ref to spot }) }

    /** The person is done choosing folders, or wants to choose again. */
    fun settle(done: Boolean) {
        val s = _state.value
        if (done) s.toPeer?.let { remember(it, s) }
        _state.update { it.copy(settled = done) }
        if (s.armed) waitForSwipe()
    }

    /** What went where, for the next time. */
    private fun remember(peer: String, s: UiState) {
        val went = s.going.remember(s.files)
        prefs.setWentOf(peer, went)
        _state.update { it.copy(went = it.went + (peer to went)) }
    }

    /** Gives a device another name here, or this phone everywhere, which [peer] is null for. Nothing at all brings back its own. */
    fun call(peer: String?, name: String) {
        if (peer == null) prefs.setMyName(name) else (if (pcs.secret(peer) != null) pcs else prefs).setName(peer, name)
        _state.update { it.copy(myName = prefs.myName) }
        link.tellName()
        hub.tellName()
        far.tellName()
        reach()
        keepConnected()
    }

    private fun onSpots(peer: String?, spots: List<Spot>) {
        if (peer == null) return
        prefs.setSpotsOf(peer, spots)
        _state.update { it.copy(spots = it.spots + (peer to spots)) }
    }

    val waits get() = far.waits

    /** Whether to ask now if Filex may keep going out of sight. Only the first time that something has to wait. */
    fun asksToStay() = (far.waits && !prefs.askedToStay).also { if (it) prefs.askedToStay = true }

    /** What didn't get to someone goes once more. */
    fun again(id: Int) {
        far[id]?.again()
        finish()
    }

    /** Takes back what's waiting for someone. */
    fun takeBack(id: Int) = far[id]?.cancel()

    /** What the person says to files from far away. */
    fun answer(yes: Boolean) {
        val (who, guest) = _state.value.guest ?: return
        _state.update {
            val rest = it.guests - who.id
            if (yes) it.tidied().copy(guests = rest, via = who.id, peer = guest.stage, peerImages = guest.images, notice = null) else it.copy(guests = rest)
        }
        far[who.id]?.link?.session?.answer(yes)
        // Gone at the very last moment.
        if (yes && _state.value.progress == null) _state.update { it.copy(peer = null, peerImages = emptyMap()) }
    }

    fun cancel() {
        stopped = true
        link.session?.cancel()
        crowd.cancel()
        hub.cancel()
        far.everyone.forEach { if (it.link.busy) it.link.session?.cancel() }
    }

    // --- Far away --------------------------------------------------------------------------

    /** Turns someone on or off. It takes both to do that before anything happens. */
    fun setFar(peer: String, on: Boolean) {
        prefs.far = if (on) prefs.far + peer else prefs.far - peer
        reach()
        keepConnected()
    }

    /** Whether files from this device are saved without asking. */
    fun setNoAsk(peer: String, on: Boolean) {
        prefs.noAsk = if (on) prefs.noAsk + peer else prefs.noAsk - peer
        reach()
    }

    /** Whether files go straight to this device, where that's possible. It has to be turned on there too. */
    fun setStraight(peer: String, on: Boolean) {
        prefs.straight = if (on) prefs.straight + peer else prefs.straight - peer
        reach()
        far.person(peer)?.link?.tellStraight()
    }

    fun setFarMobile(on: Boolean) {
        prefs.farMobile = on
        _state.update { it.copy(farMobile = on) }
        reach()
    }

    fun setFarAlways(on: Boolean) {
        prefs.farAlways = on
        _state.update { it.copy(farAlways = on) }
        keepConnected()
    }

    // To pair with someone who can't come here: see [Meeting].
    fun meet() {
        if (busy) return
        stopPairingPc()
        _state.update { it.tidied() }
        meeting.start()
    }
    fun enter(code: String) = meeting.enter(code)
    fun stopMeeting() = meeting.stop()

    private fun onMeet(m: Meet?) {
        val before = _state.value.meet
        _state.update { it.copy(meet = m) }
        if ((m?.over == false) != (before?.over == false)) {
            reach()
            keepConnected()
        }
        if (m?.link is LinkState.Code && before?.link !is LinkState.Code) {
            haptics.land()
            if (!visible) LinkService.tell(app, "Someone is there", "Check the number to pair.", asks = true)
        }
    }

    /** Opens or closes the way to people far away, depending on who is turned on and what network there is. */
    private fun reach() {
        val everyone = both.everyone
        val on = prefs.far.filter { it in everyone }
        // Whoever is turned off or forgotten has to be asked about again.
        val noAsk = prefs.noAsk.let { all -> all.filterTo(HashSet()) { it in on }.also { if (it != all) prefs.noAsk = it } }
        val goes = prefs.straight.let { all -> all.filterTo(HashSet()) { it in on }.also { if (it != all) prefs.straight = it } }
        far.set(on)
        _state.update { s ->
            s.copy(people = everyone.map { peer ->
                val before = s.people.firstOrNull { it.peer == peer }
                val id = far.person(peer)?.id ?: 0
                (before?.takeIf { it.id == id } ?: Person(peer, "", id, far.person(peer)?.state ?: LinkState.Off, computer = pcs.secret(peer) != null)).copy(name = both.name(peer) ?: "Other phone", noAsk = peer in noAsk, mayStraight = peer in goes, mayPick = prefs.mayPick(peer), mayGet = prefs.mayGet(peer))
            }.sortedBy { it.name }, guests = s.guests.filterKeys { far[it] != null }, spots = everyone.associateWith(prefs::spotsOf).filterValues { it.isNotEmpty() }, went = everyone.associateWith(prefs::wentOf))
        }
        // Whatever is waiting for someone goes, even if Filex is closed.
        val waits = far.waits
        // Pairing takes next to no data, and the person has just asked for it.
        val meets = _state.value.meet?.over == false
        val wanted = meets || on.isNotEmpty() && (around || prefs.farAlways || waits)
        if (wanted) watchNetwork() else {
            watching?.let { runCatching { network.unregisterNetworkCallback(it) } }
            watching = null
            online = null
        }
        val open = wanted && online?.let { meets || it.second || prefs.farMobile } == true
        if (open) far.open() else far.close()
        _state.update { it.copy(farPaused = wanted && !open) }
    }

    /** Nothing is waiting any more. Unless there's another reason to stay online, that was it. */
    private fun windDown() {
        leaving?.cancel()
        leaving = scope.launch {
            do delay(5_000) while (busy)
            if (!around) reach()
        }
    }

    private fun watchNetwork() {
        if (watching != null) return
        val watch = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) {
                val now = n to c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                val before = online
                if (before == now) return
                online = now
                val was = far.open
                reach()
                if (was && before != null && before.first != n) far.moved()
            }

            override fun onLost(n: Network) {
                online = null
                reach()
            }
        }
        watching = watch
        runCatching { network.registerDefaultNetworkCallback(watch, handler) }.onFailure { watching = null }
    }

    /** Puts away what the last transfer left on the screen. */
    fun finish() {
        tidy?.cancel()
        _state.update { it.tidied() }
        goOn()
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
        // To be able to open them later. Unless it's kept for something else already.
        if (app.contentResolver.persistedUriPermissions.none { it.uri == folder } && runCatching { app.contentResolver.takePersistableUriPermission(folder, BOTH) }.isSuccess) prefs.movedTo += folder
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
            recents.moved(files.zip(now).associate { (from, to) -> from.uri.toString() to to.kept() })
            showRecent()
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
        // Without this, Android would forget about it as soon as Filex closes.
        if (folder != null && runCatching { app.contentResolver.takePersistableUriPermission(folder, BOTH) }.isFailure) {
            notice("Android doesn't let Filex keep using that folder. Try another one.")
            return false
        }
        val before = prefs.place(kind)
        prefs.setPlace(kind, folder)
        before?.let(::letGo)
        _state.update { it.copy(places = places()) }
        return true
    }

    /** Android only keeps so many of these, so whatever isn't used any more goes. */
    private fun letGo(folder: Uri) {
        if (prefs.uses(folder) || folder in prefs.movedTo) return
        // Something that's in the list of recent files can still be opened.
        if (folder in recentTrees()) prefs.movedTo += folder
        else runCatching { app.contentResolver.releasePersistableUriPermission(folder, BOTH) }
    }

    /** Adds a folder that others can pick for what they send here. */
    fun addOwn(folder: Uri) {
        if (prefs.own.any { it.folder == folder }) return
        if (prefs.own.size >= Own.MOST) return notice("That's as many folders as there can be")
        if (runCatching { app.contentResolver.takePersistableUriPermission(folder, BOTH) }.isFailure) return notice("Android doesn't let Filex keep using that folder. Try another one.")
        setOwn(prefs.own + Own.of(folder))
    }

    fun renameOwn(id: String, name: String) {
        val new = Own.name(name)
        if (new.isNotEmpty()) setOwn(prefs.own.map { if (it.spot.id == id) it.copy(spot = it.spot.copy(name = new)) else it })
    }

    fun setOwnTwice(id: String, twice: Twice) = setOwn(prefs.own.map { if (it.spot.id == id) it.copy(twice = twice) else it })

    /** Only takes it off the list. What's in there stays. */
    fun removeOwn(id: String) {
        val gone = prefs.own.firstOrNull { it.spot.id == id } ?: return
        setOwn(prefs.own - gone)
        letGo(gone.folder)
    }

    private fun setOwn(own: List<Own>) {
        if (own == prefs.own) return
        prefs.own = own
        _state.update { it.copy(own = own) }
        tellSpots()
    }

    /** Whether a device may pick one of those. */
    fun setMayPick(peer: String, may: Boolean) {
        prefs.setMayPick(peer, may)
        reach()
        tellSpots()
    }

    private fun tellSpots() {
        link.tellSpots()
        hub.tellSpots()
        far.tellSpots()
    }

    // --- Getting files from other devices, and letting them ---------------------------------

    /** Tests have some of their own. */
    @Volatile internal var shelves: Shelves = OpenFolders(prefs, app.contentResolver, storage::describe)
    private val finder: Finder by lazy {
        Finder(
            Executors.newSingleThreadExecutor(), { handler.post(it) }, { ms, f -> handler.postDelayed(f, ms) },
            object : Shelves {
                override fun shared(peer: String) = shelves.shared(peer)
                override fun list(id: String, path: List<String>) = shelves.list(id, path)
                override fun collect(id: String, path: List<String>, names: Set<String>) = shelves.collect(id, path, names)
            }, { both.name(it) ?: "Other device" }, ::give,
            onOffers = { all -> _state.update { it.copy(offers = all) } }, onBrowse = { b -> _state.update { it.copy(browse = b) } },
            mine = { prefs.own.takeIf { it.isNotEmpty() }?.let { all -> listOf(Spot("", SORTED)) + all.map { it.spot } }.orEmpty() to prefs.into },
        )
    }

    private fun give(peer: String, parcel: String, files: List<OutFile>) {
        if (_state.value.near(peer) == null) {
            val kinds = Chosen.of(files)
            far.person(peer)?.send(Parcel(files, Stage(files.size, kinds.bytes, kinds.bundles.take(Link.MAX_ITEMS).map { it.item }, prefs.look.colors.map { it.toArgb() }), id = parcel))
            return
        }
        // They go to the usual folder over there, whatever was picked for other files the last time.
        _state.update { it.copy(queue = it.queue + Queued(++lastQueued, peer, both.name(peer) ?: "Other device", files, files.associate { f -> f.ref to f.place })) }
        keepConnected()
        goOn()
    }

    /** Where files that this phone asks for go, unless the person says otherwise right then. */
    fun setInto(spot: String) {
        prefs.into = spot
        _state.update { it.copy(into = spot) }
    }

    // --- Watched folders ---------------------------------------------------------------------

    private val watcher: Watcher by lazy {
        Watcher(
            File(app.filesDir, "watched"), Executors.newSingleThreadScheduledExecutor(), { handler.post(it) }, object : Grounds {
                override fun look(folder: String) = grounds.look(folder)
            }, ::takesWatched, ::giveWatched,
            { all -> _state.update { it.copy(watched = all) } }, roundMs = watchMs, pollMs = 10 * watchMs,
        )
    }
    internal fun adopt(w: Watch) = setWatches(prefs.watches + w)
    /** Tests don't have that much time, and folders of their own. */
    internal var watchMs = 30_000L
    @Volatile internal var grounds: Grounds = PhoneGrounds(app.contentResolver)

    private fun takesWatched(w: Watch): Boolean {
        val s = _state.value
        if (w.spot.isNotEmpty() && s.spots[w.peer].orEmpty().none { it.id == w.spot }) return false
        if (busy || s.gathering || s.queue.any { it.peer == w.peer }) return false
        return s.near(w.peer) != null || w.far && far.person(w.peer)?.run { idle && state is LinkState.Ready } == true
    }

    private fun giveWatched(w: Watch, files: List<OutFile>, over: (List<OutFile>) -> Unit): Boolean {
        if (_state.value.near(w.peer) == null) {
            val kinds = Chosen.of(files)
            far.person(w.peer)?.send(Parcel(files, Stage(files.size, kinds.bytes, kinds.bundles.take(Link.MAX_ITEMS).map { it.item }, prefs.look.colors.map { it.toArgb() }), over = over)) ?: return false
            return true
        }
        val id = ++lastQueued
        overs[id] = over
        _state.update { it.copy(queue = it.queue + Queued(id, w.peer, both.name(w.peer) ?: "Other device", files, files.associate { f -> f.ref to f.place })) }
        goOn()
        return true
    }

    val watch = WatchActions(
        set = { w -> setWatches(prefs.watches.map { if (it.id == w.id) w else it }) },
        stop = { id ->
            val gone = prefs.watches.firstOrNull { it.id == id }
            setWatches(prefs.watches.filter { it.id != id })
            gone?.let { letGo(Uri.parse(it.folder)) }
        },
        everything = { watcher.everything(it) },
    )

    fun watch(folder: Uri) {
        val all = prefs.watches
        if (all.size >= Watch.MOST) return
        if (all.any { Uri.parse(it.folder) == folder }) return notice("That one is watched already")
        if (runCatching { app.contentResolver.takePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isFailure) return notice("Android doesn't let Filex keep using that folder. Try another one.")
        val own = Own.of(folder)
        // With only one device, there's nothing to choose.
        setWatches(all + Watch(own.spot.id, own.spot.name.ifEmpty { "Folder" }, folder.toString(), _state.value.people.singleOrNull()?.peer.orEmpty()))
    }

    /** What's watched for [peers] stays watched, but goes to nobody. */
    private fun nobody(peers: Collection<String>) {
        if (prefs.watches.any { it.peer in peers }) setWatches(prefs.watches.map { if (it.peer in peers) it.copy(peer = "", spot = "", far = false) else it })
    }

    private fun setWatches(all: List<Watch>) {
        prefs.watches = all
        _state.update { it.copy(watches = all) }
        watcher.set(all)
    }

    val get = GetActions(
        open = { finder.open(it) }, into = { finder.into(it) }, enter = { finder.into(it) }, back = { if (!finder.back()) finder.close() }, pick = { finder.pick(it) },
        get = {
            val name = _state.value.browse?.name
            finder.get { n -> if (_state.value.progress == null) notice("${files(n)} from $name on the way") }
        },
        again = { finder.again() }, close = { finder.close() }, put = { files, spot -> finder.put(files, spot) },
        unshare = { id ->
            val gone = prefs.shared.firstOrNull { it.first.id == id }
            setShared(prefs.shared.filter { it.first.id != id })
            gone?.let { letGo(it.second) }
        },
        setMayGet = { peer, may ->
            prefs.setMayGet(peer, may)
            reach()
            finder.tell()
        },
    )

    /** Lets others get files from [folder], as soon as the person says who. */
    fun share(folder: Uri) {
        if (prefs.shared.any { it.second == folder }) return
        if (prefs.shared.size >= Own.MOST) return notice("That's as many folders as there can be")
        if (runCatching { app.contentResolver.takePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isFailure) return notice("Android doesn't let Filex keep using that folder. Try another one.")
        val own = Own.of(folder)
        setShared(prefs.shared + (Shared(own.spot.id, own.spot.name.ifEmpty { "Folder" }) to folder))
    }

    private fun setShared(all: List<Pair<Shared, Uri>>) {
        prefs.shared = all
        _state.update { it.copy(shared = sharedNames()) }
        finder.tell()
    }

    private fun sharedNames() = prefs.shared.map { (s, f) -> s to TreeDocs.label(f) }

    // --- A page for someone without Filex ---------------------------------------------------

    private var handout: Handout? = null
    private var handing: Job? = null
    private var way = 0

    /** Puts the chosen files on a page nearby. With [other], on the other network that this phone is on. */
    fun hand(other: Boolean = false) {
        val files = _state.value.files
        if (files.isEmpty()) return
        way = if (other) way + 1 else 0
        handing?.cancel()
        handout?.close()
        handout = null
        handing = scope.launch {
            val all = withContext(Dispatchers.IO) { Handout.addresses() }
            val at = all.getOrNull(way % all.size.coerceAtLeast(1))
            var usedAt = SystemClock.elapsedRealtime()
            val page = at?.let { a ->
                withContext(Dispatchers.IO) {
                    runCatching {
                        Handout(files, prefs.myName.ifEmpty { android.os.Build.MODEL }, a, storage::open) { t ->
                            handler.post { usedAt = SystemClock.elapsedRealtime(); _state.update { it.copy(hand = it.hand?.copy(taken = t)) } }
                        }
                    }.getOrNull()
                }
            }
            if (!isActive) return@launch page?.close() ?: Unit
            handout = page
            _state.update { it.copy(hand = Handing(page?.url, files.size, others = all.size > 1)) }
            keepConnected()
            // Gone with the network that it was on, or when it's been forgotten about.
            while (page != null) {
                delay(5_000)
                val there = withContext(Dispatchers.IO) { at in Handout.addresses() }
                if (!there) { handler.post { if (_state.value.hand != null) hand() }; break }
                if (!visible && _state.value.hand?.taken?.busy != true && SystemClock.elapsedRealtime() - usedAt > 600_000) { handler.post(::unhand); break }
            }
        }
    }

    fun unhand() {
        handing?.cancel()
        handout?.close()
        handout = null
        if (_state.value.hand == null) return
        _state.update { it.copy(hand = null) }
        keepConnected()
    }

    private fun places() = Kind.entries.mapNotNull { k -> prefs.place(k)?.let { k to TreeDocs.label(it) } }.toMap()

    fun answerCode(same: Boolean) {
        val asking = _state.value.pcs.firstOrNull { it.link is LinkState.Code }
        if (asking == null) _state.value.newFriend?.let { return crowd.answerCode(it.id, same) }
        if (asking == null && _state.value.link !is LinkState.Code && _state.value.meet != null) return meeting.answer(same)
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

    /** Forgets one device, which can't connect after that. */
    fun forget(peer: String) {
        val pc = pcs.secret(peer) != null
        introducer.forget(peer)
        prefs.far = prefs.far - peer
        (if (pc) pcs else prefs).forget(peer)
        (listOf(link) + hub.ready.map { it.link }).filter { it.peerId == peer }.forEach(Link::disconnect)
        setFront(prefs.front.without(listOf(peer)))
        _state.update { s -> s.copy(queue = s.queue.filter { it.peer != peer }, hasPc = pcs.hasPeers, offers = s.offers - peer) }
        nobody(listOf(peer))
        if (pc && !pcs.hasPeers) hub.stop()
        reach()
        keepConnected()
        if (!pc && !prefs.hasPeers) pairNew()
    }

    fun setFront(front: Front) {
        prefs.front = front
        _state.update { it.copy(front = front) }
    }

    fun forgetPcs() {
        prefs.far = prefs.far - pcs.everyone.toSet()
        pcs.everyone.forEach(introducer::forget)
        setFront(prefs.front.without(pcs.everyone))
        nobody(pcs.everyone)
        pcs.forgetAll()
        hub.stop()
        reach()
        _state.update { it.copy(hasPc = false, pairingPc = false, pcs = emptyList()) }
        keepConnected()
    }

    // --- What gets copied ------------------------------------------------------------------

    /** Puts [text] on the clipboard of every computer. Needs a tap: Android lets no app do it alone. */
fun sendClip(text: String, quiet: Boolean = false) {
        if (text.isBlank()) return if (quiet) Unit else say("There's nothing to send")
        if (text.length > 300_000) return if (quiet) Unit else say("That's too long to send as text")
        pass(quiet) { hub.clip(text) }
    }

    /** [go] gives the names of whoever got it. */
    private fun pass(quiet: Boolean, go: () -> List<String>) {
        val names = go()
        if (names.isNotEmpty()) return say("Copied to ${names.list()}")
        if (!pcs.hasPeers) return if (quiet) Unit else say("Pair a computer in Filex first")
        // Filex may have been closed, so give the computers a moment to find it.
        clipWaiting = go
        hub.start()
        if (!visible) hub.rest(false)
        scope.launch {
            delay(9_000)
            if (clipWaiting === go) {
                clipWaiting = null
                if (!quiet) say("No computer is connected right now")
            }
            delay(3_000)
            if (!visible && !busy) if (prefs.background) hub.rest(true) else hub.stop()
        }
    }

    /** Sends whatever is on the clipboard. Only while something of Filex is on the screen, because Android shows it to nobody else. */
    fun sendClipboard(quiet: Boolean = false) {
        val board = app.getSystemService(ClipboardManager::class.java)
        prefs.clipAt = board.primaryClipDescription?.timestamp ?: 0
        val clip = board.primaryClip
        val items = List(clip?.itemCount ?: 0) { clip!!.getItemAt(it) }
        val text = items.firstNotNullOfOrNull { it.text?.toString()?.takeIf(String::isNotBlank) }
        val uris = items.mapNotNull { it.uri }
        if (text != null || uris.isEmpty()) return sendClip(text.orEmpty(), quiet)
        scope.launch {
            // Read right away, because the permission for it ends with the next thing that's copied.
            val goods = withContext(Dispatchers.IO) { runCatching { storage.goods(uris) }.getOrNull() } ?: return@launch if (quiet) Unit else say("That's too much to send like this")
            pass(quiet) {
                val to = hub.ready.filter { it.link.peerId != null }
                carrier.send(goods, to.map { it.link })
                to.mapNotNull { (it.state as? LinkState.Ready)?.name }
            }
        }
    }

    /** Filex is on the screen. What was copied since the last time goes to the computers, if the person wants that. */
    fun onFocus() {
        val about = app.getSystemService(ClipboardManager::class.java).primaryClipDescription
        // Nothing that's marked as private, like a password.
        val open = about != null && about.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) != true
        _state.update { it.copy(pastes = open) }
        if (!open || !prefs.sendsClips || !pcs.hasPeers || about.timestamp <= prefs.clipAt || about.label == FROM_PC) return
        sendClipboard(quiet = true)
    }

    private fun twice() = Kind.entries.associateWith(prefs::twice)

    fun setTwice(kind: Kind, twice: Twice) {
        prefs.setTwice(kind, twice)
        _state.update { it.copy(twice = twice()) }
        tellSpots()
    }

    fun setSendsClips(sends: Boolean) {
        prefs.sendsClips = sends
        // Not what was there before.
        prefs.clipAt = app.getSystemService(ClipboardManager::class.java).primaryClipDescription?.timestamp ?: 0
        _state.update { it.copy(sendsClips = sends) }
    }

    private val carrier: Carrier by lazy {
        Carrier(
            File(app.cacheDir, "clip"), Executors.newSingleThreadExecutor(), { handler.post(it) },
            takes = { link -> prefs.takesClips && hub.ready.any { it.link === link } }, room = { app.cacheDir.usableSpace - 500_000_000 },
        ) { link, picture, files, _ -> onGoods(link, picture, files) }.also { it.start() }
    }

    /** A picture goes on the clipboard here. Hardly any app takes files from there, so those are saved. */
    private fun onGoods(link: Link, picture: Boolean, files: List<File>) {
        if (picture) {
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", files[0])
            return app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newUri(app.contentResolver, FROM_PC, uri))
        }
        val name = link.peerId?.let(both::name) ?: "your computer"
        val over = CLIP + link.peerId
        val root = files[0].let { f -> generateSequence(f.parentFile) { it.parentFile }.first { it.parentFile == File(app.cacheDir, "clip") } }
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                val disk = storage.inboxFor(over).apply { begins("") }
                files.count { f ->
                    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"
                    disk.save(f, Msg.Meta(0, f.name, mime, f.length(), f.parentFile!!.relativeTo(root).invariantSeparatorsPath))
                }
            }
            root.deleteRecursively()
            keep(over)
            say(if (saved == files.size) "${files(saved)} from $name saved" else "${files(files.size - saved)} from $name couldn't be saved")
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
        prefs.far = prefs.far - prefs.everyone.toSet()
        prefs.everyone.forEach(introducer::forget)
        setFront(prefs.front.without(prefs.everyone))
        nobody(prefs.everyone)
        prefs.forgetAll()
        reach()
        keepConnected()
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
            updates.onLink(id, if (pc) hub[id] else link, state)
            finder.onLink(if (pc) hub[id] else link, state)
            if (state is LinkState.Ready && prefs.watches.isNotEmpty()) watcher.hurry()
            introducer.onLink(id, if (pc) hub[id] else link, state)
            if (pc && state !is LinkState.Ready) hub[id]?.let(carrier::gone)
            val gone = mine && _state.value.armed && state !is LinkState.Ready
            if (gone) tidy?.cancel()
            _state.update {
                val s = if (gone) it.copy(armed = false) else it
                if (pc) {
                    val others = s.pcs.filter { p -> p.id != id }
                    val there = state is LinkState.Ready || state is LinkState.Code || state is LinkState.Outdated
                    s.copy(
                        pcs = if (there) (others + Computer(id, state, hub[id]?.peerId)).sortedBy(Computer::name) else others,
                        hasPc = pcs.hasPeers, pairingPc = s.pairingPc && hub.pairing,
                    )
                } else {
                    s.copy(link = state, pairing = link.pairing, nearby = link.peerId.takeIf { state is LinkState.Ready })
                }
            }
            // Somebody new, or with a new name.
            if (state is LinkState.Ready) reach()
            if (state is LinkState.Ready) handler.post(::goOn)
            if (!pc) return
            keepConnected()
            // Its connection is still settling in, so let that finish first.
            if (state is LinkState.Ready) handler.post {
                val go = clipWaiting ?: return@post
                clipWaiting = null
                pass(quiet = true, go)
            }
        }

        override fun onPeerUpdate(data: ByteArray) { (if (pc) hub[id] else link)?.let { updates.onMessage(it, data) } }
        override fun onPeerHello(data: ByteArray) { (if (pc) hub[id] else link)?.let { introducer.onMessage(it, data) } }
        override fun onPeerFinds(data: ByteArray) { (if (pc) hub[id] else link)?.let { finder.onMessage(it, data) } }
        override fun onPeerGoods(data: ByteArray) { if (pc) hub[id]?.let { carrier.onMessage(it, data) } }

        override fun onPeerSpots(spots: List<Spot>) {
            onSpots(if (pc) hub[id]?.peerId else link.peerId, spots)
        }

        override fun onPeerClip(text: String) {
            if (!pc || !prefs.takesClips) return
            app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(FROM_PC, text))
        }

        override fun onBump() {
            if (!pc) this@Engine.onBump()
        }

        override fun onPeerStage(stage: Stage?) {
            if (stage != null) {
                // One thing at a time on the screen.
                if (busy || _state.value.armed || _state.value.gathering) return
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
            if (id != PHONE) radio.hush(hub.busy)
            if (progress.finished && !progress.sending) keep(if (pc) "pc$id" else "")
            if (!mine) {
                if (progress.finished) return gone(progress)
                _state.update { it.copy(via = id, peer = null, peerImages = emptyMap()) }
            }
            this@Engine.onProgress(progress)
        }
    }

    /** The same from someone far away. */
    private inner class Away(private val id: Int) : FarEvents {
        override fun onPeerSpots(spots: List<Spot>) = onSpots(far[id]?.peer, spots)
        override fun onPeerUpdate(data: ByteArray) { far[id]?.link?.let { updates.onMessage(it, data) } }
        override fun onPeerFinds(data: ByteArray) { far[id]?.link?.let { finder.onMessage(it, data) } }
        override fun onPeerHello(data: ByteArray) { far[id]?.link?.let { introducer.onMessage(it, data) } }

        private val mine get() = _state.value.via == id
        private val getting get() = mine && _state.value.progress?.let { !it.sending && !it.finished } == true

        private fun person(change: (Person) -> Person) = _state.update { s -> s.copy(people = s.people.map { if (it.id == id) change(it) else it }) }
        private fun guest(change: (Guest) -> Guest) = _state.update { it.copy(guests = it.guests + (id to change(it.guests[id] ?: Guest()))) }

        override fun onLink(state: LinkState) {
            person { it.copy(link = state, name = both.name(it.peer) ?: it.name) }
            updates.onLink(id, far[id]?.link, state)
            finder.onLink(far[id]?.link, state)
            if (state is LinkState.Ready && prefs.watches.isNotEmpty()) watcher.hurry()
            introducer.onLink(id, far[id]?.link, state)
            keepConnected()
        }

        override fun onStraight(on: Boolean) = person { it.copy(straight = on) }

        override fun onWaiting(parcels: List<Parcel>) {
            person { p -> p.copy(waiting = parcels.sumOf { it.files.size }, asked = parcels.firstOrNull()?.arrived == true, stuck = parcels.firstOrNull()?.stuck) }
            if (parcels.any { it.loose } && visible) notice("There's no room to keep these, so leave Filex open")
            keepConnected()
            if (!far.waits) windDown()
        }

        override fun onRefused(parcel: Parcel) {
            val name = _state.value.people.firstOrNull { it.id == id }?.name ?: return
            notice("$name said no to ${files(parcel.files.size)}")
            if (!visible) LinkService.tell(app, "$name said no", files(parcel.files.size))
        }

        override fun onAsked(ask: Ask?) {
            if (ask == null) return _state.update { it.copy(guests = it.guests - id) }
            guest { it.copy(ask = ask) }
            if (visible) return haptics.land()
            // The notification is there already, or they've seen it.
            if (ask.again) return
            val name = _state.value.people.firstOrNull { it.id == id }?.name ?: return
            LinkService.tell(app, "$name has ${files(ask.count)} for you", "Open Filex to take a look.", asks = true)
        }

        override fun onPeerStage(stage: Stage?) {
            if (stage == null) {
                if (_state.value.guests[id]?.ask == null) _state.update { it.copy(guests = it.guests - id) }
            } else if (getting) {
                _state.update { it.copy(peer = stage, peerImages = emptyMap()) }
            } else {
                guest { it.copy(stage = stage, images = emptyMap()) }
            }
        }

        override fun onPeerPreview(index: Int, image: ByteArray) {
            if (getting) return showPreview(index, image)
            picture(index, image) { p -> if (id in _state.value.guests) guest { it.copy(images = it.images + (index to p)) } else if (mine) _state.update { it.copy(peerImages = it.peerImages + (index to p)) } }
        }

        override fun onProgress(progress: Progress) {
            if (progress.finished && !progress.sending) far[id]?.peer?.let(::keep)
            if (!mine) {
                if (progress.finished) return gone(progress)
                _state.update { it.copy(via = id, peer = null, peerImages = emptyMap()) }
            }
            if (!progress.sending || progress.outcome != Outcome.LOST) return this@Engine.onProgress(progress)
            // Nothing for the person to do about it. It goes on by itself.
            LinkService.note.value = null
            _state.update { it.copy(progress = null, notice = "The connection dropped. The rest goes when it's back.") }
            handler.post(::showAside)
        }

        override fun onUnsent(unsent: List<OutFile>) = Unit
        override fun onBump() = Unit
        override fun onPeerDrag(position: Float) = Unit
    }

    private fun showPreview(index: Int, image: ByteArray) {
        if (_state.value.peer == null) return
        picture(index, image) { p -> _state.update { if (it.peer == null) it else it.copy(peerImages = it.peerImages + (index to p)) } }
    }

    private fun picture(index: Int, image: ByteArray, show: (ImageBitmap) -> Unit) {
        if (index !in 0 until Link.MAX_ITEMS) return
        scope.launch {
            val picture: ImageBitmap = withContext(Dispatchers.Default) {
                val shape = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(image, 0, image.size, shape)
                if (shape.outWidth !in 1..1024 || shape.outHeight !in 1..1024) null
                else BitmapFactory.decodeByteArray(image, 0, image.size)?.asImageBitmap()
            } ?: return@launch
            show(picture)
        }
    }

    private fun onUnsent(unsent: List<OutFile>) = _state.update { s ->
        // What didn't arrive stays chosen, so that another bump sends only that.
        val gone = batch.toHashSet()
        val files = unsent + s.files.filter { it !in gone }
        val kept = files.mapTo(HashSet(), OutFile::ref)
        s.copy(files = files, images = s.images.filterKeys { it in kept }, put = s.put.filterKeys { it in kept }, settled = s.settled && files.isNotEmpty())
    }

    private val pace = ArrayDeque<Pair<Long, Long>>()
    private var shownAt = 0L
    /** The other way, while both send at once. Its turn on the screen comes when the first one is over. */
    private var aside: Progress? = null
    private var getting = false

    private fun onProgress(progress: Progress) {
        if (!progress.sending) {
            if (!getting) {
                storage.lookAgain()
                if (!progress.again) _state.update { it.copy(received = emptyList()) }
            }
            getting = !progress.finished
        }
        show(progress)
    }

    private fun showAside() {
        val next = aside ?: return
        aside = null
        show(next)
    }

    /** The end of something that has already left the screen. */
    private fun gone(progress: Progress) {
        if (!progress.sending) getting = false
    }

    private fun show(progress: Progress) {
        val before = _state.value.progress
        if (before?.finished == false && before.sending != progress.sending) {
            aside = progress
            return
        }
        // This is newer than what was put aside.
        if (aside?.sending == progress.sending) aside = null
        val now = SystemClock.elapsedRealtime()
        val starting = before == null || before.finished
        if (starting) {
            pace.clear()
            slow.start()
            shownAt = 0
            stopped = false
            tidy?.cancel()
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
        val via = _state.value.via
        val why = if (via < 0) null else if (shownAt == now) slow.why(speed, now, home = via != PHONE) else _state.value.slow
        _state.update {
            it.copy(
                slow = if (progress.finished) null else why,
                progress = progress, speed = if (starting) 0 else speed, notice = null,
                armed = it.armed && progress.sending && !progress.finished,
                moved = if (starting) null else it.moved,
            )
        }
        if (progress.finished) ended(progress) else showOutside(progress)
    }

    private fun ended(p: Progress) {
        LinkService.note.value = null
        val good = p.outcome == Outcome.DONE && p.failedFiles == 0
        if (good) haptics.done() else haptics.trouble()
        // Someone far away may have said yes in the meantime.
        handler.post {
            afterThat(p)
            far.go()
        }
        if (!visible) _state.value.words().let { (title, detail) -> LinkService.tell(app, title, detail) }
        if (_state.value.scene != Scene.TROUBLE || aside?.finished == false) handler.post(::showAside)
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
        /** Filex on the screen, for as long as it's there. */
        var screen: WeakReference<Context>? = null

        /** The other phone, among the numbers that computers have. */
        const val PHONE = 0
        /** Where files from a computer's clipboard come in, and what's on the clipboard here from there. */
        private const val CLIP = "clip-"
        private const val FROM_PC = "From your computer"
        private const val BOTH = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        /** Well below the top edge of the other screen, which is out of sight on this one. */
        private const val FAR = 1000f
    }
}

/** For the shorter way to devices that are far away. Android knows where the router is. */
private fun router(app: Application) = Router(gateway = {
    val network = app.getSystemService(ConnectivityManager::class.java)
    network.getLinkProperties(network.activeNetwork)?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway
})

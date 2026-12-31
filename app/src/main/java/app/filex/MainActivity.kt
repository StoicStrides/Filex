package app.filex

import android.Manifest
import android.annotation.SuppressLint
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import android.service.quicksettings.TileService
import android.view.WindowManager
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.IntentCompat
import androidx.core.os.BundleCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.filex.core.Kept
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val vm get() = (application as FilexApp).engine

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (NEEDED.all { r[it] ?: (checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED) }) {
            vm.onVisible(true)
        } else if (NEEDED.none(::shouldShowRequestPermissionRationale)) {
            // Android won't ask again, so the only way left is the settings page.
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }
    private val askToNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    // Not Android's own photo picker: that one takes the place out of photos, and their names.
    private val askForPhotos = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (sees() != Sees.NOTHING) vm.openGallery() else pickMedia.launch(arrayOf("image/*", "video/*"))
    }
    private val pickMedia: ActivityResultLauncher<Array<String>> = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), ::add)
    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), ::add)

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::addFolder) }
    private val pickMove = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::move) }
    private var placeFor = Kind.MUSIC
    private val pickPlace = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let { folder -> vm.setPlace(placeFor, folder) } }

    private val pickShared = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::share) }
    private val pickWatch = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::watch) }
    private val pickOwn = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::addOwn) }

    private fun add(uris: List<Uri>) = vm.add(uris)

    /** Android takes the place out of photos that are shared, unless it may be read. What was shared waits for the answer. */
    private var shared = emptyList<Uri>()
    /** Who was picked in the share menu, if anyone. */
    private var sharedTo: String? = null
    private val askForPlaces = registerForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        // Android says no by itself when it's asking something else already. That can be asked again another time.
        if (yes || shouldShowRequestPermissionRationale(PLACES)) vm.askedForPlaces = true
        vm.add(shared, sharedTo)
        shared = emptyList()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shared = savedInstanceState?.let { BundleCompat.getParcelableArrayList(it, "shared", Uri::class.java) }.orEmpty()
        placeFor = Kind.entries.getOrElse(savedInstanceState?.getInt("placeFor") ?: 0) { Kind.MUSIC }
        enableEdgeToEdge()
        // A sleeping screen would cut the connection.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            val state by vm.state.collectAsStateWithLifecycle()
            val dark = when (state.look.mode) {
                Mode.AUTO -> isSystemInDarkTheme()
                Mode.LIGHT -> false
                Mode.DARK -> true
            }
            // Files that go at once don't need this.
            val waiting = state.people.any { it.waiting > 0 }
            LaunchedEffect(waiting) {
                if (!waiting) return@LaunchedEffect
                delay(3_000)
                if (vm.asksToStay()) stayAwake()
            }
            LaunchedEffect(dark) {
                val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(bars, bars)
            }
            FilexScreen(
                state,
                Actions(
                    allow = { askPermissions.launch(NEEDED + Manifest.permission.POST_NOTIFICATIONS) },
                    pickMedia = { if (sees() == Sees.NOTHING) askForPhotos.launch(PHOTOS) else vm.openGallery() },
                    morePhotos = { askForPhotos.launch(PHOTOS) },
                    closeGallery = vm::closeGallery,
                    addShots = vm::addShots,
                    thumbs = vm.thumbs,
                    paste = vm::paste,
                    copyText = vm::copyText,
                    pickFiles = { pickFiles.launch(arrayOf("*/*")) },
                    pickFolder = { pickFolder.launch(null) },
                    move = { pickMove.launch(TreeDocs.start((vm.state.value.received.firstOrNull()?.kind ?: Kind.FILES).start)) },
                    alwaysThere = vm::alwaysThere,
                    pickPlace = { kind ->
                        placeFor = kind
                        pickPlace.launch(TreeDocs.start(kind.start))
                    },
                    addOwn = { pickOwn.launch(null) }, renameOwn = vm::renameOwn, setOwnTwice = vm::setOwnTwice, removeOwn = vm::removeOwn, setMayPick = vm::setMayPick,
                    get = GetActions(vm.get.open, vm.get.into, vm.get.enter, vm.get.back, vm.get.pick, vm.get.get, vm.get.again, vm.get.put, vm.get.close, { pickShared.launch(null) }, vm.get.unshare, vm.get.setMayGet),
                    watch = WatchActions({ pickWatch.launch(null) }, vm.watch.set, vm.watch.stop, vm.watch.everything), setInto = vm::setInto,
                    hand = vm::hand, unhand = vm::unhand, setFront = vm::setFront, forget = vm::forget,
                    resetPlace = { vm.setPlace(it, null) },
                    clearFiles = vm::clearFiles,
                    arm = { vm.arm() },
                    armPc = { vm.arm(it) },
                    gather = vm::gather,
                    disperse = vm::disperse,
                    tap = vm::tap,
                    shareAgain = vm::shareAgain,
                    pairPc = vm::pairPc,
                    stopPairingPc = vm::stopPairingPc,
                    meet = vm::meet,
                    enter = vm::enter,
                    stopMeeting = vm::stopMeeting,
                    copy = { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Filex", it)) },
                    forgetPcs = vm::forgetPcs,
                    disarm = vm::disarm,
                    putIn = vm::putIn,
                    update = vm::update,
                    readNews = vm::readNews,
                    passOn = vm::passOn,
                    setTwice = vm::setTwice,
                    copyTo = vm.connections::copy,
                    stopCopying = vm.connections::cancel,
                    answerHello = vm.connections::answer,
                    queue = vm.queue,
                    settle = vm::settle,
                    call = vm::call,
                    drag = vm::drag,
                    send = vm::send,
                    cancel = vm::cancel,
                    finish = vm::finish,
                    answerCode = vm::answerCode,
                    pairNew = vm::pairNew,
                    forgetAll = vm::forgetAll,
                    setThreshold = vm::setThreshold,
                    setLook = vm::setLook,
                    setBackground = { on -> vm.setBackground(on); if (on) stayAwake() },
                    answer = vm::answer,
                    takeBack = { vm.takeBack(it) },
                    again = vm::again,
                    setFar = vm::setFar,
                    setFarMobile = vm::setFarMobile,
                    setNoAsk = vm::setNoAsk,
                    setStraight = vm::setStraight,
                    setFarAlways = { on -> vm.setFarAlways(on); if (on) stayAwake() },
                    setTakesClips = vm::setTakesClips,
                    setSendsClips = vm::setSendsClips,
                    addTile = { addTile(FilexTile::class.java, "Filex", R.drawable.ic_filex) },
                    addClipTile = { addTile(ClipTile::class.java, "Send clipboard", R.drawable.ic_clip) },
                    open = ::open,
                    openRecent = ::openRecent,
                    showRecent = ::showRecent,
                    clearRecent = vm::clearRecent,
                    feel = vm.haptics,
                ),
            ) { vm.peerDrag.floatValue }
        }
        // After onStart, which would otherwise replace the message shown for unsupported content.
        if (savedInstanceState == null) window.decorView.post { takeShared(intent) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("placeFor", placeFor.ordinal)
        outState.putParcelableArrayList("shared", ArrayList(shared))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeShared(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) vm.onFocus()
    }

    override fun onStart() {
        super.onStart()
        Engine.screen = java.lang.ref.WeakReference(this)
        val allowed = NEEDED.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        vm.onVisible(allowed)
        if (allowed && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && vm.shouldAskToNotify()) {
            askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val wifi = getSystemService(WifiManager::class.java)?.isWifiEnabled == true
        // The person may have changed what Filex sees, or taken more.
        if (vm.state.value.gallery != null) vm.openGallery()
        vm.notice(if (wifi) null else "Turn on Wi-Fi for fast sending. You don't need to be connected to a network.")
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) vm.onHidden()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) vm.onClosed()
    }

    /** Files sent here from another app's share button. */
    private fun takeShared(intent: Intent) {
        val uris = when (intent.action) {
            Intent.ACTION_SEND ->
                listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        when {
            uris.isNotEmpty() -> {
                sharedTo = intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID)
                if (uris.any { it.authority == MediaStore.AUTHORITY } && checkSelfPermission(PLACES) != PackageManager.PERMISSION_GRANTED && !vm.askedForPlaces) {
                    shared += uris
                    askForPlaces.launch(PLACES)
                } else {
                    vm.add(uris, sharedTo)
                }
            }
            !text.isNullOrBlank() && vm.state.value.hasPc -> vm.sendClip(text)
            !text.isNullOrBlank() -> vm.addText(text)
            else -> vm.notice("There's nothing in there that can be sent")
        }
    }

    /** Asks Android for what it takes to stay reachable while Filex is closed. */
    private fun stayAwake() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        // Otherwise the phone would shut Filex down soon after the screen goes off.
        val power = getSystemService(PowerManager::class.java)
        if (!power.isIgnoringBatteryOptimizations(packageName)) {
            @SuppressLint("BatteryLife") // Its whole purpose is to stay reachable, and the person just asked for that.
            val ask = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", packageName, null))
            runCatching { startActivity(ask) }
        }
    }

    private fun addTile(tile: Class<out TileService>, name: String, icon: Int) {
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, tile), name, Icon.createWithResource(this, icon), mainExecutor,
        ) { result ->
            if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) vm.notice("$name is already in Quick Settings")
        }
    }

    /** Something that arrived earlier. Gives what to say when that isn't possible. */
    private fun openRecent(k: Kept): String? {
        val uri = Uri.parse(k.ref)
        if (!vm.has(uri)) return GONE
        open(Received(uri, k.name, k.mime, k.dir, k.where))
        return null
    }

    private fun showRecent(k: Kept): String? {
        val uri = Uri.parse(k.ref)
        if (!vm.has(uri)) return GONE
        val shows = vm.folderOf(uri)?.let { runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(it, DocumentsContract.Document.MIME_TYPE_DIR)) }.isSuccess } == true
        return if (shows) null else "It's in ${k.where.ifEmpty { "the Filex folder" }}"
    }

    private fun open(file: Received) {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(file.uri, typeOf(file))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        } catch (_: ActivityNotFoundException) {
            vm.notice("No app on this phone opens ${file.name}. It's saved in ${file.where.ifEmpty { "the Filex folder" }}.")
        }
    }

    /** Some apps call everything "a file", so go by the end of the name where that says more. */
    private fun typeOf(file: Received) = when {
        file.isApp -> "application/vnd.android.package-archive"
        file.mime != "application/octet-stream" -> file.mime
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.name.substringAfterLast('.', "").lowercase()) ?: file.mime
    }

    private companion object {
        const val PLACES = Manifest.permission.ACCESS_MEDIA_LOCATION

        /** Together with where they were taken, so that they can go as they are. */
        val PHOTOS = listOfNotNull(
            Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED.takeIf { Build.VERSION.SDK_INT >= 34 }, PLACES,
        ).toTypedArray()

        /** Filex also asks for notifications, but works without them. */
        val NEEDED = arrayOf(
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.NEARBY_WIFI_DEVICES,
        )
    }
}

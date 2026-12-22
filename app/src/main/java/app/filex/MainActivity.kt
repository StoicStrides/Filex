package app.filex

import android.Manifest
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val vm: FilexViewModel by viewModels()

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (NEEDED.all { r[it] ?: (checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED) }) {
            vm.onVisible(true)
        } else if (NEEDED.none(::shouldShowRequestPermissionRationale)) {
            // Android won't ask again, so the only way left is the settings page.
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }
    private val askToNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val pickMedia = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(), ::add)
    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), ::add)

    private fun add(uris: List<Uri>) = vm.add(uris)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
            LaunchedEffect(dark) {
                val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(bars, bars)
            }
            FilexScreen(
                state,
                Actions(
                    allow = { askPermissions.launch(NEEDED + Manifest.permission.POST_NOTIFICATIONS) },
                    pickMedia = { pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                    pickFiles = { pickFiles.launch(arrayOf("*/*")) },
                    clearFiles = vm::clearFiles,
                    arm = vm::arm,
                    armPc = vm::armPc,
                    pairPc = vm::pairPc,
                    stopPairingPc = vm::stopPairingPc,
                    forgetPcs = vm::forgetPcs,
                    disarm = vm::disarm,
                    drag = vm::drag,
                    send = vm::send,
                    cancel = vm::cancel,
                    finish = vm::finish,
                    answerCode = vm::answerCode,
                    pairNew = vm::pairNew,
                    forgetAll = vm::forgetAll,
                    setThreshold = vm::setThreshold,
                    setLook = vm::setLook,
                    addTile = ::addTile,
                    open = ::open,
                    feel = vm.haptics,
                ),
            ) { vm.peerDrag.floatValue }
        }
        // After onStart, which would otherwise replace the message shown for unsupported content.
        if (savedInstanceState == null) window.decorView.post { takeShared(intent) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeShared(intent)
    }

    override fun onStart() {
        super.onStart()
        val allowed = NEEDED.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        vm.onVisible(allowed)
        if (allowed && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && vm.shouldAskToNotify()) {
            askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val wifi = getSystemService(WifiManager::class.java)?.isWifiEnabled == true
        vm.notice(if (wifi) null else "Turn on Wi-Fi for fast sending. You don't need to be connected to a network.")
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) vm.onHidden()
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
        if (uris.isEmpty()) vm.notice("Filex can send files, but not text or links yet") else vm.add(uris)
    }

    private fun addTile() {
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, FilexTile::class.java), "Filex", Icon.createWithResource(this, R.drawable.ic_filex), mainExecutor,
        ) { result ->
            if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) vm.notice("Filex is already in Quick Settings")
        }
    }

    private fun open(file: Received) {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(file.uri, file.mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        } catch (_: ActivityNotFoundException) {
            vm.notice("No app on this phone opens ${file.name}. It's saved in the Filex folder.")
        }
    }

    private companion object {
        /** Filex also asks for notifications, but works without them. */
        val NEEDED = arrayOf(
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.NEARBY_WIFI_DEVICES,
        )
    }
}

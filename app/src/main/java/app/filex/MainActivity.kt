package app.filex

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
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
import androidx.compose.runtime.getValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val vm: FilexViewModel by viewModels()

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.all { it }) {
            vm.onVisible(true)
        } else if (PERMISSIONS.none(::shouldShowRequestPermissionRationale)) {
            // Android won't ask again, so the only way left is the settings page.
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }
    private val pickMedia = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(), ::add)
    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), ::add)

    private fun add(uris: List<Uri>) = vm.add(uris)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        // A sleeping screen would cut the connection.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            val state by vm.state.collectAsStateWithLifecycle()
            FilexScreen(
                state,
                Actions(
                    allow = { askPermissions.launch(PERMISSIONS) },
                    pickMedia = { pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                    pickFiles = { pickFiles.launch(arrayOf("*/*")) },
                    clearFiles = vm::clearFiles,
                    send = vm::send,
                    answerCode = vm::answerCode,
                    pairNew = vm::pairNew,
                    forgetAll = vm::forgetAll,
                    setThreshold = vm::setThreshold,
                    open = ::open,
                ),
            )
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
        vm.onVisible(PERMISSIONS.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED })
        val bluetooth = getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        val wifi = getSystemService(WifiManager::class.java)?.isWifiEnabled == true
        vm.notice(
            when {
                !bluetooth -> "Turn on Bluetooth so the phones can find each other"
                !wifi -> "Turn on Wi-Fi for fast sending. You don't need to be connected to a network."
                else -> null
            },
        )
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
        val PERMISSIONS = arrayOf(
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.NEARBY_WIFI_DEVICES,
        )
    }
}

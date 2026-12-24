package app.filex

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import app.filex.core.Handshake
import app.filex.core.Protocol
import app.filex.core.Radio
import app.filex.core.Streams
import java.io.BufferedInputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Finds the other phone over Bluetooth Low Energy and opens a Bluetooth connection to it.
 *
 * Each phone announces a random number that changes every time Filex starts, so the announcement
 * can't be used to recognise anyone. Names and identities are only exchanged once it's encrypted.
 */
@SuppressLint("MissingPermission") // MainActivity asks before anything here runs.
class BleRadio(
    context: Context,
    private val onStreams: (Streams, first: Boolean) -> Unit,
    private val onProblem: (String?) -> Unit,
) : Radio {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val main = Handler(Looper.getMainLooper())

    private var me = Handshake.random(8)
    private var round = 0
    private var server: BluetoothServerSocket? = null
    private var advertising: AdvertiseCallback? = null
    private var scanning: ScanCallback? = null
    private var connecting = false
    private val firstSeen = HashMap<String, Long>()
    private val avoid = HashMap<String, Long>()
    private var last: String? = null
    private val scanStarts = ArrayDeque<Long>()

    /** Call when the app starts afresh, before the first search. */
    fun renew() {
        me = Handshake.random(8)
        avoid.clear()
    }

    override fun search() {
        rest()
        val mine = round
        if (adapter?.isEnabled != true) {
            onProblem("Turn on Bluetooth so the phones can find each other.")
            again(mine, 3_000)
            return
        }
        try {
            val s = adapter.listenUsingInsecureL2capChannel()
            server = s
            accept(s, mine)
            advertise(s.psm)
            scan(mine)
            onProblem(null)
        } catch (e: Exception) {
            Log.w(TAG, "can't search", e)
            onProblem("Bluetooth didn't start (${e.message}). Trying again.")
            again(mine, 5_000)
        }
    }

    private fun again(mine: Int, ms: Long) {
        main.postDelayed({ if (mine == round) search() }, ms)
    }

    override fun rest() {
        round++
        connecting = false
        firstSeen.clear()
        stopScan()
        advertising?.let { a -> runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertising(a) } }
        advertising = null
        server?.let { s -> thread(isDaemon = true) { runCatching { s.close() } } }
        server = null
    }

    override fun avoidLast(ms: Long) {
        last?.let { avoid[it] = SystemClock.elapsedRealtime() + ms }
    }

    private fun accept(s: BluetoothServerSocket, mine: Int) = thread(name = "filex-accept", isDaemon = true) {
        // Fails when the socket is closed, which is how the wait ends.
        val socket = runCatching { s.accept() }.getOrNull() ?: return@thread
        main.post { connected(socket, mine, null) }
    }

    private fun connected(socket: BluetoothSocket, mine: Int, id: String?) {
        if (mine != round) {
            thread(isDaemon = true) { runCatching { socket.close() } }
            return
        }
        last = id
        rest()
        onStreams(
            Streams(BufferedInputStream(socket.inputStream, 1 shl 16), socket.outputStream, socket::close),
            id != null,
        )
    }

    private fun advertise(psm: Int) {
        val callback = object : AdvertiseCallback() {
            override fun onStartFailure(errorCode: Int) {
                Log.w(TAG, "advertising failed: $errorCode")
                // This phone can still find the other one, so carry on.
            }
        }
        advertising = callback
        adapter?.bluetoothLeAdvertiser?.startAdvertising(
            AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).setConnectable(true).setTimeout(0).build(),
            AdvertiseData.Builder().setIncludeDeviceName(false).addServiceUuid(SERVICE).build(),
            // The door number for this phone's Bluetooth connection, always 128 to 255 for BLE.
            AdvertiseData.Builder().setIncludeDeviceName(false).addServiceData(SERVICE, me + psm.toByte()).build(),
            callback,
        )
    }

    private fun scan(mine: Int) {
        // Android silently ignores an app that starts more than five scans in 30 seconds.
        val now = SystemClock.elapsedRealtime()
        while (scanStarts.isNotEmpty() && now - scanStarts.first() > 31_000) scanStarts.removeFirst()
        if (scanStarts.size >= 4) {
            main.postDelayed({ if (mine == round && scanning == null && !connecting) scan(mine) }, scanStarts.first() + 31_500 - now)
            return
        }
        scanStarts.addLast(now)
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) = found(result, mine)
            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "scan failed: $errorCode")
                scanning = null
                again(mine, 5_000)
            }
        }
        // There is none at the moment when Bluetooth is being turned off.
        val scanner = adapter?.bluetoothLeScanner ?: return again(mine, 5_000)
        scanning = callback
        scanner.startScan(
            listOf(ScanFilter.Builder().setServiceUuid(SERVICE).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
            callback,
        )
    }

    private fun stopScan() {
        scanning?.let { s -> runCatching { adapter?.bluetoothLeScanner?.stopScan(s) } }
        scanning = null
    }

    private fun found(result: ScanResult, mine: Int) {
        if (mine != round || connecting) return
        val data = result.scanRecord?.getServiceData(SERVICE)?.takeIf { it.size == 9 } ?: return
        val id = Protocol.hex(data.copyOf(8))
        val now = SystemClock.elapsedRealtime()
        if (now < (avoid[id] ?: 0)) return
        // Both phones see each other. One of them connects, so that they don't cross; the other
        // steps in only if nothing has happened for a while.
        val since = now - firstSeen.getOrPut(id) { now }
        if (Protocol.hex(me) > id && since < 7_000) return
        connect(result.device, data[8].toInt() and 0xff, id, mine)
    }

    private fun connect(device: BluetoothDevice, psm: Int, id: String, mine: Int) {
        connecting = true
        stopScan()
        thread(name = "filex-connect", isDaemon = true) {
            val socket = runCatching { device.createInsecureL2capChannel(psm) }.getOrNull()
            val tooLong = app.filex.core.Pipe.timer.schedule({ runCatching { socket?.close() } }, 12, TimeUnit.SECONDS)
            val ok = socket != null && runCatching { socket.connect() }
                .onFailure { Log.w(TAG, "connect failed", it) }.isSuccess
            tooLong.cancel(false)
            main.post {
                if (ok) {
                    connected(socket!!, mine, id)
                } else {
                    runCatching { socket?.close() }
                    if (mine == round) {
                        connecting = false
                        firstSeen.clear()
                        main.postDelayed({ if (mine == round) scan(mine) }, Random.nextLong(500, 2_000))
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "Filex"
        val SERVICE: ParcelUuid = ParcelUuid.fromString("7c1f0b52-6a0e-4f8a-9d55-3e1b8f2c46f1")
    }
}

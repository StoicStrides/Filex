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

/** What finds other phones. */
interface Nearby : Radio {
    /** Asks others to come, and keeps looking for more when one has. Set it before [search]. */
    var gathers: Boolean

    /** Call when the app starts afresh, before the first search. */
    fun renew()

    /**
     * While this phone is connected and has nothing to do: keeps an eye out for one that's asking several to come.
     * Otherwise two friends who found each other first would never notice.
     */
    fun watch(on: Boolean)

    /** Stops looking for phones for as long as files go over Wi-Fi, because Bluetooth shares the antennas with it. */
    fun hush(on: Boolean) = Unit
}

/**
 * Finds the other phone over Bluetooth Low Energy and opens a Bluetooth connection to it.
 *
 * Each phone announces a random number that changes every time Filex starts, so the announcement
 * can't be used to recognise anyone. Names and identities are only exchanged once it's encrypted.
 */
@SuppressLint("MissingPermission") // MainActivity asks before anything here runs.
class BleRadio(
    context: Context,
    /** [gathers] is whether the other phone is asking several to come. */
    private val onStreams: (Streams, first: Boolean, gathers: Boolean) -> Unit,
    private val onProblem: (String?) -> Unit,
    /** Someone who is asking phones to come has turned up. See [watch]. */
    private val onGathering: () -> Unit = {},
) : Nearby {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val main = Handler(Looper.getMainLooper())

    private var me = Handshake.random(8)
    private var round = 0
    private var server: BluetoothServerSocket? = null
    private var advertising: AdvertiseCallback? = null
    private var scanning: ScanCallback? = null
    private var connecting = false
    /** Whether there's something to look for, and whether that has to wait. */
    private var wanted = false
    private var hushed = false
    /** When each phone was first and last seen, without a gap in between. */
    private val seen = HashMap<String, Pair<Long, Long>>()
    /** When a phone was last seen that is asking others to come. */
    private var gatheringAt = -NEAR_MS
    private var watching: ScanCallback? = null
    private val avoid = HashMap<String, Long>()
    private var last: String? = null
    private val scanStarts = ArrayDeque<Long>()

    override var gathers = false

    override fun renew() {
        me = Handshake.random(8)
        avoid.clear()
    }

    override fun search() {
        rest()
        wanted = true
        if (hushed) return
        val mine = round
        if (adapter?.isEnabled != true) {
            onProblem("Turn on Bluetooth so the phones can find each other.")
            again(mine, 3_000)
            return
        }
        try {
            val s = adapter.listenUsingInsecureL2capChannel()
            server = s
            accept(s, mine, gathers)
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

    override fun hush(on: Boolean) {
        if (on == hushed) return
        hushed = on
        if (on) {
            stopScan()
            stopAdvertising()
        } else if (wanted && !connecting) {
            search()
        }
    }

    override fun rest() {
        round++
        wanted = false
        connecting = false
        seen.clear()
        stopScan()
        stopAdvertising()
        server?.let { s -> thread(isDaemon = true) { runCatching { s.close() } } }
        server = null
    }

    private fun stopAdvertising() {
        advertising?.let { a -> runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertising(a) } }
        advertising = null
    }

    override fun avoidLast(ms: Long) {
        last?.let { avoid[it] = SystemClock.elapsedRealtime() + ms }
    }

    private fun accept(s: BluetoothServerSocket, mine: Int, more: Boolean) = thread(name = "filex-accept", isDaemon = true) {
        do {
            // Fails when the socket is closed, which is how the wait ends.
            val socket = runCatching { s.accept() }.getOrNull() ?: break
            main.post { connected(socket, mine, null) }
        } while (more)
        // Nobody closed it, so there has to be a new one for whoever is still to come.
        if (more) main.post { again(mine, 1_000) }
    }

    private fun connected(socket: BluetoothSocket, mine: Int, id: String?) {
        if (mine != round) {
            thread(isDaemon = true) { runCatching { socket.close() } }
            return
        }
        last = id
        val invited = !gathers && gathering()
        if (gathers) {
            connecting = false
            // Some phones stop announcing when someone connects.
            stopAdvertising()
            server?.let { advertise(it.psm) }
            if (scanning == null) scan(mine)
        } else {
            rest()
        }
        onStreams(
            Streams(BufferedInputStream(socket.inputStream, 1 shl 16), socket.outputStream, socket::close),
            id != null, invited,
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
            AdvertiseData.Builder().setIncludeDeviceName(false).addServiceUuid(SERVICE)
                .apply { if (gathers) addManufacturerData(NOBODY, COME) }.build(),
            // The door number for this phone's Bluetooth connection, always 128 to 255 for BLE.
            AdvertiseData.Builder().setIncludeDeviceName(false).addServiceData(SERVICE, me + psm.toByte()).build(),
            callback,
        )
    }

    private fun scan(mine: Int) {
        if (hushed) return
        // Android silently ignores an app that starts more than five scans in 30 seconds.
        val wait = scanLater()
        if (wait > 0) {
            main.postDelayed({ if (mine == round && scanning == null && !connecting) scan(mine) }, wait)
            return
        }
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

    /** How long to wait before starting a scan, or 0 when it can start now. */
    private fun scanLater(): Long {
        val now = SystemClock.elapsedRealtime()
        while (scanStarts.isNotEmpty() && now - scanStarts.first() > 31_000) scanStarts.removeFirst()
        if (scanStarts.size >= 4) return scanStarts.first() + 31_500 - now
        scanStarts.addLast(now)
        return 0
    }

    private fun gathering() = SystemClock.elapsedRealtime() - gatheringAt < NEAR_MS
    private fun ScanResult.gathers() = scanRecord?.getManufacturerSpecificData(NOBODY)?.contentEquals(COME) == true
    private fun ScanResult.data() = scanRecord?.getServiceData(SERVICE)?.takeIf { it.size == 9 }

    override fun watch(on: Boolean) {
        if (on == (watching != null)) return
        watching?.let { w -> if (w !== NONE) runCatching { adapter?.bluetoothLeScanner?.stopScan(w) } }
        watching = null
        val scanner = adapter?.takeIf { on && it.isEnabled }?.bluetoothLeScanner ?: return
        val wait = scanLater()
        if (wait > 0) {
            watching = NONE
            main.postDelayed({ if (watching === NONE) { watching = null; watch(true) } }, wait)
            return
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val now = SystemClock.elapsedRealtime()
                val id = Protocol.hex(result.data()?.copyOf(8) ?: return)
                // Not the one that this phone has come to already.
                if (watching !== this || !result.gathers() || id == last || now < (avoid[id] ?: 0)) return
                gatheringAt = now
                watch(false)
                onGathering()
            }
        }
        watching = callback
        runCatching {
            scanner.startScan(
                listOf(ScanFilter.Builder().setManufacturerData(NOBODY, COME).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(), callback,
            )
        }.onFailure { watching = null }
    }

    private fun stopScan() {
        scanning?.let { s -> runCatching { adapter?.bluetoothLeScanner?.stopScan(s) } }
        scanning = null
    }

    private fun found(result: ScanResult, mine: Int) {
        if (mine != round || connecting) return
        val data = result.data() ?: return
        val id = Protocol.hex(data.copyOf(8))
        val now = SystemClock.elapsedRealtime()
        if (now < (avoid[id] ?: 0)) return
        val invites = result.gathers()
        if (invites) gatheringAt = now
        // Two that are both asking have nothing for each other. For the rest, whoever is asking comes first.
        if (if (gathers) invites else !invites && gathering()) return
        val since = now - (seen[id]?.takeIf { now - it.second < 3_000 }?.first ?: now).also { seen[id] = it to now }
        // Both phones see each other. One of them connects, so that they don't cross; the other
        // steps in only if nothing has happened for a while.
        if (!invites && (gathers || Protocol.hex(me) > id) && since < 7_000) return
        connect(result.device, data[8].toInt() and 0xff, id, mine)
    }

    private fun connect(device: BluetoothDevice, psm: Int, id: String, mine: Int) {
        connecting = true
        stopScan()
        thread(name = "filex-connect", isDaemon = true) {
            val socket = runCatching { device.createInsecureL2capChannel(psm) }.getOrNull()
            val tooLong = app.filex.core.Pipe.timer.schedule({ thread(isDaemon = true) { runCatching { socket?.close() } } }, 12, TimeUnit.SECONDS)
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
                        seen.clear()
                        main.postDelayed({ if (mine == round) scan(mine) }, Random.nextLong(500, 2_000))
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "Filex"
        /** The number for whoever doesn't have one of their own, and what a phone adds that's asking others to come. */
        const val NOBODY = 0xffff
        val COME = byteArrayOf(0x46)
        const val NEAR_MS = 6_000L
        /** Stands in for a scan that has to wait a moment. */
        val NONE = object : ScanCallback() {}
        val SERVICE: ParcelUuid = ParcelUuid.fromString("7c1f0b52-6a0e-4f8a-9d55-3e1b8f2c46f1")
    }
}

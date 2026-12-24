package app.filex

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.IBinder
import android.system.Os
import app.filex.core.Streams
import net.freehaven.tor.control.TorControlConnection
import org.torproject.jni.TorService
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Tor on Android. It starts the first time that it's needed, and not at all if that never happens. */
class Tor(private val app: Context) : TorNode() {
    @Volatile private var service: TorService? = null
    private var bound = false
    private var settled = false
    override var port = 0
        private set
    private val doors = AtomicInteger()
    private val home by lazy {
        File(app.filesDir, "far").apply {
            mkdirs()
            Os.chmod(path, 448) // 0700
            listFiles()?.forEach { it.delete() }
        }
    }

    private val connection by lazy {
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                service = (binder as? TorService.LocalBinder)?.service
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
            }
        }
    }

    @Synchronized
    override fun control(): TorControlConnection {
        if (!bound) {
            port = ServerSocket(0, 1, HERE).use { it.localPort }
            TorService.getTorrc(app).writeText(settings(port))
            bound = app.bindService(Intent(app, TorService::class.java), connection, Context.BIND_AUTO_CREATE)
        }
        repeat(150) {
            service?.torControlConnection?.let {
                // The library has a few things to say to Tor first, and would trip over somebody else talking.
                if (!settled) Thread.sleep(1_000)
                settled = true
                return it
            }
            Thread.sleep(200)
        }
        throw IOException("Tor didn't start")
    }

    /**
     * A file rather than a port, so that no other app can reach it. Android also doesn't always let Tor
     * connect to a port.
     */
    override fun door(onStreams: (Streams) -> Unit): Pair<String, AutoCloseable> {
        val file = File(home, "${doors.incrementAndGet()}.sock")
        val address = LocalSocketAddress(file.path, LocalSocketAddress.Namespace.FILESYSTEM)
        val bound = LocalSocket(LocalSocket.SOCKET_STREAM).apply { bind(address) }
        val door = LocalServerSocket(bound.fileDescriptor)
        var open = true
        thread(name = "filex-far-accept", isDaemon = true) {
            while (open) {
                val s = runCatching { door.accept() }.getOrNull() ?: break
                if (open) onStreams(Streams(s.inputStream, s.outputStream) { hangUp(s) }) else runCatching { s.close() }
            }
        }
        return "unix:${file.path}" to AutoCloseable {
            open = false
            // Closing it doesn't wake up whoever waits at it, but a visitor does.
            runCatching { LocalSocket().use { it.connect(address) } }
            runCatching { door.close() }
            runCatching { bound.close() }
            file.delete()
        }
    }

    /** Closing alone would leave a thread that's reading from it waiting for good. */
    private fun hangUp(s: LocalSocket) {
        runCatching { s.shutdownInput() }
        runCatching { s.shutdownOutput() }
        s.close()
    }

    companion object {
        /** Private addresses only, no other doors, and no connection before Filex asks for one. */
        fun settings(port: Int) = """
            SocksPort 127.0.0.1:$port OnionTrafficOnly
            HTTPTunnelPort 0
            ClientOnly 1
            DisableNetwork 1
            AvoidDiskWrites 1
            ReducedConnectionPadding 1
            DormantCanceledByStartup 1
        """.trimIndent() + "\n"
    }
}

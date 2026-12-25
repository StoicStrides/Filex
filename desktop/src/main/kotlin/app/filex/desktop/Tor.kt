package app.filex.desktop

import app.filex.TorNode
import app.filex.core.Streams
import net.freehaven.tor.control.TorControlConnection
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Tor on Windows: the Tor Project's own program, which comes with Filex and runs beside it. It starts the
 * first time that it's needed, not at all if that never happens, and never outlives Filex.
 */
class Tor(private val program: File, home: File) : TorNode() {
    private val home = File(home, "tor")
    private var process: Process? = null
    private var connection: TorControlConnection? = null
    @Volatile private var over = false
    override var port = 0
        private set

    @Synchronized
    override fun control(): TorControlConnection {
        connection?.let { if (process?.isAlive == true) return it }
        if (over) throw IOException("Filex is closing")
        process?.destroyForcibly()
        home.mkdirs()
        port = ServerSocket(0, 1, HERE).use { it.localPort }
        val door = File(home, "control").apply { delete() }
        val cookie = File(home, "cookie").apply { delete() }
        File(home, "settings").writeText(settings(port))
        // Everything is named from its folder on, because Tor can't read every letter that a person's name may have.
        val p = ProcessBuilder(program.path, "-f", "settings", "--defaults-torrc", "none", "--ignore-missing-torrc", "--quiet")
            .directory(home).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        process = p
        repeat(150) {
            if (!p.isAlive) throw IOException("Tor stopped: ${p.exitValue()}")
            val at = door.takeIf(File::exists)?.readText()?.trim()?.substringAfterLast(':')?.toIntOrNull()
            if (at != null && cookie.length() == 32L) {
                val c = TorControlConnection(Socket(HERE, at))
                c.launchThread(true)
                c.authenticate(cookie.readBytes())
                // Tor goes when this connection does, even if Filex crashes.
                c.takeOwnership()
                connection = c
                return c
            }
            Thread.sleep(200)
        }
        p.destroyForcibly()
        throw IOException("Tor didn't start")
    }

    /** Only on this computer. Whoever comes in has to prove who they are, like everywhere else in Filex. */
    override fun door(onStreams: (Streams) -> Unit): Pair<String, AutoCloseable> {
        val door = ServerSocket(0, 8, HERE)
        thread(name = "filex-far-accept", isDaemon = true) {
            while (true) {
                val s = runCatching { door.accept() }.getOrNull() ?: break
                s.tcpNoDelay = true
                onStreams(Streams(s.getInputStream(), s.getOutputStream(), s::close))
            }
        }
        return "127.0.0.1:${door.localPort}" to door
    }

    override fun quit() {
        over = true
        process?.destroy()
    }

    companion object {
        /** The program that came with Filex, if it's there. */
        fun program(): File? = listOfNotNull(System.getProperty("compose.application.resources.dir")?.let { File(it, "tor/tor.exe") }, System.getenv("FILEX_TOR")?.let(::File)).firstOrNull(File::isFile)

        /** Private addresses only, no other doors, and no connection before Filex asks for one. */
        fun settings(port: Int) = """
            DataDirectory data
            SocksPort 127.0.0.1:$port OnionTrafficOnly
            HTTPTunnelPort 0
            ControlPort auto
            ControlPortWriteToFile control
            CookieAuthentication 1
            CookieAuthFile cookie
            __OwningControllerProcess ${ProcessHandle.current().pid()}
            ClientOnly 1
            DisableNetwork 1
            AvoidDiskWrites 1
            DormantCanceledByStartup 1
        """.trimIndent() + "\n"
    }
}

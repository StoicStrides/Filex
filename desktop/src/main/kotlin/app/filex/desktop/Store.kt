package app.filex.desktop

import app.filex.Look
import app.filex.Mode
import app.filex.core.Disk
import app.filex.core.Handshake
import app.filex.core.Msg
import app.filex.core.Peers
import app.filex.core.Protocol
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

/** This computer's identity, paired phones and settings, in one small file in the person's own profile. */
class Store(private val home: File) : Peers {
    private val file = File(home, "settings.properties")
    private val p = Properties()

    init {
        home.mkdirs()
        runCatching { file.inputStream().use(p::load) }
    }

    @Synchronized private fun save(change: Properties.() -> Unit) {
        p.change()
        // Written beside the old one and then swapped, so losing power can't lose the pairing.
        val fresh = File(home, "settings.new")
        fresh.outputStream().use { p.store(it, null) }
        Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun text(key: String): String? = p.getProperty(key)

    override val myId: String = text("id") ?: Protocol.hex(Handshake.random(8)).also { save { setProperty("id", it) } }
    override val myName: String = (System.getenv("COMPUTERNAME") ?: runCatching { InetAddress.getLocalHost().hostName }.getOrNull())
        .orEmpty().take(40).ifBlank { "Computer" }
    override val hasPeers get() = p.stringPropertyNames().any { it.startsWith("peer:") }
    override fun secret(id: String) = text("peer:$id")?.let(Protocol::unhex)
    override fun name(id: String) = text("name:$id")
    override fun remember(id: String, secret: ByteArray) = save { setProperty("peer:$id", Protocol.hex(secret)) }
    override fun rename(id: String, name: String) = save { setProperty("name:$id", name) }
    fun forgetAll() = save { stringPropertyNames().filter { k -> OTHERS.any(k::startsWith) || k == "address" }.forEach(::remove) }

    /** Everyone that this computer is paired with, and which of them are computers. */
    val everyone get() = p.stringPropertyNames().filter { it.startsWith("peer:") }.map { it.removePrefix("peer:") }
    fun isComputer(id: String) = text("computer:$id") == "true"
    fun setComputer(id: String, computer: Boolean) { if (computer != isComputer(id)) save { setProperty("computer:$id", computer.toString()) } }

    /** Whether it was paired from far away, and has never been here since. */
    fun isRemote(id: String) = text("remote:$id") == "true"
    fun setRemote(id: String, remote: Boolean) { if (remote != isRemote(id)) save { setProperty("remote:$id", remote.toString()) } }

    /** Who may send files from far away, and get them. Nobody, until the person turns someone on. */
    fun isFar(id: String) = text("far:$id") == "true"
    fun setFar(id: String, on: Boolean) = save {
        setProperty("far:$id", on.toString())
        // Has to be asked about again after that.
        if (!on) remove("noask:$id")
    }

    /** Whose files are saved without asking. */
    fun isNoAsk(id: String) = text("noask:$id") == "true"
    fun setNoAsk(id: String, on: Boolean) = save { setProperty("noask:$id", on.toString()) }

    /** Where the others were last time, for networks that don't pass calls on. */
    var addresses: List<InetAddress>
        get() = text("address").orEmpty().split(',').filter(String::isNotEmpty).mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
        set(v) { if (v != addresses) save { setProperty("address", v.joinToString(",") { it.hostAddress }) } }

    var look: Look
        get() = Look(mode = Mode.AUTO).let { d ->
            Look(
                text("glow") ?: d.glow, text("hue")?.toFloatOrNull() ?: d.hue, text("thickness")?.toFloatOrNull() ?: d.thickness,
                0, Mode.entries.firstOrNull { it.name == text("mode") } ?: d.mode,
            )
        }
        set(v) = save {
            setProperty("glow", v.glow)
            setProperty("hue", v.hue.toString())
            setProperty("thickness", v.thickness.toString())
            setProperty("mode", v.mode.name)
        }

    /** Closing the window leaves Filex by the clock, ready for the phone. */
    var staysOpen: Boolean
        get() = text("staysOpen") != "false"
        set(v) = save { setProperty("staysOpen", v.toString()) }

    /** Whether what's copied here goes to the phone. Off until the person wants it. */
    var sharesClips: Boolean
        get() = text("sharesClips") == "true"
        set(v) = save { setProperty("sharesClips", v.toString()) }

    var saidItStays: Boolean
        get() = text("saidItStays") == "true"
        set(v) = save { setProperty("saidItStays", v.toString()) }

    var folder: File
        get() = text("folder")?.let(::File) ?: File(File(System.getProperty("user.home"), "Downloads"), "Filex")
        set(v) = save { setProperty("folder", v.path) }

    private companion object {
        val OTHERS = listOf("peer:", "name:", "computer:", "far:", "remote:", "noask:")
    }
}

/** A file that arrived, and the folder that it came in, if any. */
data class Arrival(val file: File, val folder: File? = null)

/** Opens the files being sent and keeps the ones that arrive. */
class FolderDisk(private val store: Store, home: File, place: String = "inbox", private val onReceived: (Arrival) -> Unit) : Disk {
    override val inbox = File(home, place)
    override val room: Long
        get() {
            inbox.mkdirs()
            // The folder may not exist yet, so ask the nearest one above it that does.
            val target = generateSequence(store.folder) { it.parentFile }.firstOrNull { it.isDirectory }
            return minOf(inbox.usableSpace, target?.usableSpace ?: 0)
        }

    override fun open(ref: Any): InputStream? = (ref as? File)?.inputStream()

    override fun save(file: File, meta: Msg.Meta): Boolean {
        if (meta.size >= 0 && file.length() != meta.size) return false
        val steps = meta.dir.split('/').filter(String::isNotEmpty).map(::windowsName)
        val folder = steps.fold(store.folder) { at, step -> File(at, step) }.apply { mkdirs() }
        val top = steps.firstOrNull()?.let { File(store.folder, it) }
        val name = windowsName(meta.name)
        val end = name.substringAfterLast('.', "").let { if (it.isEmpty() || it.length == name.length) "" else ".$it" }
        val start = name.removeSuffix(end)
        for (n in 0..9_999) {
            val target = File(folder, if (n == 0) name else "$start ($n)$end")
            try {
                // Never writes over something that's already there.
                Files.move(file.toPath(), target.toPath())
                onReceived(Arrival(target, top))
                return true
            } catch (_: FileAlreadyExistsException) {
                continue
            } catch (_: IOException) {
                return false
            }
        }
        return false
    }

    companion object {
        private val DEVICES = Regex("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?")

        /** Windows drops dots and spaces at the end, and keeps some names for old devices. */
        fun windowsName(raw: String): String {
            val name = Protocol.safeName(raw).trimEnd('.', ' ').ifEmpty { "file" }
            return if (DEVICES.matches(name)) "_$name" else name
        }
    }
}

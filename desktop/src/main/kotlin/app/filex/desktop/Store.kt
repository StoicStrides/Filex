package app.filex.desktop

import app.filex.core.Watch
import app.filex.Front
import app.filex.Look
import app.filex.Mode
import app.filex.core.Fresh
import app.filex.core.Disk
import app.filex.core.Facts
import app.filex.core.Going
import app.filex.core.Handshake
import app.filex.core.Kept
import app.filex.core.Msg
import app.filex.core.Peers
import app.filex.core.Protocol
import app.filex.core.Shared
import app.filex.core.Spot
import app.filex.core.There
import app.filex.core.Twice
import app.filex.core.numbered
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.Properties
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** This computer's identity, paired phones and settings, in one small file in the person's own profile. */
class Store(private val home: File) : Peers {
    private val file = File(home, "settings.properties")
    /** The one before, for when losing power has damaged the latest. */
    private val old = File(home, "settings.old")
    private val p = Properties()

    init {
        home.mkdirs()
        p.putAll(read(file) ?: read(old) ?: Properties())
    }

    /** Null when it isn't there or makes no sense. Another program can have it open for a moment, so that takes some patience. */
    private fun read(f: File): Properties? {
        val bytes = patiently(40) { if (f.isFile) f.readBytes() else null } ?: return null
        return runCatching { Properties().apply { load(bytes.inputStream()) } }.getOrNull()?.takeIf { it.getProperty("id") != null }
    }

    private fun <T> patiently(tries: Int, what: () -> T): T {
        for (n in 1 until tries) try {
            return what()
        } catch (_: IOException) {
            Thread.sleep(100)
        }
        return what()
    }

    @Synchronized private fun save(change: Properties.() -> Unit) {
        val before = p.clone()
        p.change()
        if (p == before) return
        try {
            // Written beside the old one until it's really there, and then swapped, so losing power can't lose the pairing.
            val fresh = File(home, "settings.new")
            fresh.outputStream().use {
                p.store(it, null)
                it.fd.sync()
            }
            patiently(8) {
                if (file.isFile) Files.copy(file.toPath(), old.toPath(), StandardCopyOption.REPLACE_EXISTING)
                Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }
        } catch (_: IOException) {
            // It's written along with the next change. Until then, Filex goes on with what it knows.
        }
    }

    private fun text(key: String): String? = p.getProperty(key)

    /** Whether Filex was on this computer before. Versions up to 55 didn't say which one it was. */
    private val before = text("id") != null

    override val myId: String = text("id") ?: Protocol.hex(Handshake.random(8)).also { save { setProperty("id", it) } }
    private val ownName: String = (System.getenv("COMPUTERNAME") ?: runCatching { InetAddress.getLocalHost().hostName }.getOrNull())
        .orEmpty().take(40).ifBlank { "Computer" }

    /** What the others see. It goes by what Windows calls this computer until the person says something else. */
    override val myName get() = text("myName") ?: ownName
    fun setMyName(name: String) = save { Place.name(name).let { if (it.isEmpty()) remove("myName") else setProperty("myName", it) } }
    override val hasPeers get() = p.stringPropertyNames().any { it.startsWith("peer:") }
    override fun secret(id: String) = text("peer:$id")?.let(Protocol::unhex)
    /** What the person here calls it, or else what it calls itself. */
    override fun name(id: String) = text("nick:$id") ?: text("name:$id")
    fun setName(id: String, name: String) = save { Place.name(name).let { if (it.isEmpty()) remove("nick:$id") else setProperty("nick:$id", it) } }
    override fun remember(id: String, secret: ByteArray) = save { setProperty("peer:$id", Protocol.hex(secret)) }
    override fun rename(id: String, name: String) = save { setProperty("name:$id", name) }
    /** For [app.filex.core.Introducer]. */
    var introductions: String
        get() = text("introductions").orEmpty()
        set(v) = save { setProperty("introductions", v) }

    /** What happens to files that are in the usual folder already. Before there was a third one, it said whether to skip. */
    var twice: Twice
        get() = kind("twice") ?: if (text("skips") == "true") Twice.SKIP else Twice.BOTH
        set(v) {
            // It used to be about every folder, and those that haven't got their own yet keep to what it was.
            val was = twice
            save {
                for (id in text("places").orEmpty().split(',')) if (getProperty("place:$id") != null && getProperty("place.twice:$id") == null) setProperty("place.twice:$id", was.name)
                setProperty("twice", v.name)
            }
        }
    private fun kind(key: String) = text(key).let { t -> Twice.entries.firstOrNull { it.name == t } }

    /** Whether pictures and files go across as well, and not only text. */
    var sharesAll: Boolean
        get() = text("sharesAll") == "true"
        set(v) = save { setProperty("sharesAll", v.toString()) }

    /** The latest version that the person has seen the changes of. Null when nothing was here before this one. */
    var newsRead: Int?
        get() = text("newsRead")?.toIntOrNull() ?: 55.takeIf { before }
        set(v) = save { if (v == null) remove("newsRead") else setProperty("newsRead", "$v") }

    fun forget(id: String) = save { OTHERS.forEach { remove(it + id) } }

    /** Who's on the screen where the person says who files are for. */
    var front: Front
        get() = Front.read(text("front"))
        set(v) = save { setProperty("front", v.write()) }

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
        if (!on) remove("straight:$id")
    }

    /** Who files may go straight to, without Tor. */
    fun isStraight(id: String) = text("straight:$id") == "true"
    fun setStraight(id: String, on: Boolean) = save { setProperty("straight:$id", on.toString()) }

    /** Whose files are saved without asking. */
    fun isNoAsk(id: String) = text("noask:$id") == "true"
    fun setNoAsk(id: String, on: Boolean) = save { setProperty("noask:$id", on.toString()) }

    /** Whether what's copied here goes to this device too. */
    fun getsClips(id: String) = text("noclips:$id") != "true"
    fun setGetsClips(id: String, gets: Boolean) = save { if (gets) remove("noclips:$id") else setProperty("noclips:$id", "true") }

    /** Where the others were last time, for networks that don't pass calls on. */
    var addresses: List<InetAddress>
        get() = text("address").orEmpty().split(',').filter(String::isNotEmpty).mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
        set(v) { if (v != addresses) save { setProperty("address", v.joinToString(",") { it.hostAddress }) } }

    var look: Look
        get() = Look(mode = Mode.AUTO).let { d ->
            Look(
                text("glow") ?: d.glow, text("hue")?.toFloatOrNull() ?: d.hue, text("thickness")?.toFloatOrNull() ?: d.thickness,
                0, Mode.entries.firstOrNull { it.name == text("mode") } ?: d.mode, text("glass") != "false",
            )
        }
        set(v) = save {
            setProperty("glow", v.glow)
            setProperty("hue", v.hue.toString())
            setProperty("thickness", v.thickness.toString())
            setProperty("mode", v.mode.name)
            setProperty("glass", v.glass.toString())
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

    /** The person's own places, in the order that they were added. */
    var places: List<Place>
        get() = text("places").orEmpty().split(',').mapNotNull { id ->
            Place(Spot(id, text("place.name:$id") ?: return@mapNotNull null), File(text("place:$id") ?: return@mapNotNull null), kind("place.twice:$id") ?: twice)
        }
        set(v) = save {
            stringPropertyNames().filter { it.startsWith("place") }.forEach(::remove)
            if (v.isEmpty()) return@save
            setProperty("places", v.joinToString(",") { it.spot.id })
            for (it in v) {
                setProperty("place.name:${it.spot.id}", it.spot.name)
                setProperty("place:${it.spot.id}", it.folder.path)
                setProperty("place.twice:${it.spot.id}", it.twice.name)
            }
        }

    init {
        // Types of files used to have folders. Those are places like any other now, and the sender picks.
        val old = listOf("PHOTOS", "VIDEOS", "MUSIC").mapNotNull { text("folder.$it") }.distinct().map(::File)
        val left = old.filter { f -> places.none { it.folder == f } }
        if (left.isNotEmpty()) places = places + left.map { Place.of(it).copy(twice = twice) }
        if (old.isNotEmpty()) save { stringPropertyNames().filter { it.startsWith("folder.") }.forEach(::remove) }
    }

    /** Whether someone may pick one of the places here for what they send. A device of the person's own may, unless they say no. */
    fun mayPick(id: String) = text("picks:$id")?.toBoolean() ?: isNoAsk(id)
    fun setMayPick(id: String, may: Boolean) = save { setProperty("picks:$id", may.toString()) }
    /** With the usual folder first, so that the other device can show where everything else goes. That one has no number. */
    override fun spots(id: String) = if (mayPick(id)) listOf(Spot("", folder.name.ifEmpty { folder.path })) + places.map { it.spot } else emptyList()

    /** The folders that others can get files from, and who may do that. Nobody, until the person says so. */
    var shared: List<Pair<Shared, File>>
        get() = text("shared").orEmpty().split('\n').mapNotNull { line -> line.split('\t', limit = 3).takeIf { it.size == 3 }?.let { Shared(it[0], it[1]) to File(it[2]) } }
        set(v) = save { if (v.isEmpty()) remove("shared") else setProperty("shared", v.joinToString("\n") { (s, f) -> "${s.id}\t${s.name}\t${f.path}" }) }
    /** The folders whose new files go to another device. */
    var watches: List<Watch>
        get() = Watch.read(text("watches"))
        set(v) = save { if (v.isEmpty()) remove("watches") else setProperty("watches", Watch.write(v)) }

    /** What's beside the middle in a wide window, and how big the window was. */
    var sides: Sides
        get() = Sides.read(text("sides"))
        set(v) = save { setProperty("sides", v.write()) }
    var window: Pair<Int, Int>?
        get() = text("window")?.split('x')?.mapNotNull(String::toIntOrNull)?.takeIf { it.size == 2 }?.let { it[0] to it[1] }
        set(v) = save { if (v == null) remove("window") else setProperty("window", "${v.first}x${v.second}") }

    /** Where files that were asked for go, if that's not the usual folder. */
    var into: String
        get() = text("into").orEmpty()
        set(v) = save { if (v.isEmpty()) remove("into") else setProperty("into", v) }

    fun mayGet(id: String) = text("gets:$id") == "true"
    fun setMayGet(id: String, may: Boolean) = save { if (may) setProperty("gets:$id", "true") else remove("gets:$id") }

    /** Whether it's one of those to send to on the right-click menu. */
    fun onMenu(id: String) = text("nomenu:$id") != "true"
    fun setOnMenu(id: String, on: Boolean) = save { if (on) remove("nomenu:$id") else setProperty("nomenu:$id", "true") }

    /** The places on another computer, also for when it's off. */
    fun spotsOf(id: String) = text("spots:$id").orEmpty().split('\n').mapNotNull { line -> line.split('\t', limit = 2).takeIf { it.size == 2 }?.let { Spot(it[0], it[1]) } }
    fun setSpotsOf(id: String, spots: List<Spot>) {
        if (spots != spotsOf(id)) save { if (spots.isEmpty()) remove("spots:$id") else setProperty("spots:$id", spots.joinToString("\n") { "${it.id}\t${it.name}" }) }
    }

    /** Which of them files went to the last time. */
    fun wentOf(id: String) = Going.read(text("went:$id"))
    fun setWentOf(id: String, went: Map<String, String>) = save { setProperty("went:$id", Going.write(went)) }

    /** Where everything goes that nobody picked a place for. */
    var folder: File
        get() = text("folder")?.let(::File) ?: File(File(System.getProperty("user.home"), "Downloads"), "Filex")
        set(v) = save { setProperty("folder", v.path) }

    private companion object {
        val OTHERS = listOf("peer:", "name:", "computer:", "far:", "remote:", "noask:", "nomenu:", "straight:", "noclips:", "picks:", "gets:", "spots:", "went:", "nick:")
    }
}

/** A folder on this computer with a name, for the person's other devices to pick. */
data class Place(val spot: Spot, val folder: File, val twice: Twice = Twice.BOTH) {
    companion object {
        fun of(folder: File) = Place(Spot(Protocol.hex(Handshake.random(4)), name(folder.name.ifEmpty { "Drive ${folder.path.take(1)}" })), folder)
        fun name(raw: String) = raw.filterNot(Char::isISOControl).trim().take(40)
    }
}

/** A file that arrived, and the folder that it came in, if any. */
data class Arrival(val file: File, val folder: File? = null) {
    fun kept() = Kept(file.path, file.name, dir = folder?.name.orEmpty(), where = (folder ?: file).parentFile?.name.orEmpty())
}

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
    override fun look(ref: Any, open: InputStream) = (ref as? File)?.takeIf(File::isFile)?.let { Facts(it.length(), it.lastModified()) }

    /** Removes what was cut short when this computer went off in the middle of saving. */
    fun tidy() {
        // Not what's new, because another computer can be saving in the same place.
        val old = System.currentTimeMillis() - DAY / 24
        for (folder in (listOf(store.folder) + store.places.map { it.folder }).distinct())
            folder.listFiles { f -> f.name.startsWith(HALF) && f.name.endsWith(PART) && f.lastModified() < old }?.forEach { it.delete() }
    }

    /** The place that the sender picked. If that's on a drive that isn't there, nothing has to wait for it. */
    private fun root(meta: Msg.Meta): File = place(meta)?.folder ?: store.folder
    private fun place(meta: Msg.Meta) = store.places.firstOrNull { it.spot.id == meta.place }?.takeIf { it.folder.isDirectory || it.folder.mkdirs() }
    /** Goes by the folder that it really ends up in. */
    private fun twice(meta: Msg.Meta) = place(meta)?.twice ?: store.twice

    /** Goes around files that have the folder's name. */
    private fun inside(at: File, step: String) = (0..9_999).asSequence().map { File(at, if (it == 0) step else "$step ($it)") }.first { !it.exists() || it.isDirectory }

    override val skips get() = store.twice != Twice.BOTH || store.places.any { it.twice != Twice.BOTH }
    private val batch = Fresh()
    override fun begins(parcel: String) = batch.begins(parcel)

    /** Goes the same way that saving does, but makes nothing. The same file may be there under a number, if another one has its name. That doesn't count when it should replace that one. */
    override fun there(files: List<Msg.Meta>, first: Boolean) = files.map { meta ->
        val twice = twice(meta)
        if (twice == Twice.BOTH) return@map emptyList()
        val folder = meta.dir.split('/').filter(String::isNotEmpty).map(::windowsName).fold(root(meta)) { at, step -> inside(at, step) }
        if (meta.size < 0 || !folder.isDirectory) emptyList()
        else numbered(windowsName(meta.name)).take(if (twice == Twice.REPLACE) 1 else MOST_NUMBERS).map { File(folder, it) }.takeWhile { it.exists() }.filter { it.isFile && it.length() == meta.size }.map { f -> There(f.lastModified(), f::inputStream) }.toList()
    }

    override fun save(file: File, meta: Msg.Meta): Boolean {
        if (meta.size >= 0 && file.length() != meta.size) return false
        val root = root(meta)
        val steps = meta.dir.split('/').filter(String::isNotEmpty).map(::windowsName)
        val top = steps.firstOrNull()?.let { inside(root, it) }
        val folder = steps.drop(1).fold(top ?: root) { at, step -> inside(at, step) }.apply { mkdirs() }
        // Under a name of its own until all of it is there. The folder can be on another drive, and then this takes a while.
        val half = File(root, "$HALF$RUN-${count.incrementAndGet()}$PART")
        try {
            Files.move(file.toPath(), half.toPath())
            if (meta.size >= 0 && half.length() != meta.size) throw IOException("cut short")
            if (meta.time in 1..System.currentTimeMillis() + DAY) half.setLastModified(meta.time)
        } catch (_: IOException) {
            half.delete()
            return false
        }
        val wanted = windowsName(meta.name)
        val named = File(folder, wanted).takeIf { twice(meta) == Twice.REPLACE }?.let { replace(half, it) } ?: name(half, folder, wanted) ?: return false.also { half.delete() }
        batch += named
        settle(named)
        onReceived(Arrival(named, top))
        return true
    }

    /**
     * A big one might still be on its way to the drive when the power goes. Waiting for the drive after each file would
     * hold up all the others, down to a few MB/s on a slow one, so that happens once nothing more is coming.
     */
    private fun settle(file: File) {
        if (file.length() < BIG) return
        loose += file
        val mine = round.incrementAndGet()
        settler.schedule({
            while (mine == round.get()) (loose.poll() ?: break).let { f -> runCatching { FileChannel.open(f.toPath(), StandardOpenOption.WRITE).use { it.force(true) } } }
        }, 10, TimeUnit.SECONDS)
    }

    /** Moves what has arrived to another folder. What can't be moved stays where it is. */
    fun move(all: List<Arrival>, to: File): List<Arrival> {
        if (!to.isDirectory && !to.mkdirs()) return all
        val left = HashSet<File>()
        return all.map { a ->
            val from = a.file.parentFile
            val steps = a.folder?.let { from.relativeTo(it.parentFile).path.split(File.separatorChar) }.orEmpty()
            val half = File(to, "$HALF$RUN-${count.incrementAndGet()}$PART")
            try {
                if ((a.folder?.parentFile ?: from).canonicalFile == to.canonicalFile) return@map a
                val top = steps.firstOrNull()?.let { inside(to, it) }
                val folder = steps.drop(1).fold(top ?: to) { at, step -> inside(at, step) }.apply { mkdirs() }
                val named = if (runCatching { Files.getFileStore(from.toPath()) == Files.getFileStore(folder.toPath()) }.getOrDefault(false)) {
                    name(a.file, folder, a.file.name)
                } else {
                    // To another drive. It's only deleted here once all of it is there, whatever happens in between.
                    Files.copy(a.file.toPath(), half.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
                    if (half.length() != a.file.length()) throw IOException("cut short")
                    name(half, folder, a.file.name)?.also { a.file.delete() }
                }
                if (named == null) throw IOException("no place for it")
                a.folder?.let(left::add)
                Arrival(named, top)
            } catch (_: IOException) {
                half.delete()
                a
            }
        }.also {
            // Leaves no empty folders behind. Deleting one only works when there's nothing in it.
            left.forEach { top -> top.walkBottomUp().filter(File::isDirectory).forEach { it.delete() } }
        }
    }

    /** Puts a file that's all there in the place of [old]. Null when it can't be, like while a program has that one open. Then both stay. */
    private fun replace(half: File, old: File): File? {
        if (!old.isFile || old in batch) return null
        return try {
            // The old one is gone after this, so the new one has to be on the drive for real, whatever happens to the power.
            FileChannel.open(half.toPath(), StandardOpenOption.WRITE).use { it.force(true) }
            // In one step. There's always either the old one or the new one, and never a part of one.
            Files.move(half.toPath(), old.toPath(), StandardCopyOption.ATOMIC_MOVE)
            old
        } catch (_: IOException) {
            null
        }
    }

    /** Gives a file that's all there its own name, never that of one that's there already. Null when that isn't possible. */
    private fun name(half: File, folder: File, name: String): File? {
        for (one in numbered(name).take(MOST_NUMBERS)) {
            val target = File(folder, one)
            try {
                // Never writes over something that's already there.
                Files.move(half.toPath(), target.toPath())
                return target
            } catch (_: FileAlreadyExistsException) {
                continue
            } catch (_: Exception) {
                break
            }
        }
        return null
    }

    companion object {
        /** What a file is called while it's being saved, with a number that changes each time Filex starts. */
        private const val HALF = ".filex-"
        private const val PART = ".part"
        private val RUN = Protocol.hex(Handshake.random(4))
        private val count = AtomicInteger()
        private val loose = ConcurrentLinkedQueue<File>()
        private val round = AtomicInteger()
        private val settler = Executors.newSingleThreadScheduledExecutor { Thread(it, "filex-settle").apply { isDaemon = true } }
        private const val BIG = 1_000_000L
        private const val MOST_NUMBERS = 10_000
        private const val DAY = 86_400_000L
        private val DEVICES = Regex("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?")

        /** Windows drops dots and spaces at the end, and keeps some names for old devices. */
        fun windowsName(raw: String): String {
            val name = Protocol.safeName(raw).trimEnd('.', ' ').ifEmpty { "file" }
            return if (DEVICES.matches(name)) "_$name" else name
        }
    }
}

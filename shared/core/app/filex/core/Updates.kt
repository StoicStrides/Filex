package app.filex.core

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.PublicKey
import java.util.concurrent.ExecutorService
import java.util.zip.ZipInputStream

/** A newer version of Filex for this device: one that can be fetched, that's on its way, or that's ready to install. [share] is null until it's on its way. */
data class Update(val build: Int, val share: Float? = null, val file: File? = null)

/** The Filex that's running here. */
class Itself(
    /** What it's for: "android", "win-x64" or "win-arm64". */
    val kind: String,
    val build: Int,
    /** This version as a file, if this device can pass it on. Takes a moment. */
    val own: () -> File?,
    /** Whether a file really is that version for this device, from the same makers. Takes a moment. */
    val real: (File, Int) -> Boolean,
    /** Has the device replace this version with that one. */
    val install: (File) -> Unit,
    /** What the versions in a download for every device are signed with. */
    val key: PublicKey = Seal.FILEX,
)

/**
 * Passes new versions of Filex from one paired device to another. Whichever has the newer one tells the others, and
 * sends it once somebody there asks for it. Nothing is looked up online. A device also passes on versions for other
 * kinds of devices, if it was given them. Everything here runs on the main thread, apart from files.
 */
class Updates(private val me: Itself, private val host: Host, private val io: ExecutorService, private val main: (() -> Unit) -> Unit) {
    interface Host {
        /** For versions that are on their way, and those that this device passes on. */
        val folder: File
        /** False while files are on their way. Those go first. */
        val free: Boolean
        fun onChange(update: Update?)
        fun say(text: String)
        /** Runs [f] on the main thread after so many milliseconds. */
        fun later(ms: Long, f: () -> Unit)
    }

    private class Held(val build: Int, val file: File) { val size = file.length() }
    private class Source(val build: Int, val size: Long)

    /** What this device can pass on, by what it's for. */
    private val held = HashMap<String, Held>()
    /** Who has something newer for this one. */
    private val sources = LinkedHashMap<Link, Source>()
    private val told = HashMap<Link, String>()
    private val links = HashMap<Any, Link>()
    /** When each piece was asked for that hasn't gone out yet. */
    private val serving = HashMap<Link, ArrayDeque<Long>>()

    private var wanted: Fetch? = null
    private var ready: Update? = null

    /** The newest version somebody has, or the one that's on its way or here already. */
    private fun show() = host.onChange(
        ready ?: wanted?.let { Update(it.build, (it.have.toFloat() / it.size).coerceIn(0f, 1f)) } ?: sources.values.maxOfOrNull { it.build }?.let { Update(it) },
    )

    /** Finds out what's here from before. */
    fun start() {
        io.execute {
            host.folder.mkdirs()
            val found = HashMap<String, Held>()
            var here: Update? = null
            for (f in host.folder.listFiles().orEmpty()) {
                val (kind, build) = NAME.matchEntire(f.name)?.destructured?.let { (k, b) -> k to (b.toIntOrNull() ?: 0) } ?: run {
                    // Left over from an earlier one.
                    f.deleteRecursively()
                    return@run null
                } ?: continue
                // What's installed by now isn't needed any more, and neither is an older one for something else.
                if (kind == me.kind && build <= me.build) f.delete()
                else if (f.extension != "part") {
                    // Nobody has needed it for a month.
                    if (System.currentTimeMillis() - f.lastModified() > 30L * 24 * 3600 * 1000) f.delete()
                    else if (kind == me.kind) if (me.real(f, build)) here = Update(build, 1f, f) else f.delete()
                    else if ((found[kind]?.build ?: 0) < build) {
                        found.put(kind, Held(build, f))?.file?.delete()
                    } else f.delete()
                }
            }
            me.own()?.let { found[me.kind] = Held(me.build, it) }
            main {
                held += found
                ready = ready ?: here
                tell()
                show()
            }
        }
    }

    // --- Who has what ----------------------------------------------------------------------

    /** How things stand with one of the connections, which [id] is for. */
    fun onLink(id: Any, link: Link?, state: LinkState) {
        if (state is LinkState.Ready && link != null) {
            if (links.put(id, link) !== link) main { if (links[id] === link) tell(link) }
        } else links.remove(id)?.let(::gone)
    }

    /** Tells [link] what's here, or everyone who's connected. */
    fun tell(link: Link? = null) {
        val text = JSONObject().put("k", me.kind).put("b", me.build)
            .put("h", JSONObject().apply { held.forEach { (kind, h) -> put(kind, JSONObject().put("b", h.build).put("s", h.size)) } }).toString()
        for (l in if (link == null) told.keys.toList() else listOf(link)) {
            if (told[l] != text && l.passUpdate(byteArrayOf(ABOUT) + text.toByteArray())) told[l] = text
        }
    }

    /** That one isn't connected any more. */
    private fun gone(link: Link) {
        told -= link
        serving -= link
        if (sources.remove(link) == null) return
        wanted?.let { w ->
            if (w.from === link) {
                w.from = null
                w.pull()
            }
        }
        show()
    }

    fun onMessage(link: Link, data: ByteArray) {
        if (data.isEmpty()) return
        when (data[0]) {
            ABOUT -> {
                val h = runCatching { JSONObject(String(data, 1, data.size - 1)).getJSONObject("h").optJSONObject(me.kind)?.let { Source(it.getInt("b"), it.getLong("s")) } }.getOrNull()
                if (h == null || h.build <= me.build || h.size !in 1..MOST) sources -= link else sources[link] = h
                wanted?.pull()
                show()
            }
            WANT -> if (data.size == 21) ByteBuffer.wrap(data, 1, 20).run { give(link, getInt(), getLong(), getInt(), getInt()) }
            PART -> if (data.size > 13) ByteBuffer.wrap(data, 1, 12).let { b -> wanted?.got(link, b.getInt(), b.getLong(), data) }
        }
    }

    // --- Passing one on --------------------------------------------------------------------

    /** Reads a piece for somebody who's paired, and only of what this device said it has. */
    private fun give(link: Link, build: Int, offset: Long, length: Int, code: Int) {
        val h = held.entries.firstOrNull { it.key.hashCode() == code && it.value.build == build }?.value ?: return
        // Nobody gets to fill up the memory here by asking for more than their connection can carry.
        val going = serving.getOrPut(link) { ArrayDeque() }
        val now = System.nanoTime() / 1_000_000
        while (going.isNotEmpty() && now - going.first() > 30_000) going.removeFirst()
        if (offset !in 0 until h.size || length !in 1..PIECE || going.size >= MOST_AT_ONCE) return
        going.addLast(now)
        io.execute {
            val part = runCatching {
                RandomAccessFile(h.file, "r").use { f ->
                    val n = minOf(length.toLong(), h.size - offset).toInt()
                    ByteArray(13 + n).also {
                        ByteBuffer.wrap(it).put(PART).putInt(build).putLong(offset)
                        f.seek(offset)
                        f.readFully(it, 13, n)
                    }
                }
            }.getOrNull()
            main {
                if (part == null || !link.passUpdate(part) { main { going.removeFirstOrNull() } }) going.removeFirstOrNull()
            }
        }
    }

    // --- Getting one -----------------------------------------------------------------------

    /** The person wants the newest one that somebody has, or to install the one that's here. */
    fun go() {
        ready?.let { r ->
            return io.execute {
                if (me.real(r.file!!, r.build)) main { me.install(r.file) } else {
                    r.file.delete()
                    main {
                        ready = null
                        host.say("That update was damaged, so Filex threw it away")
                        show()
                    }
                }
            }
        }
        if (wanted != null) return
        val best = sources.values.maxByOrNull { it.build } ?: return
        val f = Fetch(best.build, best.size)
        wanted = f
        show()
        io.execute {
            // One that was cut short goes on from where it stopped.
            host.folder.listFiles().orEmpty().forEach { if (it.extension == "part" && it != f.part) it.delete() }
            val have = f.part.length().takeIf { it <= f.size } ?: 0L.also { f.part.delete() }
            main {
                f.have = have
                f.asked = have
                f.open = true
                f.pull()
                f.watch()
            }
        }
    }

    private inner class Fetch(val build: Int, val size: Long) {
        val part = File(host.folder, "${me.kind}-$build.part")
        /** The pieces come and are written in order, so everything up to here is there. */
        var have = 0L
        var asked = 0L
        var open = false
        var from: Link? = null
        private var seen = -1L
        private var still = 0
        private val early = HashMap<Long, ByteArray>()

        fun pull() {
            if (!open || wanted !== this || have == size || !host.free) return
            val link = from?.takeIf { sources[it]?.let { s -> s.build == build && s.size == size } == true }
                ?: sources.entries.filter { it.value.build == build && it.value.size == size }.maxByOrNull { it.key.updatePiece }?.key ?: return
            if (link !== from) {
                from = link
                again()
            }
            val piece = link.updatePiece
            while (asked < size && asked - have < piece * AHEAD) {
                val n = minOf(piece.toLong(), size - asked).toInt()
                if (!link.passUpdate(ByteBuffer.allocate(21).put(WANT).putInt(build).putLong(asked).putInt(n).putInt(me.kind.hashCode()).array())) return
                asked += n
            }
        }

        fun got(link: Link, of: Int, offset: Long, data: ByteArray) {
            val n = data.size - 13
            if (link !== from || of != build || offset < have || offset + n > size || !open) return
            // One that went over Wi-Fi can be here before an earlier one that went over Bluetooth.
            if (offset > have) {
                if (early.size < AHEAD) early[offset] = data
                return
            }
            have += n
            val last = have == size
            io.execute {
                val ok = runCatching {
                    RandomAccessFile(part, "rw").use { f ->
                        f.seek(offset)
                        f.write(data, 13, n)
                    }
                }.isSuccess
                if (!ok) main { fail("There's no room for the update.") } else if (last) done()
            }
            early.remove(have)?.let { return got(link, of, have, it) }
            pull()
            show()
        }

        private fun again() {
            asked = have
            early.clear()
        }

        /** Asks again when nothing has come for a while, and waits while files are on their way. */
        fun watch(): Unit = host.later(3_000) {
            if (wanted !== this || have == size) return@later
            if (have != seen || !host.free) still = 0 else if (++still == 4) {
                if (from == null) host.say("The connection dropped. The update goes on when it's back.") else {
                    still = 0
                    again()
                }
            }
            seen = have
            pull()
            watch()
        }

        /** On a thread for files. */
        private fun done() {
            val file = file(me.kind, build)
            val real = part.length() == size && me.real(part, build) && (file.delete() || !file.exists()) && part.renameTo(file)
            if (!real) part.delete()
            main {
                if (wanted !== this) return@main
                wanted = null
                if (real) ready = Update(build, 1f, file) else {
                    // Not from there again, unless it says that it has something else.
                    from?.let { sources -= it }
                    host.say("That update was damaged, so Filex threw it away")
                }
                show()
            }
        }

        private fun fail(why: String) {
            if (wanted !== this) return
            wanted = null
            host.say(why)
            show()
        }
    }

    // --- Being given them ------------------------------------------------------------------

    /**
     * Takes in what a build of Filex offers for every kind of device, to pass them on from here. [done] hears on the main
     * thread whether there was anything new, or null when they aren't real.
     */
    fun take(open: () -> InputStream, done: (Boolean?) -> Unit) = io.execute {
        val got = runCatching { unpack(open) }.getOrNull()
        main {
            var new = false
            for ((kind, h) in got.orEmpty()) {
                val mine = kind == me.kind
                val before = if (mine) ready?.build ?: me.build else held[kind]?.build ?: 0
                val old = if (mine) ready?.file else held[kind]?.file
                // The same one again has taken the place of the one that was there.
                if (h.build == before && h.file == old) continue
                if (h.build <= before) {
                    io.execute { h.file.delete() }
                    continue
                }
                if (mine) {
                    wanted = null
                    ready = Update(h.build, 1f, h.file)
                } else {
                    held[kind] = h
                }
                if (old != null) io.execute { old.delete() }
                new = true
            }
            tell()
            show()
            done(if (got.isNullOrEmpty()) null else new)
        }
    }

    private fun unpack(open: () -> InputStream): Map<String, Held> {
        val raw = File(host.folder, "raw").apply { deleteRecursively(); mkdirs() }
        try {
            ZipInputStream(open().buffered(1 shl 16)).use { zip ->
                while (true) {
                    val name = (zip.nextEntry ?: break).name
                    if (name !in INSIDE) continue
                    File(raw, name).outputStream().use { out ->
                        val buffer = ByteArray(1 shl 18)
                        var total = 0L
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > MOST) throw IOException("too big")
                            out.write(buffer, 0, n)
                        }
                    }
                }
            }
            val all = HashMap<String, Held>()
            val now = System.currentTimeMillis()
            for (f in raw.listFiles().orEmpty().filter { it.extension != "seal" }) {
                val beside = File(raw, "${f.name}.seal")
                val seal = (if (beside.exists()) Seal.read(beside.readBytes(), me.key)?.takeIf { it.size == f.length() && it.fits(f) } else Seal.of(f, me.key)) ?: continue
                if ((all[seal.kind]?.build ?: 0) >= seal.build) continue
                val to = file(seal.kind, seal.build)
                to.delete()
                f.setLastModified(now)
                if (NAME.matches(to.name) && f.renameTo(to)) all.put(seal.kind, Held(seal.build, to))?.file?.delete()
            }
            return all
        } finally {
            raw.deleteRecursively()
        }
    }

    private fun file(kind: String, build: Int) = File(host.folder, "$kind-$build.${if (kind == "android") "apk" else "msi"}")

    companion object {
        private const val ABOUT: Byte = 1
        private const val WANT: Byte = 2
        private const val PART: Byte = 3
        private const val PIECE = 256 * 1024
        /** How many pieces are asked for before the first one has come. */
        private const val AHEAD = 8
        private const val MOST_AT_ONCE = 24
        /** No version of Filex is anywhere near this big. */
        private const val MOST = 400_000_000L
        private val NAME = Regex("(android|win-x64|win-arm64)-(\\d{1,7})\\.(apk|msi|part)")
        private val INSIDE = setOf("Filex.apk", "Filex.apk.seal", "Filex-Setup.msi", "Filex-Setup-ARM.msi")

        /** What to say after [take]. */
        fun words(new: Boolean?) = when (new) {
            null -> "That isn't a real Filex download"
            true -> "Your other devices can update from here now"
            false -> "Nothing in there is newer than this"
        }

        /** Whether something is probably the download with every kind in it. */
        fun looksLike(name: String) = Regex("Filex-all.*\\.zip", RegexOption.IGNORE_CASE).matches(name)
    }
}

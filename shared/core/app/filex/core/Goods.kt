package app.filex.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService

/** Something other than text that was copied: a picture, or files, each with the folder it's in. */
class Goods(val picture: Boolean, val files: List<Good>)

class Good(val name: String, val dir: String, val size: Long, val open: () -> InputStream)

/**
 * Takes pictures and files that were copied to the clipboards of the devices nearby. Only the latest one matters, so a new
 * one takes the place of one that's still on its way. Runs on the main thread, apart from reading and writing.
 */
class Carrier(
    /** Where they stay for as long as they're on the clipboard. */
    private val folder: File,
    private val io: ExecutorService,
    private val main: (() -> Unit) -> Unit,
    /** Whether [link] may put something on the clipboard here, and how much there's room for. */
    private val takes: (link: Link) -> Boolean,
    private val room: () -> Long,
    /** What a name has to be here. */
    private val safe: (String) -> String = Protocol::safeName,
    private val onArrived: (link: Link, picture: Boolean, files: List<File>, top: List<File>) -> Unit,
) {
    private var number = 0
    private val sending = HashMap<Link, Int>()
    private val getting = HashMap<Link, Getting>()

    private class Getting(val id: Int, val picture: Boolean, val folder: File, val files: List<Pair<File, Long>>) {
        var at = 0
        var have = 0L
        var failed = false
    }

    fun start() = io.execute {
        val old = System.currentTimeMillis() - 24 * 3600 * 1000
        folder.listFiles().orEmpty().filter { it.lastModified() < old }.forEach { it.deleteRecursively() }
    }

    fun send(goods: Goods, to: List<Link>) {
        if (goods.files.isEmpty() || goods.files.size > MOST_FILES || goods.files.sumOf { it.size } > MOST) return
        val id = ++number
        val about = JSONObject().put("p", goods.picture).put("f", JSONArray(goods.files.map { JSONObject().put("n", it.name).put("d", it.dir).put("s", it.size) })).toString().toByteArray()
        if (about.size > 800_000) return
        for (link in to) if (link.passGoods(head(ABOUT, id) + about)) {
            sending[link] = id
            Sender(link, id, goods).run { repeat(AHEAD) { next() } }
        }
    }

    /** Reads one piece at a time, and never more than a few before they've gone out. */
    private inner class Sender(val link: Link, val id: Int, val goods: Goods) {
        private var at = 0
        private var left = 0L
        private var from: InputStream? = null
        private var over = false

        fun next(): Unit = io.execute {
            if (over) return@execute
            val piece = runCatching { read() }
            val bytes = piece.getOrNull()
            if (bytes == null) end()
            main {
                if (sending[link] != id) return@main io.execute(::end)
                if (piece.isFailure) link.passGoods(head(STOP, id))
                if (bytes != null) link.passGoods(head(PIECE, id) + bytes) { next() } else sending -= link
            }
        }

        private fun end() {
            over = true
            runCatching { from?.close() }
        }

        private fun read(): ByteArray? {
            while (left == 0L) {
                from?.close()
                val f = goods.files.getOrNull(at++) ?: return null
                from = f.open()
                left = f.size
            }
            val bytes = ByteArray(minOf(left, SIZE.toLong()).toInt())
            var n = 0
            while (n < bytes.size) n += from!!.read(bytes, n, bytes.size - n).also { if (it < 0) throw IOException("it's shorter now") }
            left -= n
            return bytes
        }
    }

    fun gone(link: Link) {
        sending -= link
        getting.remove(link)?.let(::drop)
    }

    private fun drop(g: Getting) = io.execute { g.folder.deleteRecursively() }

    fun onMessage(link: Link, data: ByteArray) {
        if (data.size < 5) return
        val id = ByteBuffer.wrap(data, 1, 4).getInt()
        when (data[0]) {
            ABOUT -> {
                getting.remove(link)?.let(::drop)
                if (!takes(link)) return
                val g = runCatching { read(id, String(data, 5, data.size - 5)) }.getOrNull() ?: return
                getting[link] = g
                io.execute { g.failed = runCatching { g.files.forEach { (f, _) -> f.parentFile.mkdirs(); check(f.createNewFile()) } }.isFailure }
                if (g.files.all { it.second == 0L }) done(link, g)
            }
            PIECE -> getting[link]?.takeIf { it.id == id }?.let { g -> put(link, g, data) }
            STOP -> getting[link]?.takeIf { it.id == id }?.let { gone(link) }
        }
    }

    private fun read(id: Int, text: String): Getting? {
        val j = JSONObject(text)
        val all = j.getJSONArray("f")
        if (all.length() !in 1..MOST_FILES) return null
        val at = File(folder, "${System.nanoTime()}")
        val taken = HashSet<String>()
        val files = List(all.length()) {
            val f = all.getJSONObject(it)
            val size = f.getLong("s")
            if (size < 0) return null
            val dir = Protocol.safePath(f.optString("d")).split('/').filter(String::isNotEmpty).joinToString("/", transform = safe)
            val name = safe(f.getString("n"))
            val to = File(if (dir.isEmpty()) at else File(at, dir), name)
            if (!to.canonicalPath.startsWith(at.canonicalPath + File.separator) || !taken.add(to.path.lowercase())) return null
            to to size
        }
        if (files.sumOf { it.second } > minOf(MOST, room())) return null
        return Getting(id, j.optBoolean("p") && files.size == 1, at, files)
    }

    private fun put(link: Link, g: Getting, data: ByteArray) {
        while (g.at < g.files.size && g.have == g.files[g.at].second) {
            g.at++
            g.have = 0
        }
        val (file, size) = g.files.getOrNull(g.at) ?: return
        val n = data.size - 5
        if (g.have + n > size) return gone(link)
        g.have += n
        io.execute { if (!g.failed) g.failed = runCatching { java.io.FileOutputStream(file, true).use { it.write(data, 5, n) } }.isFailure }
        if (g.have == size && g.files.drop(g.at + 1).all { it.second == 0L }) done(link, g)
    }

    private fun done(link: Link, g: Getting) {
        getting -= link
        val keep = getting.values.map { it.folder } + g.folder
        io.execute {
            if (g.failed || g.files.any { (f, size) -> f.length() != size }) return@execute Unit.also { g.folder.deleteRecursively() }
            // What was on the clipboard before isn't any more, but the last one may still be on its way into a folder.
            folder.listFiles().orEmpty().filter { it !in keep }.sortedByDescending { it.lastModified() }.drop(1).forEach { it.deleteRecursively() }
            val top = g.folder.listFiles().orEmpty().sortedBy { it.name }
            main { onArrived(link, g.picture, g.files.map { it.first }, top) }
        }
    }

    private fun head(kind: Byte, id: Int) = ByteBuffer.allocate(5).put(kind).putInt(id).array()

    companion object {
        private const val ABOUT: Byte = 1
        private const val PIECE: Byte = 2
        private const val STOP: Byte = 3
        private const val SIZE = 128 * 1024
        private const val AHEAD = 4
        const val MOST_FILES = 1_000
        /** Anything bigger goes the usual way, or copying a folder to move it on one computer would fill up all the others. */
        const val MOST = 100_000_000L

        fun picture(png: ByteArray, name: String) = Goods(true, listOf(Good(name, "", png.size.toLong()) { png.inputStream() }))

        /** Everything in [copied], or null when it's too much or there's nothing in it. */
        fun files(copied: List<File>): Goods? {
            val all = ArrayList<Good>()
            var total = 0L
            for (root in copied) for (f in root.walkTopDown()) {
                if (!f.isFile || !f.canRead()) continue
                total += f.length()
                if (total > MOST || all.size >= MOST_FILES) return null
                all += Good(f.name, if (f == root) "" else f.parentFile.relativeTo(root.absoluteFile.parentFile ?: return null).invariantSeparatorsPath, f.length(), f::inputStream)
            }
            return if (all.isEmpty()) null else Goods(false, all)
        }
    }
}

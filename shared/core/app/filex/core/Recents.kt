package app.filex.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A file that arrived. [ref] is where it is, [dir] the folder that it came in, if any, and [where] what people call the place it's in. */
data class Kept(val ref: String, val name: String, val mime: String = "", val dir: String = "", val where: String = "")

/** What someone sent in one go, and when that was. Only the first ones of very many are in [files]. */
data class Recent(val from: String, val at: Long, val files: List<Kept>, val count: Int = files.size)

/** Remembers what arrived lately, on this device only. The files themselves are never touched. Used from one thread, and [write] can be another. */
class Recents(private val file: File, private val write: (() -> Unit) -> Unit = { it() }, private val clock: () -> Long = System::currentTimeMillis) {
    /** The newest first. */
    var all: List<Recent> = read()
        private set
    /** What's still arriving, by who it's from. */
    private val coming = HashMap<String, Recent>()

    fun add(who: String, name: String, f: Kept) {
        val r = coming[who] ?: Recent(name, clock(), emptyList(), 0)
        coming[who] = r.copy(at = clock(), files = if (r.files.size < EACH) r.files + f else r.files, count = r.count + 1)
    }

    /** That was all of it. */
    fun end(who: String) {
        val r = coming.remove(who) ?: return
        set((listOf(r) + all).take(MOST))
    }

    /** Files that are somewhere else now. */
    fun moved(to: Map<String, Kept>) {
        fun Recent.now() = copy(files = files.map { to[it.ref] ?: it })
        coming.entries.forEach { it.setValue(it.value.now()) }
        set(all.map { it.now() })
    }

    fun clear() = set(emptyList())

    private fun set(new: List<Recent>) {
        if (new == all) return
        all = new
        write { runCatching { save(new) } }
    }

    private fun save(all: List<Recent>) {
        val text = JSONArray(all.map { r ->
            JSONObject().put("from", r.from).put("at", r.at).put("n", r.count)
                .put("files", JSONArray(r.files.map { JSONArray(listOf(it.ref, it.name, it.mime, it.dir, it.where)) }))
        }).toString()
        val fresh = File(file.path + ".new")
        fresh.writeText(text)
        Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    /** Nothing, when it can't be read. It's only a list. */
    private fun read(): List<Recent> = runCatching {
        val a = JSONArray(file.readText())
        List(a.length()) { a.getJSONObject(it) }.map { r ->
            val files = r.getJSONArray("files")
            Recent(
                r.getString("from"), r.getLong("at"),
                List(files.length()) { files.getJSONArray(it) }.map { f -> Kept(f.getString(0), f.getString(1), f.getString(2), f.getString(3), f.getString(4)) },
                r.getInt("n"),
            )
        }
    }.getOrDefault(emptyList())

    private companion object {
        const val MOST = 30
        const val EACH = 200
    }
}

package app.filex

import app.filex.core.OutFile
import app.filex.core.Stage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** How files that were chosen can be found again later, after a restart. */
interface Refs {
    fun write(ref: Any): String
    fun read(text: String): Any
    /** Whether it can still be opened. */
    fun there(ref: Any): Boolean
    fun open(ref: Any): InputStream?
    /** Makes sure that they can be opened for as long as it takes. Gives back those where that isn't possible. */
    fun hold(refs: List<Any>): List<Any>
    /** They aren't needed any more, apart from those that [others] still need. */
    fun letGo(refs: List<Any>, others: Set<Any>)
}

/** Files on a computer stay where they are. */
object FileRefs : Refs {
    override fun write(ref: Any) = (ref as File).absolutePath
    override fun read(text: String) = File(text)
    override fun there(ref: Any) = (ref as File).isFile
    override fun open(ref: Any) = (ref as File).inputStream()
    override fun hold(refs: List<Any>) = emptyList<Any>()
    override fun letGo(refs: List<Any>, others: Set<Any>) = Unit
}

/**
 * Remembers in [dir] what is waiting for whom, so that it still goes after Filex or the device was shut down.
 * Each person has a list. Next to the lists, each parcel can have a folder, with its previews, and with copies
 * of what could only be opened for the moment, like what another app has shared.
 *
 * Only for one thread, apart from [has].
 */
class Shelf(private val dir: File, private val refs: Refs, private val room: () -> Long = { dir.apply { mkdirs() }.usableSpace }) {
    private val held = HashMap<String, List<Any>>()

    private fun list(peer: String) = File(dir, "$peer.json")
    private fun box(id: String) = File(dir, id)

    /** Whether anything is waiting for this person. */
    fun has(peer: String) = list(peer).isFile

    fun load(peer: String): List<Parcel> {
        if (!has(peer)) return emptyList()
        val parcels = runCatching {
            val all = JSONObject(list(peer).readText()).getJSONArray("parcels")
            List(all.length()) { read(all.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        for (p in parcels) held[p.id] = p.files.map { it.ref }
        // What was deleted or moved since can't be sent any more.
        val good = parcels.mapNotNull { p ->
            val there = p.files.filter { runCatching { refs.there(it.ref) }.getOrDefault(false) }
            if (there.isEmpty()) null.also { drop(p.id) } else p.also { if (there.size < p.files.size) p.files = there }
        }
        if (good.isEmpty()) list(peer).delete()
        return good
    }

    /** Everything that isn't on a list of [peers] is left over from something that was cut short. */
    fun tidy(peers: Collection<String>) {
        val lists = peers.map { list(it).name }
        dir.listFiles { f -> f.isFile && f.name !in lists }?.forEach { it.delete() }
        dir.listFiles { f -> f.isDirectory && f.name !in held }?.forEach { it.deleteRecursively() }
    }

    /** Gives the files in a form that lasts, or null if there's no room for that. */
    fun keep(id: String, files: List<OutFile>, previews: Map<Int, ByteArray>): List<OutFile>? = try {
        val loose = refs.hold(files.map { it.ref }.distinct()).toSet()
        val copies = files.filter { it.ref in loose }.distinctBy { it.ref }
        if (copies.isNotEmpty() && copies.sumOf { it.size } > room() - SPARE) throw IOException("no room")
        val box = box(id).apply { mkdirs() }
        previews.forEach { (i, image) -> File(box, "$i$PREVIEW").writeBytes(image) }
        val kept = HashMap<Any, File>()
        // Opened together, because closing the app takes the access away, but not from what is open already.
        copies.withIndex().chunked(500).forEach { part ->
            val open = part.map { (i, f) -> Triple(f, File(box, "$i"), refs.open(f.ref)) }
            try {
                for ((f, to, from) in open) {
                    val n = (from ?: throw IOException("can't open")).use { i -> to.outputStream().use { i.copyTo(it, 1 shl 18) } }
                    if (n != f.size) throw IOException("cut short")
                    kept[f.ref] = to
                }
            } finally {
                open.forEach { runCatching { it.third?.close() } }
            }
        }
        files.map { f -> kept[f.ref]?.let { f.copy(ref = it) } ?: f }.also { all -> held[id] = all.map { it.ref } }
    } catch (_: Exception) {
        held[id] = files.map { it.ref }
        drop(id)
        null
    }

    /** It has arrived, or isn't wanted any more. */
    fun drop(id: String) {
        val gone = held.remove(id)
        box(id).deleteRecursively()
        if (gone != null) refs.letGo(gone.filter { !inHere(it) }.distinct(), held.values.flatten().toSet())
    }

    private fun inHere(ref: Any) = ref is File && ref.path.startsWith(dir.path + File.separator)

    fun save(peer: String, parcels: List<Parcel>) {
        val to = list(peer)
        if (parcels.isEmpty()) {
            to.delete()
            return
        }
        dir.mkdirs()
        val new = File(dir, "$peer.new")
        new.writeText(JSONObject().put("parcels", JSONArray(parcels.map(::write))).toString())
        // All or nothing, even if the power goes just now.
        Files.move(new.toPath(), to.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    private fun write(p: Parcel): JSONObject {
        val stage = JSONObject().put("n", p.stage.count).put("z", p.stage.bytes).put("glow", JSONArray(p.stage.glow))
            .put("items", JSONArray(p.stage.items.map { JSONObject().put("n", it.name).put("m", it.mime).put("c", it.count) }))
        val files = p.files.map { f ->
            // A copy goes by its place in here, because the folder itself could move.
            val ref = if (inHere(f.ref)) "$COPY${p.id}/${(f.ref as File).name}" else refs.write(f.ref)
            JSONObject().put("r", ref).put("n", f.name).put("m", f.mime).put("z", f.size).put("d", f.dir).put("al", f.album).put("t", f.tag)
        }
        return JSONObject().put("id", p.id).put("stage", stage).put("files", JSONArray(files))
    }

    private fun read(j: JSONObject): Parcel {
        val id = j.getString("id")
        require(id.all { it in '0'..'9' || it in 'a'..'f' })
        fun JSONArray.objects() = List(length()) { getJSONObject(it) }
        val files = j.getJSONArray("files").objects().map { f ->
            val r = f.getString("r")
            val ref = if (r.startsWith(COPY)) File(box(id), r.substringAfterLast('/')) else refs.read(r)
            OutFile(ref, f.getString("n"), f.getString("m"), f.getLong("z"), f.getString("d"), f.getBoolean("al"), f.getLong("t"))
        }
        val s = j.getJSONObject("stage")
        val stage = Stage(
            s.getInt("n"), s.getLong("z"), s.getJSONArray("items").objects().map { Stage.Item(it.getString("n"), it.getString("m"), it.getInt("c")) },
            s.getJSONArray("glow").let { g -> List(g.length()) { g.getInt(it) } },
        )
        val previews = box(id).listFiles { f -> f.name.endsWith(PREVIEW) }.orEmpty().associate { it.name.removeSuffix(PREVIEW).toInt() to it.readBytes() }
        return Parcel(files, stage, previews, id)
    }

    private companion object {
        const val PREVIEW = ".jpg"
        /** No path and no address starts like this. */
        const val COPY = "copy|"
        /** Copies never fill up the last bit of the storage. */
        const val SPARE = 500_000_000L
    }
}

package app.filex

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import app.filex.core.FOLDER
import app.filex.core.Msg
import app.filex.core.NOT_WORTH_SENDING
import java.io.InputStream

/** What arrives, sorted by where people keep it. Each kind can have a folder of its own. */
enum class Kind(val title: String, val noun: String, val usual: String, val start: String) {
    MUSIC("Music", "music", "Music/Filex", "Music"),
    PICTURES("Photos and videos", "photos and videos", "Pictures and Movies", "Pictures"),
    FILES("Files and folders", "files", "Download/Filex", "Documents");

    companion object {
        fun of(meta: Msg.Meta) = when {
            meta.dir.isNotEmpty() -> if (meta.album) MUSIC else FILES
            meta.mime.startsWith("audio/") -> MUSIC
            meta.mime.startsWith("image/") || meta.mime.startsWith("video/") -> PICTURES
            else -> FILES
        }
    }
}

/** A file or folder inside a folder that the person picked. [size] is negative when it isn't known. */
data class Doc(val id: String, val name: String, val mime: String, val size: Long) {
    val isFolder get() = mime == FOLDER
}

/** What can be done inside a picked folder. Any of these can throw, for example when a memory card is taken out. */
interface Docs {
    fun list(folder: String): List<Doc>
    fun create(folder: String, name: String, mime: String): Doc?
    /** Returns how many bytes were written. */
    fun write(doc: Doc, from: InputStream): Long
    fun delete(doc: Doc)
}

/** Every file in [folder] and the folders inside it, with the path that leads there, starting with [name]. */
fun Docs.files(folder: String, name: String, most: Int): List<Pair<Doc, String>> {
    val found = ArrayList<Pair<Doc, String>>()
    fun look(id: String, dir: String, depth: Int) {
        val inside = list(id).sortedBy { it.name.lowercase() }
        for (d in inside) if (!d.isFolder && d.name.lowercase() !in NOT_WORTH_SENDING && found.size < most) found += d to dir
        if (depth < DEEPEST) for (d in inside) if (d.isFolder && found.size < most) look(d.id, "$dir/${d.name}", depth + 1)
    }
    look(folder, name, 1)
    return found
}

private const val DEEPEST = 12

/** A folder that the person picked for things to be saved in. */
class Place(private val docs: Docs, private val root: String) {
    private val folders = HashMap<String, String>()
    private val names = HashMap<String, HashSet<String>>()

    /** Why something couldn't be saved here. */
    var problem: Throwable? = null
        private set

    /** Saves a file in [dir] inside this folder, never over another one. Null when that didn't work. */
    @Synchronized
    fun put(name: String, dir: String, size: Long, open: () -> InputStream): Doc? = runCatching {
        val folder = folder(dir) ?: return null
        val taken = names(folder)
        val doc = docs.create(folder, free(name, taken), ANY) ?: return null
        val written = runCatching { open().use { docs.write(doc, it) } }.onFailure { problem = it }.getOrNull()
        if (written == null || size >= 0 && written != size) {
            runCatching { docs.delete(doc) }
            return null
        }
        taken += doc.name.lowercase()
        doc
    }.onFailure { problem = it }.getOrNull()

    /** Finds the way to [dir], and makes the folders that aren't there yet. An album that is there gets the rest. */
    private fun folder(dir: String): String? {
        if (dir.isEmpty()) return root
        folders[dir.lowercase()]?.let { return it }
        val parent = folder(dir.substringBeforeLast('/', "")) ?: return null
        val name = dir.substringAfterLast('/')
        val id = docs.list(parent).firstOrNull { it.isFolder && it.name.equals(name, ignoreCase = true) }?.id
            ?: docs.create(parent, free(name, names(parent)), FOLDER)?.id ?: return null
        folders[dir.lowercase()] = id
        return id
    }

    private fun names(folder: String) = names.getOrPut(folder) { docs.list(folder).mapTo(HashSet()) { it.name.lowercase() } }

    private fun free(name: String, taken: Set<String>): String {
        if (name.lowercase() !in taken) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        return generateSequence(1) { it + 1 }.map { "${name.take(dot)} ($it)${name.drop(dot)}" }.first { it.lowercase() !in taken }
    }

    private companion object {
        /** Android puts an ending on names that don't match their type. With this one it leaves them alone. */
        const val ANY = "application/octet-stream"
    }
}

/** [Docs] for a folder picked in Android's own file picker. */
class TreeDocs(private val resolver: ContentResolver, private val tree: Uri) : Docs {
    val root: String = DocumentsContract.getTreeDocumentId(tree)

    fun uri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    fun name() = read(uri(root)).firstOrNull()?.name

    override fun list(folder: String) = read(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder))

    private fun read(uri: Uri): List<Doc> {
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
        val all = ArrayList<Doc>()
        (resolver.query(uri, columns, null, null, null) ?: throw java.io.IOException("can't look inside")).use { c ->
            while (c.moveToNext()) {
                all += Doc(c.getString(0), c.getString(1) ?: continue, c.getString(2) ?: "application/octet-stream", if (c.isNull(3)) -1 else c.getLong(3))
            }
        }
        return all
    }

    override fun create(folder: String, name: String, mime: String) =
        DocumentsContract.createDocument(resolver, uri(folder), mime, name)?.let { Doc(DocumentsContract.getDocumentId(it), name, mime, 0) }

    override fun write(doc: Doc, from: InputStream) =
        (resolver.openOutputStream(uri(doc.id), "w") ?: throw java.io.IOException("can't write")).use { from.copyTo(it, 1 shl 18) }

    override fun delete(doc: Doc) {
        DocumentsContract.deleteDocument(resolver, uri(doc.id))
    }

    companion object {
        /** What people call the folder, like "Music/Albums". */
        fun label(tree: Uri): String {
            val (where, path) = DocumentsContract.getTreeDocumentId(tree).let { it.substringBefore(':') to it.substringAfter(':', "") }
            return if (where == "primary") path.ifEmpty { "this phone" } else if (path.isEmpty()) "the memory card" else path
        }

        /** Where the file picker opens. */
        fun start(folder: String): Uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$folder")
    }
}

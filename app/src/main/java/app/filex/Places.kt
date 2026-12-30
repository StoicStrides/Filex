package app.filex

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import app.filex.Storage.Companion.date
import app.filex.Storage.Companion.firm
import app.filex.core.Fresh
import app.filex.core.FOLDER
import app.filex.core.Handshake
import app.filex.core.Msg
import app.filex.core.NOT_WORTH_SENDING
import app.filex.core.Protocol
import app.filex.core.Spot
import app.filex.core.Twice
import app.filex.core.numbered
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

/** A folder that the person added, for others to pick for what they send. */
data class Own(val spot: Spot, val folder: Uri, val twice: Twice = Twice.BOTH) {
    companion object {
        const val MOST = 30
        fun of(folder: Uri) = Own(Spot(Protocol.hex(Handshake.random(4)), name(TreeDocs.label(folder).substringAfterLast('/'))), folder)
        fun name(raw: String) = raw.filterNot(Char::isISOControl).trim().take(40)
    }
}

/** A file or folder inside a folder that the person picked. [size] is negative when it isn't known. */
data class Doc(val id: String, val name: String, val mime: String, val size: Long, val time: Long = 0) {
    val isFolder get() = mime == FOLDER
}

/** What can be done inside a picked folder. Any of these can throw, for example when a memory card is taken out. */
interface Docs {
    fun list(folder: String): List<Doc>
    fun create(folder: String, name: String, mime: String): Doc?
    /** Returns how many bytes were written. */
    fun write(doc: Doc, from: InputStream): Long
    fun delete(doc: Doc)
    /** Gives it another name. Null where that isn't possible. */
    fun rename(doc: Doc, name: String): Doc? = null
    /** Gives it the date that it had on the other device, in milliseconds since 1970. */
    fun date(doc: Doc, time: Long) = Unit
    /** Waits until all of it is really there, even if the power goes. */
    fun firm(doc: Doc) = Unit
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

private const val DEEPEST = 60

/** A folder that the person picked for things to be saved in. */
class Place(private val docs: Docs, private val root: String) {
    private val folders = HashMap<String, String>()
    /** What's in a folder, by its name in lower case. */
    private val names = HashMap<String, HashMap<String, Doc>>()

    /** Why something couldn't be saved here. */
    var problem: Throwable? = null
        private set

    /**
     * Saves a file in [dir] inside this folder. With [over], it replaces one with the same name, unless that came along with it.
     * Null when that didn't work.
     */
    @Synchronized
    fun put(name: String, dir: String, size: Long, time: Long = 0, over: Fresh? = null, open: () -> InputStream): Doc? = runCatching {
        val folder = folder(dir) ?: return null
        val taken = names(folder)
        val free = free(name, taken.keys)
        val old = taken[name.lowercase()]?.takeIf { over != null && !it.isFolder && it.id !in over }
        fun write(name: String): Doc? {
            val doc = docs.create(folder, name, ANY) ?: return null
            val written = runCatching { open().use { docs.write(doc, it) } }.onFailure { problem = it }.getOrNull()
            if (written != null && (size < 0 || written == size)) {
                if (time > 0) runCatching { docs.date(doc, time) }
                return doc
            }
            runCatching { docs.delete(doc) }
            return null
        }
        // It only gets its name once all of it is there, in case this phone goes off in the middle.
        val doc = (if (renames) write("$HALF$RUN-${++count}$PART") ?: return null else null)?.let { half ->
            old?.let { replace(half, it, name, free, taken) } ?: runCatching { docs.rename(half, free) }.getOrNull() ?: null.also {
                renames = false
                runCatching { docs.delete(half) }
            }
        } ?: write(free) ?: return null
        taken[doc.name.lowercase()] = doc
        over?.plusAssign(doc.id)
        doc
    }.onFailure { problem = it }.getOrNull()

    /**
     * Puts [half] in the place of [old], which goes under another name until that has worked. Whatever happens in between, at
     * least one of them is there in one piece. Null when it can't be, and then both stay.
     */
    private fun replace(half: Doc, old: Doc, name: String, free: String, taken: HashMap<String, Doc>): Doc? {
        val aside = runCatching { docs.firm(half); docs.rename(old, free) }.getOrNull() ?: return null
        val doc = runCatching { docs.rename(half, name) }.getOrNull()
        if (doc == null) {
            val back = runCatching { docs.rename(aside, old.name) }.getOrNull()
            // What comes next needs another name then.
            if (back == null) { taken[free.lowercase()] = aside; taken -= name.lowercase() }
            return null
        }
        if (runCatching { docs.delete(aside) }.isFailure) taken[free.lowercase()] = aside
        return doc
    }

    /** Not every place that can be picked lets files be renamed, like some in the cloud. */
    private var renames = true
    private var count = 0

    /** The files that are there already with this name and size, unless it's [exact] also under a number because another one has the name. */
    @Synchronized
    fun find(name: String, dir: String, size: Long, exact: Boolean = false): List<Doc> = runCatching {
        var at = root
        for (step in dir.split('/').filter(String::isNotEmpty)) at = inside(at).values.firstOrNull { it.isFolder && it.name.equals(step, ignoreCase = true) }?.id ?: return emptyList()
        val all = inside(at)
        numbered(name).take(if (exact) 1 else Int.MAX_VALUE).map { all[it.lowercase()] }.takeWhile { it != null }.filterNotNull().filter { !it.isFolder && it.size == size }.toList()
    }.getOrDefault(emptyList())

    private val looked = HashMap<String, Map<String, Doc>>()
    private fun inside(folder: String) = looked.getOrPut(folder) { docs.list(folder).associateBy { it.name.lowercase() } }

    /** Finds the way to [dir], and makes the folders that aren't there yet. An album that is there gets the rest. */
    private fun folder(dir: String): String? {
        if (dir.isEmpty()) return root
        folders[dir.lowercase()]?.let { return it }
        val parent = folder(dir.substringBeforeLast('/', "")) ?: return null
        val name = dir.substringAfterLast('/')
        val id = docs.list(parent).firstOrNull { it.isFolder && it.name.equals(name, ignoreCase = true) }?.id
            ?: docs.create(parent, free(name, names(parent).keys), FOLDER)?.id ?: return null
        folders[dir.lowercase()] = id
        return id
    }

    private fun names(folder: String) = names.getOrPut(folder) { 
        // What was cut short when Filex or the phone went off isn't worth keeping.
        val (halves, whole) = docs.list(folder).partition { it.name.startsWith(HALF) && it.name.endsWith(PART) && RUN !in it.name }
        halves.forEach { runCatching { docs.delete(it) } }
        whole.associateByTo(HashMap()) { it.name.lowercase() }
    }

    private fun free(name: String, taken: Set<String>): String {
        return numbered(name).first { it.lowercase() !in taken }
    }

    companion object {
        /** Android puts an ending on names that don't match their type. With this one it leaves them alone. */
        private const val ANY = "application/octet-stream"

        /** What a file is called while it's being saved, with a number that changes each time Filex starts. */
        private const val HALF = "filex-"
        private const val PART = ".part"
        private val RUN = Protocol.hex(Handshake.random(4))
    }
}

/** [Docs] for a folder picked in Android's own file picker. */
class TreeDocs(private val resolver: ContentResolver, private val tree: Uri) : Docs {
    val root: String = DocumentsContract.getTreeDocumentId(tree)

    fun uri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    fun name() = read(uri(root)).firstOrNull()?.name

    override fun list(folder: String) = read(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder))

    private fun read(uri: Uri): List<Doc> {
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        val all = ArrayList<Doc>()
        (resolver.query(uri, columns, null, null) ?: throw java.io.IOException("can't look inside")).use { c ->
            while (c.moveToNext()) {
                all += Doc(c.getString(0), c.getString(1) ?: continue, c.getString(2) ?: "application/octet-stream", if (c.isNull(3)) -1 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4))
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

    override fun rename(doc: Doc, name: String) = DocumentsContract.renameDocument(resolver, uri(doc.id), name)?.let { doc.copy(id = DocumentsContract.getDocumentId(it), name = name) }

    override fun date(doc: Doc, time: Long) = resolver.date(uri(doc.id), time)
    override fun firm(doc: Doc) = resolver.firm(uri(doc.id))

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

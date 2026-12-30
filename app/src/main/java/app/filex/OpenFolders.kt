package app.filex

import android.content.ContentResolver
import android.net.Uri
import app.filex.core.Entry
import app.filex.core.MOST_FILES_AT_ONCE
import app.filex.core.NOT_WORTH_SENDING
import app.filex.core.OutFile
import app.filex.core.Shared
import app.filex.core.Shelves
import app.filex.core.asFiles
import app.filex.core.asFolder
import java.io.IOException

/** The folders on this phone that others can get files from. Android itself keeps Filex inside them. */
class OpenFolders(private val mayGet: (String) -> Boolean, private val folders: () -> List<Pair<Shared, Uri>>, private val docs: (Uri) -> Docs, private val file: (Docs, Doc, String) -> OutFile?) : Shelves {
    constructor(prefs: Prefs, resolver: ContentResolver, describe: (Uri) -> OutFile?) : this(prefs::mayGet, prefs::shared, { TreeDocs(resolver, it) }, { docs, d, dir ->
        val uri = (docs as TreeDocs).uri(d.id)
        if (d.size >= 0) OutFile(uri, d.name, d.mime, d.size, dir) else describe(uri)?.copy(dir = dir)
    })

    override fun shared(peer: String) = if (mayGet(peer)) folders().map { it.first } else emptyList()

    override fun list(id: String, path: List<String>) = inside(open(id), id, path).map { Entry(it.name, it.size.coerceAtLeast(0), it.time, it.isFolder) }

    override fun collect(id: String, path: List<String>, names: Set<String>): List<OutFile> {
        val docs = open(id)
        val picked = inside(docs, id, path).filter { it.name in names }
        // Something that was there when they looked is gone, so what they'd get isn't what they picked.
        if (picked.mapTo(HashSet()) { it.name } != names) throw IOException("not there any more")
        return picked.sortedBy { it.name.lowercase() }.fold(emptyList()) { all, d ->
            all + if (d.isFolder) docs.files(d.id, d.name, MOST_FILES_AT_ONCE + 1).mapNotNull { (f, dir) -> file(docs, f, dir) }.asFolder(all)
            else listOfNotNull(file(docs, d, "")).asFiles(all)
        }
    }

    private fun open(id: String) = docs(folders().first { it.first.id == id }.second)

    /** Goes there one step at a time, and only by names that are in the list. */
    private fun inside(docs: Docs, id: String, path: List<String>): List<Doc> {
        val root = (docs as? TreeDocs)?.root ?: ""
        return look(docs, path.fold(root) { at, step -> look(docs, at).first { it.isFolder && it.name == step }.id })
    }

    private fun look(docs: Docs, folder: String) = docs.list(folder).filter { !it.name.startsWith(".") && it.name.lowercase() !in NOT_WORTH_SENDING }
}

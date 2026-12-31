package app.filex

import android.content.ContentResolver
import android.net.Uri
import app.filex.core.Found
import app.filex.core.Grounds
import app.filex.core.NOT_WORTH_SENDING
import app.filex.core.OutFile
import app.filex.core.UNFINISHED
import app.filex.core.withAlbums

/** The watched folders on this phone. Android doesn't say when something changes in them, so they're looked at now and then. */
class PhoneGrounds(private val docs: (Uri) -> Pair<Docs, String>, private val uri: (Docs, Doc) -> Uri) : Grounds {
    constructor(resolver: ContentResolver) : this({ TreeDocs(resolver, it).let { t -> t to t.root } }, { docs, d -> (docs as TreeDocs).uri(d.id) })

    override fun look(folder: String): List<Found>? = runCatching {
        val (docs, root) = docs(Uri.parse(folder))
        val all = ArrayList<Found>()
        fun walk(at: String, dir: String) {
            for (d in docs.list(at)) {
                if (d.name.startsWith(".") || d.name.lowercase() in NOT_WORTH_SENDING || d.name.any { it.isISOControl() || it == '/' }) continue
                val path = if (dir.isEmpty()) d.name else "$dir/${d.name}"
                if (d.isFolder) walk(d.id, path)
                else if (d.size > 0 && d.name.substringAfterLast('.', "").lowercase() !in UNFINISHED) all += Found(OutFile(uri(docs, d), d.name, d.mime, d.size, dir), path, d.time)
            }
        }
        walk(root, "")
        withAlbums(all)
    }.getOrNull()
}

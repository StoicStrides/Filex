package app.filex

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import app.filex.Storage.Companion.openWhole
import java.io.File
import java.io.InputStream

/**
 * Lasting access to files that were chosen. Android gives that for what was picked, but not for what another app
 * has shared.
 */
class HeldUris(
    private val resolver: ContentResolver,
    /** Whether Filex may read this anyway, so it doesn't matter who gave it. */
    private val mayRead: (Uri) -> Boolean = { false },
    /** The folders that the person chose to save things in. They need their access for as long as they're chosen. */
    private val places: () -> Collection<Uri>,
) : Refs {
    override fun write(ref: Any) = (ref as? File)?.let { Uri.fromFile(it) }?.toString() ?: ref.toString()
    override fun read(text: String): Any = Uri.parse(text).let { if (it.scheme == "file") File(it.path!!) else it }

    override fun open(ref: Any): InputStream? = when (ref) {
        is File -> ref.inputStream()
        is Uri -> resolver.openWhole(ref)
        else -> null
    }

    /** What Android keeps track of. Everything in a folder goes by that folder. */
    private fun Uri.grant(): Uri =
        if (DocumentsContract.isTreeUri(this)) DocumentsContract.buildTreeDocumentUri(authority, DocumentsContract.getTreeDocumentId(this)) else this

    override fun hold(refs: List<Any>): List<Any> {
        val there = resolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(HashSet()) { it.uri }
        val all = refs.groupBy { (it as? Uri)?.grant() }
        // Files of its own are only there for the moment too.
        return all.flatMap { (grant, some) ->
            val held = grant != null && (mayRead(grant) || grant in there || there.size < MOST && runCatching {
                resolver.takePersistableUriPermission(grant, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                there += grant
            }.isSuccess)
            if (held) emptyList() else some
        }
    }

    override fun letGo(refs: List<Any>, others: Set<Any>) {
        val keep = others.mapNotNullTo(HashSet()) { (it as? Uri)?.grant() } + places()
        for (grant in refs.mapNotNullTo(HashSet()) { (it as? Uri)?.grant() } - keep) runCatching {
            resolver.releasePersistableUriPermission(grant, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private companion object {
        /** Beyond 512, Android quietly forgets the oldest ones, which could be the folders to save in. */
        const val MOST = 450
    }
}

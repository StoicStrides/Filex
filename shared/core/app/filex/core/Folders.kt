package app.filex.core

/** What a folder calls itself where files have a kind. */
const val FOLDER = "vnd.android.document/directory"

/** The first folder of a path like "Holocene/Disc 1". */
fun top(dir: String) = dir.substringBefore('/')

/** What one card stands for: a single file, or a folder with everything in it. */
class Bundle(val name: String, val files: List<OutFile>) {
    val isFolder get() = files[0].dir.isNotEmpty()
    val mime get() = if (isFolder) FOLDER else files[0].mime

    /** The file whose picture speaks for all of them: the album cover, if there is one. */
    val face: OutFile by lazy {
        fun first(test: (OutFile) -> Boolean) = files.firstOrNull(test)
        first { it.mime.startsWith("image/") && it.name.substringBeforeLast('.').lowercase() in COVERS }
            ?: first { it.mime.startsWith("image/") } ?: first { it.mime.startsWith("audio/") }
            ?: first { it.mime.startsWith("video/") } ?: files[0]
    }

    val item get() = Stage.Item(name, mime, if (isFolder) files.size else 0)

    private companion object {
        val COVERS = setOf("cover", "folder", "front", "album", "albumart")
    }
}

/** Puts files from the same folder together, in the order in which they were chosen. */
fun List<OutFile>.bundles(): List<Bundle> {
    val groups = LinkedHashMap<Any, ArrayList<OutFile>>()
    for (f in this) groups.getOrPut(if (f.dir.isEmpty()) f.ref else top(f.dir)) { ArrayList() } += f
    return groups.values.map { Bundle(if (it[0].dir.isEmpty()) it[0].name else top(it[0].dir), it) }
}

/**
 * Makes a folder ready to go along with [others]: gives it another name when one of them already has
 * its name, or they'd arrive as one, and marks it when it's music, so that it's kept with the music.
 */
fun List<OutFile>.asFolder(others: List<OutFile>): List<OutFile> {
    if (isEmpty()) return this
    val name = top(this[0].dir)
    val taken = others.mapTo(HashSet()) { top(it.dir).lowercase() }
    val free = if (name.lowercase() !in taken) name else generateSequence(2) { it + 1 }.map { "$name ($it)" }.first { it.lowercase() !in taken }
    val album = isAlbum()
    return map { it.copy(dir = free + it.dir.removePrefix(name), album = album) }
}

/** Songs, with nothing beside them but what usually comes with an album. */
private fun List<OutFile>.isAlbum() = any { it.mime.startsWith("audio/") } && all {
    it.mime.startsWith("audio/") || it.mime.startsWith("image/") || it.mime.startsWith("text/") || it.mime == "application/pdf" ||
        it.name.substringAfterLast('.', "").lowercase() in BESIDE_MUSIC
}

private val BESIDE_MUSIC = setOf("cue", "log", "m3u", "m3u8", "nfo", "lrc", "accurip", "md5", "ffp", "sfv", "txt", "url")

/** Files that computers leave in folders for themselves. Nobody means to send those. */
val NOT_WORTH_SENDING = setOf("desktop.ini", "thumbs.db", ".ds_store")

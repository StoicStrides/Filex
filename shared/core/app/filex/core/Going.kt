package app.filex.core

/** What a file is, for sending each kind to a folder of its own. */
enum class Sort(val title: String) {
    PHOTOS("Photos"), VIDEOS("Videos"), MUSIC("Music"), DOCUMENTS("Documents"), APPS("Apps"), OTHER("Other files");

    companion object {
        fun of(f: OutFile): Sort {
            val end = f.end
            return when {
                end in APP -> APPS
                f.mime.startsWith("image/") || end in PHOTO -> PHOTOS
                f.mime.startsWith("video/") || end in VIDEO -> VIDEOS
                f.mime.startsWith("audio/") || end in SOUND -> MUSIC
                f.mime.startsWith("text/") || end in PAPER -> DOCUMENTS
                else -> OTHER
            }
        }

        private fun set(all: String) = all.split(' ').toSet()
        private val APP = set("apk apks xapk exe msi msix appx dmg")
        private val PHOTO = set("jpg jpeg png heic heif webp gif bmp tif tiff avif jxl dng arw cr2 cr3 nef orf raf rw2 raw")
        private val VIDEO = set("mp4 mov mkv avi webm m4v 3gp mts m2ts wmv")
        private val SOUND = set("flac mp3 m4a wav ogg opus aac aiff aif alac wma dsf dff ape")
        private val PAPER = set("pdf doc docx odt rtf txt md tex xls xlsx ods csv ppt pptx odp epub mobi pages numbers key")
    }
}

private val OutFile.end get() = name.substringAfterLast('.', "").lowercase()

/** What a file calls its own format, like JPG. */
val OutFile.format get() = when (val e = end) {
    "" -> "No format"
    "jpeg" -> "JPG"
    "tiff" -> "TIF"
    "heif" -> "HEIC"
    else -> e.uppercase().take(12)
}

/** Some of the chosen files, which can go to another folder than the rest. [parts] is how they can be split up further. */
class Batch(val title: String, val files: List<OutFile>, private val split: () -> List<Batch> = ::emptyList) {
    val parts by lazy(split)
    /** Whether that's by format, and not one by one. */
    val byFormat get() = parts.any { it.files.size > 1 || it.title != it.files[0].name }
}

/** First by what they are, then by format, and then one by one. A folder stays in one piece. */
fun List<OutFile>.batches(): List<Batch> {
    fun one(f: OutFile) = Batch(f.name, listOf(f))
    fun some(title: String, all: List<OutFile>, split: () -> List<Batch>) = if (all.size == 1) one(all[0]) else Batch(title, all, split)
    val (loose, inside) = partition { it.dir.isEmpty() }
    val kinds = loose.groupBy(Sort::of).toSortedMap().map { (sort, all) ->
        some(sort.title, all) {
            val formats = all.groupBy { it.format }
            if (formats.size == 1) all.map(::one) else formats.map { (name, some) -> some(name, some) { some.map(::one) } }
        }
    }
    val folders = inside.groupBy { top(it.dir) }.map { (name, all) -> Batch(name, all) }
    val all = kinds + folders
    // With only one kind, it's already split up by that.
    return all.singleOrNull()?.parts?.ifEmpty { null } ?: all
}

/**
 * Which of the folders on another device each file goes to. [chosen] is for these files, and [before] what was chosen
 * for others like them the last time. The usual folder there has no name, so it's an empty text.
 */
data class Going(val offered: List<Spot> = emptyList(), val chosen: Map<Any, String> = emptyMap(), val before: Map<String, String> = emptyMap()) {
    private val ids = offered.mapTo(HashSet()) { it.id }

    fun spot(f: OutFile) = (chosen[f.ref] ?: before[f.kind] ?: before[ALL])?.takeIf { it in ids }.orEmpty()
    fun spots(files: List<OutFile>) = files.mapTo(LinkedHashSet(), ::spot)
    fun name(spot: String) = offered.firstOrNull { it.id == spot }?.name

    /** What to remember for the next time. */
    fun remember(files: List<OutFile>): Map<String, String> =
        spots(files).singleOrNull()?.let { mapOf(ALL to it) }
            ?: (before - ALL + files.groupBy { it.kind }.mapNotNull { (kind, some) -> spots(some).singleOrNull()?.let { kind to it } })

    companion object {
        private const val ALL = "ALL"
        private val OutFile.kind get() = if (dir.isEmpty()) Sort.of(this).name else if (album) Sort.MUSIC.name else "FOLDERS"

        fun write(before: Map<String, String>) = before.entries.joinToString(";") { "${it.key}=${it.value}" }
        fun read(text: String?): Map<String, String> =
            text.orEmpty().split(';').mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
    }
}

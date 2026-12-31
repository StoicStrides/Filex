package app.filex

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.util.Size
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import app.filex.core.Disk
import app.filex.core.Facts
import app.filex.core.Msg
import app.filex.core.OutFile
import app.filex.core.Protocol
import app.filex.core.There
import app.filex.core.Twice
import app.filex.core.Fresh
import app.filex.core.numbered
import java.io.ByteArrayOutputStream
import app.filex.core.Carrier
import app.filex.core.Good
import app.filex.core.Goods
import app.filex.core.noteName
import app.filex.core.pastedFile
import app.filex.core.MOST_FILES_AT_ONCE
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.FileTime
import java.util.concurrent.ConcurrentHashMap

/** Reads the files being sent and stores the ones that arrive. Call these off the main thread. */
class Storage(
    private val context: Context,
    /** The folder that the person picked for something, if they did. */
    private val chosen: (Kind) -> Uri?,
    private val onReceived: (Received) -> Unit,
) : Disk {
    private val resolver get() = context.contentResolver
    private val outbox get() = File(context.cacheDir, "outbox")
    override val room get() = context.cacheDir.usableSpace
    override val inbox get() = File(context.cacheDir, "inbox")

    /** Removes what an earlier run left half finished, apart from what [people] far away may still finish. */
    fun clearInboxes(people: List<String>) {
        val keep = people.map { "far-$it" }
        context.filesDir.listFiles { f -> f.name.startsWith("far-") && f.name !in keep }?.forEach { it.deleteRecursively() }
        context.cacheDir.listFiles { f -> f.name.startsWith("inbox") }?.forEach { it.deleteRecursively() }
    }

    /** The same storage with a room of its own for arriving files, for a second connection. */
    fun inboxFor(name: String): Disk = object : Disk by this {
        override val inbox get() = File(context.cacheDir, "inbox-$name")
        override fun save(file: File, meta: Msg.Meta) = save(file, meta, name)
        override fun begins(parcel: String) = batch(name).begins(parcel)
    }

    /** For someone far away. What was cut short stays there, so it's not in the cache, which Android can empty. */
    fun inboxFrom(peer: String): Disk = object : Disk by this {
        override val inbox get() = File(context.filesDir, "far-$peer")
        override fun save(file: File, meta: Msg.Meta) = save(file, meta, peer)
        override fun begins(parcel: String) = batch(peer).begins(parcel)
    }

    override fun open(ref: Any): InputStream? = when (ref) {
        is Uri -> resolver.openWhole(ref)
        is File -> ref.inputStream()
        else -> null
    }

    /** Null for what another app makes up as it goes, which has no length yet. */
    override fun look(ref: Any, open: InputStream): Facts? = runCatching {
        // A part of a bigger file goes by the bigger one, and that's not what's asked for.
        val fd = (open as? FileInputStream)?.takeIf { it !is AssetFileDescriptor.AutoCloseInputStream }?.fd ?: return null
        Os.fstat(fd).takeIf { OsConstants.S_ISREG(it.st_mode) }?.let { Facts(it.st_size, it.st_mtime * 1000) }
    }.getOrNull()

    /** Whether a file that arrived earlier can still be read. */
    fun has(uri: Uri) = runCatching { resolver.openFileDescriptor(uri, "r")!!.close() }.isSuccess

    /** The folder that a file is in, for the app that shows folders. */
    fun folderOf(uri: Uri): Uri? = runCatching {
        val path = resolver.path(uri)?.let { File(it).parent } ?: return null
        val home = Environment.getExternalStorageDirectory().path
        val id = if (path == home || path.startsWith("$home/")) "primary:" + path.removePrefix(home).trim('/') else path.removePrefix("/storage/").let { it.substringBefore('/') + ":" + it.substringAfter('/', "") }
        DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", id)
    }.getOrNull()

    /** What was copied, read into memory or a copy of its own. Computers don't know every kind of picture that phones have. */
    fun goods(uris: List<Uri>): Goods {
        val all = uris.map { it to checkNotNull(describe(it)) }
        check(all.sumOf { it.second.size } <= Carrier.MOST)
        val (uri, one) = all[0]
        if (all.size == 1 && one.mime.startsWith("image/")) {
            if (one.mime == "image/png" || one.mime == "image/jpeg") return Carrier.picture(resolver.openInputStream(uri)!!.use { it.readBytes() }, one.name)
            val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { d, _, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
            return Carrier.picture(java.io.ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray(), "Picture.png")
        }
        val to = File(context.cacheDir, "copied").apply { deleteRecursively(); mkdirs() }
        return Goods(false, all.mapIndexed { i, (_, f) -> File(to, "$i").also { c -> open(f.ref)!!.use { o -> c.outputStream().use { o.copyTo(it) } } }.let { c -> Good(f.name, "", c.length(), c::inputStream) } })
    }

    /** What was copied, in files of its own, because Android only lets Filex read it until something else is copied. */
    fun pasted(uris: List<Uri>): List<OutFile> = uris.mapNotNull { uri ->
        val f = describe(uri) ?: return@mapNotNull null
        if (f.ref is File) return@mapNotNull f
        runCatching {
            outbox.mkdirs()
            check(outbox.usableSpace - f.size > 200_000_000)
            val copy = File.createTempFile("paste", null, outbox)
            resolver.openWhole(uri)!!.use { i ->
                copy.outputStream().use { i.copyTo(it, 1 shl 18) }
                look(uri, i)?.let { copy.setLastModified(it.changed) }
            }
            f.copy(ref = copy, size = copy.length())
        }.getOrNull()
    }

    /** A small file that says [text], or null when that's nothing. */
    fun note(text: String): OutFile? {
        if (text.isBlank()) return null
        val file = pastedFile(outbox, noteName(text), text.toByteArray())
        return OutFile(file, file.name, "text/plain", file.length())
    }

    /** What a text file says, or null when it's too long to copy. */
    fun text(uri: Uri): String? = runCatching {
        val bytes = resolver.openInputStream(uri)!!.use { it.readNBytes(MOST_TEXT + 1) }
        if (bytes.size > MOST_TEXT) null else String(bytes).removePrefix("\uFEFF")
    }.getOrNull()

    fun describe(uri: Uri): OutFile? = runCatching {
        // Sharing apps can hand over file:// links to anything; only accept proper shared content.
        if (uri.scheme != "content") return null
        var name = "file"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) name = c.getString(0)
        }
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val size = resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: return null
        if (size >= 0) return OutFile(uri, name, mime, size)
        // Some apps stream a document rather than giving a real file, so make one.
        outbox.mkdirs()
        val copy = File.createTempFile("out", null, outbox)
        resolver.openInputStream(uri)!!.use { i -> copy.outputStream().use { i.copyTo(it) } }
        OutFile(copy, name, mime, copy.length())
    }.getOrNull()

    /** A picture of the file for its card, or null. The file itself is only read. */
    fun picture(f: OutFile): Bitmap? {
        val uri = f.ref as? Uri ?: Uri.fromFile(f.ref as File)
        val picture = runCatching { resolver.loadThumbnail(uri, Size(SIDE, SIDE), null) }.getOrNull() ?: runCatching {
            when {
                f.mime.startsWith("audio/") -> MediaMetadataRetriever().use { r ->
                    r.setDataSource(context, uri)
                    r.embeddedPicture?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                }
                f.mime == "application/pdf" -> resolver.openFileDescriptor(uri, "r")?.let(::PdfRenderer)?.use { pdf ->
                    pdf.openPage(0).use { page ->
                        createBitmap(SIDE, SIDE * page.height / page.width.coerceAtLeast(1)).also {
                            it.eraseColor(Color.WHITE)
                            page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                }
                f.mime.startsWith("image/") -> ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { d, info, _ ->
                    val s = SIDE.toFloat() / maxOf(info.size.width, info.size.height)
                    if (s < 1) d.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
                }
                else -> null
            }
        }.getOrNull() ?: return null
        val s = SIDE.toFloat() / maxOf(picture.width, picture.height)
        return if (s >= 1) picture else picture.scale((picture.width * s).toInt().coerceAtLeast(1), (picture.height * s).toInt().coerceAtLeast(1))
    }

    /** A preview for the other phone's screen, about 20 KB. */
    fun small(picture: Bitmap): ByteArray {
        val s = (320f / maxOf(picture.width, picture.height)).coerceAtMost(1f)
        val soft = picture.copy(Bitmap.Config.ARGB_8888, false)
            .scale((picture.width * s).toInt().coerceAtLeast(1), (picture.height * s).toInt().coerceAtLeast(1))
        return ByteArrayOutputStream().also { soft.compress(Bitmap.CompressFormat.JPEG, 72, it) }.toByteArray()
    }

    fun clearOutbox() {
        outbox.deleteRecursively()
    }

    /** What's left from the last time goes, without getting in the way of what's chosen now. Call the result off the main thread. */
    fun freshOutbox(): () -> Unit {
        outbox.renameTo(File(context.cacheDir, "outbox-${System.nanoTime()}"))
        return { context.cacheDir.listFiles { f -> f.name.startsWith("outbox-") }?.forEach { it.deleteRecursively() } }
    }

    // --- Folders to send -------------------------------------------------------------------

    /** Everything in a folder that the person picked. */
    fun readFolder(tree: Uri): List<OutFile> = runCatching {
        val docs = TreeDocs(resolver, tree)
        docs.files(docs.root, docs.name().orEmpty().ifBlank { "Folder" }, MOST + 1).mapNotNull { (d, dir) ->
            if (d.size >= 0) OutFile(docs.uri(d.id), d.name, d.mime, d.size, dir) else describe(docs.uri(d.id))?.copy(dir = dir)
        }
    }.getOrDefault(emptyList())

    // --- Saving ----------------------------------------------------------------------------

    private val known = ConcurrentHashMap<Uri, Place>()
    private fun place(tree: Uri) = known.computeIfAbsent(tree) { TreeDocs(resolver, it).let { docs -> Place(docs, docs.root) } }

    /** Has a fresh look at the folders that were picked, as other apps can change them. */
    fun lookAgain() = known.clear()

    override val skips get() = Prefs(context).run { Kind.entries.any { twice(it) != Twice.BOTH } || own.any { it.twice != Twice.BOTH } }

    /** What the transfer that's going on has saved, for every connection. */
    private val batches = ConcurrentHashMap<String, Fresh>()
    private fun batch(over: String) = batches.computeIfAbsent(over) { Fresh() }
    override fun begins(parcel: String) = batch("").begins(parcel)

    /** Goes the same way that saving does, but makes nothing. Android only lets Filex see what it has saved itself, or what's in a picked folder. */
    override fun there(files: List<Msg.Meta>, first: Boolean): List<List<There>> {
        if (first) lookAgain()
        val prefs = Prefs(context)
        val rules = Kind.entries.associateWith(prefs::twice)
        val own = prefs.own.associateBy { it.spot.id }
        return files.map { meta ->
            val kind = Kind.of(meta)
            val picked = own[meta.place]
            val twice = picked?.twice ?: rules[kind]
            if (meta.size < 0 || twice == Twice.BOTH) return@map emptyList()
            val exact = twice == Twice.REPLACE
            val tree = picked?.folder ?: chosen(kind)
            if (tree != null) return@map place(tree).find(meta.name, meta.dir, meta.size, exact).map { d -> There(d.time) { resolver.openInputStream(TreeDocs(resolver, tree).uri(d.id)) } }
            val type = meta.mime.substringBefore('/')
            val sorted = when {
                type == "audio" && (meta.dir.isEmpty() || meta.album) -> Environment.DIRECTORY_MUSIC
                meta.dir.isNotEmpty() -> null
                type == "image" -> Environment.DIRECTORY_PICTURES
                type == "video" -> Environment.DIRECTORY_MOVIES
                else -> null
            }
            listOfNotNull(sorted, Environment.DIRECTORY_DOWNLOADS).flatMap { top ->
                val folder = File(Environment.getExternalStorageDirectory(), listOf(top, "Filex", meta.dir).filter(String::isNotEmpty).joinToString("/"))
                numbered(meta.name).take(if (exact) 1 else Int.MAX_VALUE).map { File(folder, it) }.takeWhile { it.exists() }.filter { it.isFile && it.length() == meta.size }.toList()
            }.map { f -> There(f.lastModified(), f::inputStream) }
        }
    }

    /** Moves an arrived file to the folder chosen for its kind, or else to the usual one. */
    override fun save(file: File, meta: Msg.Meta) = save(file, meta, "")

    private fun save(file: File, meta: Msg.Meta, over: String): Boolean {
        // It's moved away further down.
        val size = file.length()
        val kind = Kind.of(meta)
        val prefs = Prefs(context)
        fun batch(twice: Twice) = batch(over).takeIf { twice == Twice.REPLACE }
        // Whoever sent it picked a folder. When that one is gone, it goes where it would have gone otherwise, and by the rules there.
        val picked = prefs.own.firstOrNull { it.spot.id == meta.place }
            ?.let { put(it.folder, meta.name, meta.mime, meta.dir, kind, meta.size, meta.time, batch(it.twice), file::inputStream) }
        val batch = batch(prefs.twice(kind))
        val result = picked ?: chosen(kind)?.let { put(it, meta.name, meta.mime, meta.dir, kind, meta.size, meta.time, batch, file::inputStream) } ?: usual(file, meta, kind, batch)
        result?.let { onReceived(it.copy(over = over, size = size)) }
        return result != null
    }

    private fun put(tree: Uri, name: String, mime: String, dir: String, kind: Kind, size: Long, time: Long, over: Fresh? = null, open: () -> InputStream): Received? =
        runCatching {
            val place = place(tree)
            val saved = place.put(name, dir, size, time, over, open)
            if (saved == null) Log.w("Filex", "Can't save in the chosen folder", place.problem)
            saved?.let { Received(TreeDocs(resolver, tree).uri(it.id), it.name, mime, dir, TreeDocs.label(tree), kind) }
        }.getOrNull()

    /**
     * Android sorts what apps save by type, so an album's cover can't be with its songs in Music. It
     * goes in Downloads, in a folder with the same name. A folder that isn't music stays in one piece.
     */
    private fun usual(file: File, meta: Msg.Meta, kind: Kind, over: Fresh?): Received? {
        val type = meta.mime.substringBefore('/')
        val sorted = when {
            type == "audio" && (meta.dir.isEmpty() || meta.album) ->
                store(file, meta, kind, MediaStore.Audio.Media.getContentUri(VOLUME), Environment.DIRECTORY_MUSIC, over)
            meta.dir.isNotEmpty() -> null
            type == "image" -> store(file, meta, kind, MediaStore.Images.Media.getContentUri(VOLUME), Environment.DIRECTORY_PICTURES, over)
            type == "video" -> store(file, meta, kind, MediaStore.Video.Media.getContentUri(VOLUME), Environment.DIRECTORY_MOVIES, over)
            else -> null
        }
        return sorted ?: store(file, meta, kind, MediaStore.Downloads.getContentUri(VOLUME), Environment.DIRECTORY_DOWNLOADS, over)
    }

    private fun store(source: File, meta: Msg.Meta, kind: Kind, collection: Uri, folder: String, over: Fresh?): Received? {
        var target: Uri? = null
        return try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, Protocol.safeName(meta.name))
                put(MediaStore.MediaColumns.MIME_TYPE, meta.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, listOf(folder, "Filex", meta.dir).filter(String::isNotEmpty).joinToString("/"))
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: throw IOException("no entry")
            target = uri
            val copied = source.inputStream().use { i ->
                (resolver.openOutputStream(uri) ?: throw IOException("no target")).use { i.copyTo(it, 1 shl 18) }
            }
            if (meta.size >= 0 && copied != meta.size) throw IOException("size differs")
            // Before Android takes it in, or the gallery would show it among today's.
            resolver.date(uri, meta.time)
            if (over == null || !replace(uri, collection, values, over)) resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            over?.plusAssign(uri)
            Received(uri, meta.name, meta.mime, meta.dir, "$folder/Filex", kind)
        } catch (e: Exception) {
            target?.let { runCatching { resolver.delete(it, null, null) } }
            null
        }
    }

    /**
     * Puts [uri] in the place of the one that has its name, which goes under another name until that has worked. Android only lets
     * Filex do that with what it has saved itself. False when it can't be, or there isn't one, and then both stay.
     */
    private fun replace(uri: Uri, collection: Uri, values: ContentValues, over: Fresh): Boolean {
        val name = values.getAsString(MediaStore.MediaColumns.DISPLAY_NAME)
        val old = runCatching {
            resolver.query(
                collection, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                arrayOf(values.getAsString(MediaStore.MediaColumns.RELATIVE_PATH) + "/", name), null,
            )?.use { if (it.moveToFirst()) ContentUris.withAppendedId(collection, it.getLong(0)) else null }
        }.getOrNull()?.takeIf { it !in over && it != uri } ?: return false
        fun call(which: Uri, name: String, done: Boolean) = resolver.update(which, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            if (done) put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null) == 1
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val aside = runCatching { resolver.firm(uri); call(old, "${name.take(dot)} (old)${name.drop(dot)}", false) }.getOrDefault(false)
        if (!aside) return false
        val there = runCatching { call(uri, name, true) }.getOrDefault(false)
        val named = there && resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { it.moveToFirst() && it.getString(0) == name } == true
        runCatching { if (named) resolver.delete(old, null, null) else call(old, name, false) }
        return there
    }

    /**
     * Moves what arrived to a folder that the person picked. A file is only deleted from where it was
     * once all of it is in the new place, so whatever goes wrong, it's still somewhere.
     */
    fun move(files: List<Received>, tree: Uri, onDone: (Int) -> Unit): List<Received> {
        lookAgain()
        return files.mapIndexed { i, f ->
            val size = runCatching { resolver.openFileDescriptor(f.uri, "r")!!.use { it.statSize } }.getOrDefault(-1)
            val date = runCatching { open(f.uri)?.use { look(f.uri, it)?.changed } }.getOrNull() ?: 0
            val moved = if (size < 0) null else {
                put(tree, f.name, f.mime, f.dir, f.kind, size, date) { resolver.openInputStream(f.uri) ?: throw IOException("gone") }
            }
            if (moved != null) remove(f)
            onDone(i + 1)
            moved ?: f
        }
    }

    private fun remove(f: Received) {
        runCatching {
            if (f.uri.authority != MediaStore.AUTHORITY) {
                DocumentsContract.deleteDocument(resolver, f.uri)
            } else {
                resolver.delete(f.uri, null, null)
                // Leaves no empty folders behind. Deleting one only works when there's nothing in it.
                var dir = f.dir
                while (dir.isNotEmpty() && File(Environment.getExternalStorageDirectory(), "${f.where}/$dir").delete()) dir = dir.substringBeforeLast('/', "")
            }
        }
    }

    companion object {
        /** Opens a photo with everything that's in it. Otherwise, Android blanks out where it was taken. */
        fun ContentResolver.openWhole(uri: Uri): InputStream? =
            (if (uri.authority == MediaStore.AUTHORITY) runCatching { openInputStream(MediaStore.setRequireOriginal(uri)) }.getOrNull() else null) ?: openInputStream(uri)

        /** Gives a file the date that it had on the other device, as far as Android lets Filex do that. */
        fun ContentResolver.date(uri: Uri, time: Long) {
            if (time !in 1..System.currentTimeMillis() + 86_400_000) return
            runCatching {
                // Only the path works for files that Android keeps itself, and only the open file for most others.
                if (path(uri)?.let(::File)?.setLastModified(time) != true) {
                    openFileDescriptor(uri, "rw")!!.use { Files.setLastModifiedTime(Paths.get("/proc/self/fd/${it.fd}"), FileTime.fromMillis(time)) }
                }
            }.onFailure { Log.i("Filex", "The date stays as it is: $it") }
        }

        /** Waits until all of a file is really there, even if the power goes. */
        fun ContentResolver.firm(uri: Uri) {
            openFileDescriptor(uri, "rw")!!.use { Os.fsync(it.fileDescriptor) }
        }

        private fun ContentResolver.path(uri: Uri): String? = when (uri.authority) {
            MediaStore.AUTHORITY -> query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            "com.android.externalstorage.documents" -> DocumentsContract.getDocumentId(uri).split(':', limit = 2).let { (disk, path) ->
                (if (disk == "primary") Environment.getExternalStorageDirectory().path else "/storage/$disk") + "/$path"
            }
            else -> null
        }

        /** How many files can go at once from a folder. */
        const val MOST = MOST_FILES_AT_ONCE
        /** Android's clipboard doesn't take much more. */
        private const val MOST_TEXT = 300_000
        private const val SIDE = 640
        private const val VOLUME = MediaStore.VOLUME_EXTERNAL_PRIMARY
    }
}

package app.filex.desktop

import app.filex.core.Found
import app.filex.core.Grounds
import app.filex.core.NOT_WORTH_SENDING
import app.filex.core.OutFile
import app.filex.core.UNFINISHED
import app.filex.core.withAlbums
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchEvent
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.DosFileAttributes
import kotlin.concurrent.thread

/** The watched folders on this computer. Links aren't followed, and neither what's hidden nor what belongs to Filex itself goes anywhere. */
class DeskGrounds(private val private: File) : Grounds {
    override fun look(folder: String): List<Found>? {
        val root = File(folder).toPath()
        if (!Files.isDirectory(root)) return null
        val mine = runCatching { private.toPath().toRealPath() }.getOrNull()
        val all = ArrayList<Found>()
        var whole = true
        fun hidden(p: Path, a: BasicFileAttributes?) = p != root && (p.fileName.toString().startsWith(".") || (a as? DosFileAttributes)?.run { isHidden || isSystem } == true)
        try {
            Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, a: BasicFileAttributes) =
                    if (hidden(dir, a) || mine != null && runCatching { dir.toRealPath() == mine }.getOrDefault(false)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

                override fun visitFile(file: Path, a: BasicFileAttributes): FileVisitResult {
                    val name = file.fileName.toString()
                    if (!a.isRegularFile || hidden(file, a) || a.size() == 0L || name.startsWith("~$") || name.lowercase() in NOT_WORTH_SENDING || name.substringAfterLast('.', "").lowercase() in UNFINISHED) return FileVisitResult.CONTINUE
                    val path = root.relativize(file).toString().replace(File.separatorChar, '/')
                    if (path.any { it.isISOControl() }) return FileVisitResult.CONTINUE
                    all += Found(OutFile(file.toFile(), name, Pictures.mime(file.toFile()), a.size(), path.substringBeforeLast('/', "")), path, a.lastModifiedTime().toMillis())
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, e: IOException): FileVisitResult {
                    if (!runCatching { hidden(file, Files.readAttributes(file, DosFileAttributes::class.java)) }.getOrDefault(false)) whole = false
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, e: IOException?): FileVisitResult {
                    if (e != null) whole = false
                    return FileVisitResult.CONTINUE
                }
            })
        } catch (_: IOException) {
            return null
        }
        return all.takeIf { whole }?.let(::withAlbums)
    }

    override fun free(file: OutFile) = try {
        RandomAccessFile(file.ref as File, "r").close()
        true
    } catch (_: IOException) {
        false
    }

    /** Windows can say when something changes anywhere below a folder, so its drive doesn't have to be woken up to look. */
    override fun listen(folder: String, change: () -> Unit): AutoCloseable? {
        val whole = runCatching {
            @Suppress("UNCHECKED_CAST")
            Class.forName("com.sun.nio.file.ExtendedWatchEventModifier").enumConstants.first { "$it" == "FILE_TREE" } as WatchEvent.Modifier
        }.getOrNull() ?: return null
        val root = File(folder).toPath()
        val service = root.fileSystem.newWatchService()
        val kinds = arrayOf<WatchEvent.Kind<*>>(StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY, StandardWatchEventKinds.ENTRY_DELETE)
        val key = runCatching { root.register(service, kinds, whole) }.getOrElse {
            service.close()
            return null
        }
        thread(name = "filex-watch", isDaemon = true) {
            runCatching {
                while (true) {
                    val k = service.take()
                    k.pollEvents()
                    change()
                    // The folder is gone. The next look finds that out.
                    if (!k.reset()) break
                }
            }
        }
        return AutoCloseable { key.cancel(); service.close() }
    }
}

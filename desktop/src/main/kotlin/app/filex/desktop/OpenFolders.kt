package app.filex.desktop

import app.filex.core.Entry
import app.filex.core.NOT_WORTH_SENDING
import app.filex.core.MOST_FILES_AT_ONCE
import app.filex.core.OutFile
import app.filex.core.Shared
import app.filex.core.Shelves
import app.filex.core.asFiles
import app.filex.core.asFolder
import java.io.File
import java.io.IOException
import java.nio.file.Path

/**
 * The folders on this computer that others can get files from. Only what's really inside one of them counts: a link that
 * leads out of it isn't followed, and neither hidden things nor what belongs to Filex itself are there at all.
 */
class OpenFolders(private val store: Store, private val private: File) : Shelves {
    override fun shared(peer: String) = if (store.mayGet(peer)) store.shared.map { it.first } else emptyList()

    override fun list(id: String, path: List<String>): List<Entry> = inside(root(id), folder(id, path)).map { Entry(it.name, if (it.isFile) it.length() else 0, it.lastModified(), it.isDirectory) }

    override fun collect(id: String, path: List<String>, names: Set<String>): List<OutFile> {
        val root = root(id)
        val picked = inside(root, folder(id, path)).filter { it.name in names }
        // Something that was there when they looked is gone, so what they'd get isn't what they picked.
        if (picked.size != names.size) throw IOException("not there any more")
        return picked.sortedBy { it.name.lowercase() }.fold(emptyList()) { all, f ->
            all + if (f.isFile) listOf(file(f, "")).asFiles(all) else ArrayList<OutFile>().also { walk(root, f, f.name, HashSet(), it) }.asFolder(all)
        }
    }

    private fun walk(root: Path, folder: File, dir: String, seen: HashSet<Path>, to: ArrayList<OutFile>) {
        if (to.size > MOST_FILES_AT_ONCE || !seen.add(folder.toPath().toRealPath())) return
        val all = inside(root, folder).sortedBy { it.name.lowercase() }
        all.filter { it.isFile }.forEach { to += file(it, dir) }
        all.filter { it.isDirectory }.forEach { walk(root, it, "$dir/${it.name}", seen, to) }
    }

    private fun file(f: File, dir: String) = OutFile(f.absoluteFile, f.name, Pictures.mime(f), f.length(), dir)

    private fun root(id: String): Path = store.shared.first { it.first.id == id }.second.toPath().toRealPath()

    /** Goes there one step at a time, and only by names that are in the list. */
    private fun folder(id: String, path: List<String>): File {
        val root = root(id)
        return path.fold(store.shared.first { it.first.id == id }.second.absoluteFile) { at, step -> inside(root, at).first { it.name == step && it.isDirectory } }
    }

    private fun inside(root: Path, folder: File): List<File> {
        val mine = runCatching { private.toPath().toRealPath() }.getOrNull()
        return (folder.listFiles() ?: throw IOException("can't look inside")).filter { f ->
            // Windows doesn't hide the ones with a dot, and those are where programs keep their keys.
            !f.isHidden && !f.name.startsWith(".") && f.canRead() && (f.isFile || f.isDirectory) && f.name.lowercase() !in NOT_WORTH_SENDING &&
                runCatching { f.toPath().toRealPath() }.getOrNull()?.let { it.startsWith(root) && (mine == null || !it.startsWith(mine)) } == true
        }
    }
}

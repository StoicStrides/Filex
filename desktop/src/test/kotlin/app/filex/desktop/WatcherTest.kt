package app.filex.desktop

import app.filex.core.*
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Watched folders: everything new gets there once, whatever happens in between, and nothing else does. */
class WatcherTest {
    @get:Rule val tmp = TemporaryFolder()
    private val open = ArrayList<java.util.concurrent.ExecutorService>()
    @After fun close() { open.forEach { it.shutdownNow() } }

    private inner class Rig(val folder: File, val book: File, var watch: Watch) {
        val io = Executors.newSingleThreadScheduledExecutor().also { open += it }
        @Volatile var here = true
        /** What the other device does with them: gives back those that it doesn't get. */
        @Volatile var takes: (List<OutFile>) -> List<OutFile>? = { emptyList() }
        val got = CopyOnWriteArrayList<OutFile>()
        @Volatile var state: Watched? = null
        val mine = DeskGrounds(File(tmp.root, "home"))
        @Volatile var missing = false
        val watcher = Watcher(book, io, { it() }, object : Grounds {
            override fun look(folder: String) = if (missing) null else mine.look(folder)
            override fun free(file: OutFile) = mine.free(file)
        }, { here }, { _, files, over -> takes(files)?.let { left -> got += files - left.toSet(); over(left) }; true }, { state = it[watch.id] }, roundMs = 40, pollMs = 40)
        init { watcher.set(listOf(watch)) }
        fun names() = got.map { (if (it.dir.isEmpty()) "" else it.dir + "/") + it.name }.sorted()
        fun stop() { io.shutdownNow(); io.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS) }
    }

    private fun until(what: String, seconds: Int = 10, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1_000
        while (!ok()) { if (System.currentTimeMillis() > end) fail("never happened: $what"); Thread.sleep(10) }
    }
    private fun quiet() = Thread.sleep(400)
    private fun rig(watch: (File) -> Watch = { Watch("w", "In", it.path, "laptop") }, before: File.() -> Unit = {}): Rig {
        val folder = tmp.newFolder("in").apply(before)
        return Rig(folder, File(tmp.root, "book"), watch(folder)).also { r -> until("looked") { File(r.book, "w").isFile } }
    }
    private fun File.put(name: String, text: String = name) = File(this, name).apply { parentFile.mkdirs(); writeText(text) }

    @Test fun `only what's new goes, once, and in its folders`() {
        val r = rig { put("old.txt"); put("Artist/old.flac") }
        quiet()
        assertEquals("what was there stays", emptyList<String>(), r.names())
        r.folder.put("new.pdf"); r.folder.put("Artist/Album/1.flac"); r.folder.put("Artist/Album/cover.jpg")
        until("there") { r.got.size == 3 }
        assertEquals(listOf("Artist/Album/1.flac", "Artist/Album/cover.jpg", "new.pdf"), r.names())
        assertTrue("kept with the music", r.got.first { it.name == "1.flac" }.album)
        quiet()
        assertEquals("once", 3, r.got.size)
        assertEquals(3, r.state!!.sent)
        r.folder.put("new.pdf", "changed since")
        until("it changed") { r.got.size == 4 }
        File(r.folder, "new.pdf").delete()
        quiet()
        assertEquals("gone here says nothing over there", 4, r.got.size)
        r.watcher.everything("w")
        until("what was there too") { r.names().containsAll(listOf("old.txt", "Artist/old.flac")) }
        quiet()
        assertEquals(8, r.got.size)
    }

    @Test fun `it waits for the other device, a restart and whatever was cut short`() {
        val r = rig()
        r.here = false
        r.folder.put("a.txt"); r.folder.put("b.txt"); r.folder.put("c.txt")
        until("waiting") { r.state?.waiting == 3 }
        r.stop()
        // Filex starts again, and what came while it was closed goes too.
        r.folder.put("d.txt")
        val again = Rig(r.folder, r.book, r.watch)
        again.takes = { files -> files.filter { it.name == "b.txt" } }
        until("the others") { again.names() == listOf("a.txt", "c.txt", "d.txt") }
        quiet()
        assertEquals("not again and again", 3, again.got.size)
        assertEquals(1, again.state!!.waiting)
        again.takes = { emptyList() }
        again.watcher.hurry()
        until("once the device is back") { again.names() == listOf("a.txt", "b.txt", "c.txt", "d.txt") }
        again.stop()
        val third = Rig(r.folder, r.book, r.watch)
        quiet()
        assertEquals("it's written down", 0, third.got.size)
    }

    @Test fun `when Filex is closed in the middle, all of it goes again`() {
        val r = rig()
        r.takes = { null }
        r.folder.put("a.txt")
        until("on its way") { r.state?.sending == true }
        r.stop()
        val again = Rig(r.folder, r.book, r.watch)
        until("there") { again.names() == listOf("a.txt") }
    }

    @Test fun `files that are still being written, hidden or a program's own stay`() {
        val r = rig()
        for (n in listOf(".env", ".git/config", "~\$doc.docx", "film.mkv.crdownload", "x.part", "desktop.ini", "empty.txt")) r.folder.put(n, if (n == "empty.txt") "" else n)
        val secret = tmp.newFolder("private").put("diary.txt")
        java.nio.file.Files.createSymbolicLink(File(r.folder, "link").toPath(), secret.parentFile.toPath())
        java.nio.file.Files.createSymbolicLink(File(r.folder, "diary.txt").toPath(), secret.toPath())
        val growing = File(r.folder, "big.bin")
        repeat(12) { growing.appendText("more and more"); Thread.sleep(30) }
        val size = growing.length()
        until("the big one") { r.got.isNotEmpty() }
        quiet()
        assertEquals(listOf("big.bin"), r.names())
        assertEquals("all of it", size, r.got[0].size)
    }

    @Test fun `a folder that's gone for a while doesn't start all over`() {
        val r = rig { put("old.txt") }
        r.folder.put("a.txt")
        until("there") { r.got.size == 1 }
        r.missing = true
        until("it says so") { r.state?.missing == true }
        r.missing = false
        until("back") { r.state?.missing == false }
        quiet()
        assertEquals(1, r.got.size)
        // Paused, and then on again.
        r.watcher.set(listOf(r.watch.copy(on = false)))
        r.folder.put("b.txt")
        quiet()
        assertEquals(1, r.got.size)
        r.watcher.set(listOf(r.watch))
        until("caught up") { r.names() == listOf("a.txt", "b.txt") }
        r.watcher.set(emptyList())
        until("forgotten") { !File(r.book, "w").exists() }
    }

    @Test fun `what came from a device doesn't go back to it`() {
        val r = rig()
        r.watcher.came("laptop", "from (1).txt", 4)
        r.watcher.came("phone", "photo.jpg", 5)
        r.folder.put("from.txt", "1234"); r.folder.put("photo.jpg", "12345"); r.folder.put("from2.txt", "1234")
        until("the others") { r.got.size == 2 }
        quiet()
        assertEquals(listOf("from2.txt", "photo.jpg"), r.names())
    }

    @Test fun `a clock that's an hour off doesn't send everything again`() {
        val r = rig { put("old.txt").setLastModified(1_700_000_000_000) }
        File(r.folder, "old.txt").setLastModified(1_700_003_600_000)
        quiet()
        assertEquals(0, r.got.size)
        File(r.folder, "old.txt").setLastModified(1_700_009_000_000)
        until("that's a change") { r.got.size == 1 }
    }

    @Test fun `nobody gets anything before they're picked, and it's all kept`() {
        val r = rig({ Watch("w", "In", it.path) })
        r.folder.put("a.txt")
        quiet()
        assertEquals(0, r.got.size)
        val w = r.watch.copy(peer = "laptop", spot = "s1", far = true)
        r.watcher.set(listOf(w))
        until("now") { r.got.size == 1 }
        assertEquals("s1", r.got[0].place)
        assertEquals(listOf(w, r.watch.copy(id = "x", on = false)), Watch.read(Watch.write(listOf(w, r.watch.copy(id = "x", on = false)))))
        assertEquals(emptyList<Watch>(), Watch.read(null))
        assertEquals(emptyList<Watch>(), Watch.read("broken\n\t\t"))
    }

    @Test fun `twelve thousand files don't take long to look through`() {
        val r = rig { repeat(12_000) { n -> File(this, "a${n % 300}").mkdirs(); File(this, "a${n % 300}/$n.txt").writeText("x") } }
        val from = System.nanoTime()
        val all = r.mine.look(r.folder.path)!!
        val ms = (System.nanoTime() - from) / 1_000_000
        println("S1 looked through ${all.size} in $ms ms")
        assertEquals(12_000, all.size)
        assertTrue("$ms ms", ms < 5_000)
    }
}

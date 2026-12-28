package app.filex

import app.filex.core.Chosen
import app.filex.core.FOLDER
import app.filex.core.Fresh
import app.filex.core.Growing.Companion.with
import app.filex.core.Msg
import app.filex.core.OutFile
import app.filex.core.Stage
import app.filex.core.TOO_MANY
import app.filex.core.asFiles
import app.filex.core.asFolder
import app.filex.core.bundles
import app.filex.core.together
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Folders going out and coming in, with real files in the place of Android's file picker. */
class PlacesTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Behaves like Android's own storage: a name that's taken gets a number at the very end. */
    private class Real : Docs {
        var lists = 0
        var broken = false
        private fun doc(f: File) = Doc(f.path, f.name, if (f.isDirectory) FOLDER else "application/octet-stream", f.length())
        override fun list(folder: String): List<Doc> {
            lists++
            return File(folder).listFiles()!!.map(::doc)
        }
        override fun create(folder: String, name: String, mime: String): Doc? {
            val f = generateSequence(0) { it + 1 }.map { File(folder, if (it == 0) name else "$name ($it)") }.first { !it.exists() }
            return if (if (mime == FOLDER) f.mkdir() else f.createNewFile()) doc(f).copy(mime = mime) else null
        }
        override fun write(doc: Doc, from: InputStream): Long {
            if (broken) throw IOException("card taken out")
            return File(doc.id).outputStream().use { from.copyTo(it) }
        }
        override fun delete(doc: Doc) { File(doc.id).delete() }
        var renames = true
        override fun rename(doc: Doc, name: String): Doc? {
            val to = File(File(doc.id).parentFile, name)
            return if (renames && !to.exists() && File(doc.id).renameTo(to)) doc(to) else null
        }
        override fun date(doc: Doc, time: Long) { File(doc.id).setLastModified(time) }
    }

    private fun Place.put(name: String, dir: String, text: String = name) = put(name, dir, text.length.toLong()) { text.byteInputStream() }
    private fun tree(f: File) = f.walkTopDown().filter(File::isFile).map { it.relativeTo(f).path }.sorted().toList()

    @Test fun `an album joins the others, and nothing that's there is touched`() {
        val music = tmp.newFolder("Music")
        File(music, "Bon Iver/Holocene").mkdirs()
        File(music, "Bon Iver/Holocene/01.flac").writeText("mine")
        val place = Place(Real(), music.path)
        assertEquals("01 (1).flac", place.put("01.flac", "bon iver/Holocene")!!.name)
        place.put("02.flac", "Bon Iver/Holocene")
        place.put("cover.jpg", "Bon Iver/Holocene/Scans")
        place.put("loose.flac", "")
        assertEquals("mine", File(music, "Bon Iver/Holocene/01.flac").readText())
        assertEquals(
            listOf("Bon Iver/Holocene/01 (1).flac", "Bon Iver/Holocene/01.flac", "Bon Iver/Holocene/02.flac", "Bon Iver/Holocene/Scans/cover.jpg", "loose.flac"),
            tree(music),
        )
    }

    @Test fun `a file with the folder's name isn't in the way`() {
        val home = tmp.newFolder("Home")
        File(home, "Trip").writeText("a file")
        Place(Real(), home.path).put("a.jpg", "Trip")
        assertEquals(listOf("Trip", "Trip (1)/a.jpg"), tree(home))
    }

    @Test fun `half a file doesn't stay behind`() {
        val home = tmp.newFolder("Home")
        val docs = Real()
        val place = Place(docs, home.path)
        assertNull("too short", place.put("a.jpg", "Trip", 10) { "short".byteInputStream() })
        docs.broken = true
        assertNull(place.put("b.jpg", "Trip"))
        assertEquals(emptyList<String>(), tree(home))
        File(home, "Trip").delete(); home.delete()
        assertNull("the whole place is gone", Place(docs, home.path).put("c.jpg", "Other"))
    }

    @Test fun `a thousand files don't mean a thousand looks at the folder`() {
        val home = tmp.newFolder("Home")
        val docs = Real()
        val place = Place(docs, home.path)
        repeat(1_000) { place.put("$it.jpg", "Trip/Day 1") }
        assertEquals(1_000, tree(home).size)
        assertTrue("looked ${docs.lists} times", docs.lists < 10)
    }

    @Test fun `a folder is read with everything in it, in order`() {
        val home = tmp.newFolder("Holocene")
        for (p in listOf("B side/2.flac", "B side/1.flac", "a.flac", "Cover.jpg", "desktop.ini", "Empty/Thumbs.db")) File(home, p).apply { parentFile!!.mkdirs() }.writeText(p)
        val found = Real().files(home.path, "Holocene", 5_000)
        assertEquals(listOf("a.flac" to "Holocene", "Cover.jpg" to "Holocene", "1.flac" to "Holocene/B side", "2.flac" to "Holocene/B side"), found.map { (d, dir) -> d.name to dir })
        assertEquals(2, Real().files(home.path, "Holocene", 2).size)
    }

    private fun out(name: String, mime: String, dir: String) = OutFile("$dir/$name", name, mime, 5, dir)

    @Test fun `one card for each folder, with the cover on it`() {
        val album = listOf(out("1.flac", "audio/flac", "Live"), out("back.jpg", "image/jpeg", "Live"), out("Cover.jpg", "image/jpeg", "Live/Scans"), out("rip.log", "application/octet-stream", "Live"))
        val photo = OutFile("p", "p.jpg", "image/jpeg", 5)
        val first = album.asFolder(listOf(photo))
        assertTrue(first.all { it.album })
        val second = listOf(out("x.flac", "audio/flac", "Live"), out("x.mp4", "video/mp4", "Live/In")).asFolder(listOf(photo) + first)
        assertEquals(listOf("Live (2)", "Live (2)/In"), second.map { it.dir })
        assertFalse(second.any { it.album })
        val all = (listOf(photo) + first + second).bundles()
        assertEquals(listOf(Stage.Item("p.jpg", "image/jpeg", 0), Stage.Item("Live", FOLDER, 4), Stage.Item("Live (2)", FOLDER, 2)), all.map { it.item })
        assertEquals("Cover.jpg", all[1].face.name)
    }

    @Test fun `each thing goes where people keep it`() {
        fun kind(mime: String, dir: String = "", album: Boolean = false) = Kind.of(Msg.Meta(1, "a", mime, 1, dir, album))
        assertEquals(Kind.MUSIC, kind("audio/flac"))
        assertEquals(Kind.PICTURES, kind("video/mp4"))
        assertEquals(Kind.FILES, kind("application/pdf"))
        assertEquals("the cover stays with its album", Kind.MUSIC, kind("image/jpeg", "Live", true))
        assertEquals("a folder stays in one piece", Kind.FILES, kind("image/jpeg", "Trip"))
    }

    @Test fun `a file has its name only once all of it is there`() {
        val dir = tmp.newFolder()
        val docs = Real()
        val seen = ArrayList<List<String>>()
        val slow = object : InputStream() {
            private val all = "0123456789".byteInputStream()
            override fun read() = all.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                seen += tree(dir)
                return all.read(b, off, minOf(len, 3))
            }
        }
        val saved = Place(docs, dir.path).put("film.mp4", "Trip", 10, 1_560_000_000_000) { slow }!!
        assertEquals("film.mp4", saved.name)
        assertTrue("$seen", seen.size > 2 && seen.flatten().none { "film" in it })
        assertEquals(listOf("Trip/film.mp4"), tree(dir))
        assertEquals(1_560_000_000_000, File(dir, "Trip/film.mp4").lastModified())
        // Cut short the last time that Filex ran.
        File(dir, "filex-0123abcd-4.part").writeText("half")
        assertNotNull(Place(docs, dir.path).put("b.txt", "", "b"))
        assertEquals(listOf("Trip/film.mp4", "b.txt"), tree(dir))
        // Where nothing can be renamed, it gets its name straight away, as before.
        docs.renames = false
        val place = Place(docs, dir.path)
        repeat(2) { assertNotNull(place.put("c.txt", "", "c")) }
        assertEquals(listOf("Trip/film.mp4", "b.txt", "c (1).txt", "c.txt"), tree(dir))
    }

    @Test fun `a new file takes the place of the old one, or both stay`() {
        val dir = tmp.newFolder()
        val docs = Real()
        fun all() = tree(dir).associateWith { File(dir, it).readText() }
        fun Place.over(name: String, text: String, batch: Fresh, size: Int = text.length) = put(name, "Trip", size.toLong(), over = batch) { text.byteInputStream() }
        File(dir, "Trip").mkdirs()
        File(dir, "Trip/a.jpg").writeText("old")
        val place = Place(docs, dir.path)
        val batch = Fresh().apply { begins("") }
        assertEquals("a.jpg", place.over("a.jpg", "new", batch)!!.name)
        assertEquals(mapOf("Trip/a.jpg" to "new"), all())
        // This one came along with the last one, so it's another picture.
        assertEquals("a (1).jpg", place.over("a.jpg", "other", batch)!!.name)
        assertEquals(mapOf("Trip/a.jpg" to "new", "Trip/a (1).jpg" to "other"), all())
        batch.begins("")
        assertNull("the old one stays when the new one isn't all there", place.over("a.jpg", "half", batch, 9))
        assertEquals("new", all()["Trip/a.jpg"])
        assertEquals("A.JPG", place.over("A.JPG", "newest", batch)!!.name)
        assertEquals(mapOf("Trip/A.JPG" to "newest", "Trip/a (1).jpg" to "other"), all())
        // The same file under a number doesn't count when it should replace the one with its name.
        assertEquals(1 to 0, Place(docs, dir.path).run { find("a (1).jpg", "Trip", 5).size to find("a.jpg", "Trip", 5, exact = true).size })

        // Whatever goes wrong halfway, nothing is lost.
        for (step in 0..2) {
            batch.begins("")
            var n = 0
            val shaky = object : Docs by docs {
                // First the old one steps aside, then the new one gets the name, and only if that fails the old one goes back.
                override fun rename(doc: Doc, name: String) = if (n++ == step) throw IOException("no") else docs.rename(doc, name)
            }
            File(dir, "Trip").listFiles()!!.forEach { it.delete() }
            File(dir, "Trip/b.txt").writeText("old")
            val saved = Place(shaky, dir.path).over("b.txt", "new", batch)!!
            assertEquals("new", File(saved.id).readText())
            assertEquals("step $step", if (step == 2) mapOf("Trip/b.txt" to "new") else mapOf("Trip/b.txt" to "old", "Trip/b (1).txt" to "new"), all())
        }
        // Where nothing can be renamed, both stay.
        docs.renames = false
        File(dir, "Trip/b (1).txt").delete()
        batch.begins("")
        Place(docs, dir.path).over("b.txt", "newer", batch)
        assertEquals(2, all().size)
        docs.renames = true
        // A folder isn't a file.
        File(dir, "Trip/c.txt").mkdirs()
        assertEquals("c (1).txt", Place(docs, dir.path).over("c.txt", "file", batch)!!.name)
    }

    @Test fun `two files with the same name go out under different ones`() {
        val all = listOf(out("a.jpg", "image/jpeg", "").copy(ref = 1), out("A.jpg", "image/jpeg", "").copy(ref = 2), out("a.jpg", "image/jpeg", "").copy(ref = 1), out("noend", "", "").copy(ref = 3), out("noend", "", "").copy(ref = 4))
        assertEquals(listOf("a.jpg", "A (1).jpg", "noend", "noend (1)"), all.asFiles(emptyList()).map { it.name })
        assertEquals(listOf("a (1).jpg"), listOf(all[0]).asFiles(listOf(all[1])).map { it.name })
        assertEquals("the one in a folder is somewhere else", listOf("a.jpg"), listOf(all[0]).asFiles(listOf(out("a.jpg", "image/jpeg", "Trip"))).map { it.name })
    }

    @Test fun `lots of files are only looked at once`() {
        val lots = List(100_000) { out("$it.mca", "", "world/region ${it % 20}").copy(ref = it) }
        val one = Chosen.of(lots)
        assertTrue("the same one again", one === Chosen.of(lots) && one !== Chosen.of(lots.toList()))
        assertEquals(500_000L, one.bytes)
        assertEquals(1, one.bundles.size)

        var all: List<Int> = emptyList()
        val start = System.nanoTime()
        repeat(100_000) { all = all.with(it) }
        assertTrue("took ${(System.nanoTime() - start) / 1_000_000} ms", System.nanoTime() - start < 5_000_000_000)
        assertEquals(List(100_000) { it }, all)
        // Two that go on from the same one don't get in each other's way.
        val base = listOf(1, 2).with(3)
        val (left, right) = base.with(4) to base.with(5)
        assertEquals(listOf(listOf(1, 2, 3), listOf(1, 2, 3, 4), listOf(1, 2, 3, 5)), listOf(base, left, right))
        assertEquals(listOf(1, 2, 3, 5, 6), right.with(6))

        fun loose(n: Int) = listOf(out("$n", "", "").copy(ref = n))
        val folder = listOf(out("x", "", "Trip"))
        assertEquals(listOf(2, 1, 1), listOf(loose(1), emptyList(), loose(2), folder, loose(3)).together().map { it.size })
        assertEquals("That's a lot, so only the first 100,000 files are here", TOO_MANY)
    }
}

package app.filex

import app.filex.core.Going
import app.filex.core.OutFile
import app.filex.core.Sort
import app.filex.core.Spot
import app.filex.core.batches
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which files go to which folder on a computer. */
class GoingTest {
    private fun f(name: String, mime: String = "application/octet-stream", dir: String = "", album: Boolean = false) = OutFile("$dir/$name", name, mime, 1, dir, album)
    private val jpgs = listOf(f("a.jpg", "image/jpeg"), f("b.JPEG", "image/jpeg"))
    private val raw = f("a.dng")
    private val film = f("c.mov", "video/quicktime")
    private val essay = f("essay.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
    private val album = List(3) { f("$it.flac", "audio/flac", "Holocene", true) }
    private val folders = listOf(Spot("m", "Memories"), Spot("u", "Uni"))

    @Test fun `it knows what files are, also when the phone doesn't`() {
        assertEquals(
            listOf(Sort.PHOTOS, Sort.PHOTOS, Sort.VIDEOS, Sort.DOCUMENTS, Sort.APPS, Sort.MUSIC, Sort.DOCUMENTS, Sort.OTHER, Sort.OTHER),
            listOf(jpgs[1], raw, film, essay, f("x.apk", "application/vnd.android.package-archive"), f("x.dsf"), f("notes", "text/plain"), f("x.zip", "application/zip"), f("none")).map(Sort::of),
        )
    }

    @Test fun `they're split by kind, by format and one by one, and a folder stays together`() {
        val all = (album + essay + jpgs + film + raw).batches()
        assertEquals(listOf("Photos" to 3, "c.mov" to 1, "essay.docx" to 1, "Holocene" to 3), all.map { it.title to it.files.size })
        assertEquals(listOf("JPG" to 2, "a.dng" to 1), all[0].parts.map { it.title to it.files.size })
        assertEquals(listOf(true, false), listOf(all[0].byFormat, all[0].parts[0].byFormat))
        assertEquals(listOf("a.jpg", "b.JPEG"), all[0].parts[0].parts.map { it.title })
        assertEquals(listOf(0, 0, 0), all.drop(1).map { it.parts.size })
        assertEquals("every file is in there once", 8, all.flatMap { it.files }.toSet().size)
        // Photos alone are split by format right away, or one by one.
        assertEquals(listOf("JPG", "a.dng"), (jpgs + raw).batches().map { it.title })
        assertEquals(listOf("a.jpg", "b.JPEG"), jpgs.batches().map { it.title })
        assertEquals(listOf("a.dng"), listOf(raw).batches().map { it.title })
        assertEquals(listOf("Holocene"), album.batches().map { it.title })
    }

    @Test fun `what's chosen counts, then what was chosen before, and never a folder that's gone`() {
        val files = jpgs + film + essay
        val none = Going(folders)
        assertEquals(listOf(""), none.spots(files).toList())
        // All of it in one folder. Something that's added later follows.
        val one = none.copy(chosen = files.associate { it.ref to "m" })
        assertEquals("m", one.copy(chosen = emptyMap(), before = one.remember(files)).spot(raw))
        // Split up: each kind that stayed together is remembered.
        val some = none.copy(chosen = mapOf(jpgs[0].ref to "m", jpgs[1].ref to "m", film.ref to "", essay.ref to "u"))
        val next = Going(folders, before = Going.read(Going.write(some.remember(files))))
        assertEquals(listOf("m", "", "u", ""), listOf(raw, film, essay, f("x.zip")).map(next::spot))
        val apart = next.copy(chosen = mapOf(jpgs[0].ref to "u"))
        assertEquals("not when they went apart", "m", apart.remember(files)["PHOTOS"])
        assertEquals("", next.copy(offered = folders.drop(1)).spot(raw))
        assertEquals("", Going(emptyList(), mapOf(raw.ref to "m")).spot(raw))
        assertEquals(emptyMap<String, String>(), Going.read(null))
    }
}

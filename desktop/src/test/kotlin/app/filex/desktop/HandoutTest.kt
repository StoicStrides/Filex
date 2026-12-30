package app.filex.desktop

import app.filex.core.*
import app.filex.Front
import app.filex.Target
import app.filex.circles
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.nio.file.Files
import java.util.zip.ZipInputStream
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The page for people without Filex, the code that leads to it, the shared folders, and who has a circle. */
class HandoutTest {
    @get:Rule val tmp = TemporaryFolder()
    @Before fun open() { Lan.allowLoopback = true }
    @After fun close() { Lan.allowLoopback = false }

    private val here = InetAddress.getByName("127.0.0.1")
    private fun file(data: ByteArray, name: String, mime: String = "application/pdf", dir: String = "", size: Long = data.size.toLong()) = OutFile(data, name, mime, size, dir)
    @Volatile private var taken = Taken()
    private fun hand(vararg files: OutFile, use: (Handout) -> Unit) = Handout(files.toList(), "Toby <b>", here, { (it as ByteArray).inputStream() }) { taken = it }.use(use)
    private fun get(url: String, range: String? = null) = (URI(url).toURL().openConnection() as HttpURLConnection).apply { if (range != null) setRequestProperty("Range", range); readTimeout = 5_000 }
    private fun HttpURLConnection.bytes() = inputStream.use { it.readBytes() }

    /** What somebody could send who doesn't use a browser. */
    private fun raw(h: Handout, text: String): String = Socket(here, URI(h.url).port).use { s ->
        s.soTimeout = 15_000
        s.getOutputStream().write(text.toByteArray())
        runCatching { String(s.getInputStream().readBytes(), Charsets.ISO_8859_1) }.getOrDefault("")
    }

    @Test fun `everything arrives as it was, on its own and in one file`() {
        val a = Random.nextBytes(3_000_000)
        val b = Random.nextBytes(70_000)
        val names = arrayOf("été & \"co\".pdf", "x.jpg", "x.jpg")
        hand(file(a, names[0]), file(b, names[1], "image/jpeg"), file(ByteArray(0), names[2], dir = "Album/Disc 1")) { h ->
            val page = String(get(h.url).bytes())
            assertTrue("Toby &lt;b&gt;" in page && "<b>" !in page && "été &amp; &quot;co&quot;.pdf" in page && "Album/Disc 1/x.jpg" in page)
            assertEquals(1, taken.devices)
            val first = get("${h.url}/0/save")
            assertTrue(first.getHeaderField("Content-Disposition").startsWith("attachment; ") && "%C3%A9t%C3%A9" in first.getHeaderField("Content-Disposition"))
            assertArrayEquals(a, first.bytes())
            val photo = get("${h.url}/1")
            assertEquals("image/jpeg", photo.contentType)
            assertNull(photo.getHeaderField("Content-Disposition"))
            assertArrayEquals(b, photo.bytes())
            val all = LinkedHashMap<String, ByteArray>()
            ZipInputStream(ByteArrayInputStream(get("${h.url}/all").bytes())).use { z -> while (true) all[(z.nextEntry ?: break).name] = z.readBytes() }
            assertEquals(3, all.size)
            assertArrayEquals(a, all.values.first())
            assertTrue("Album/Disc 1/x.jpg" in all && "x.jpg" in all)
            for (i in 0..50) if (taken.files < 3 || taken.busy) Thread.sleep(20)
            assertEquals(Taken(1, 3, false), taken)
        }
    }

    @Test fun `a browser can go on where it stopped`() {
        val a = Random.nextBytes(100_000)
        hand(file(a, "a.mp4", "video/mp4")) { h ->
            for ((range, part) in listOf("bytes=0-1" to 0..1, "bytes=500-" to 500..99_999, "bytes=-10" to 99_990..99_999, "bytes=99999-200000" to 99_999..99_999)) {
                val c = get("${h.url}/0", range)
                assertEquals(206, c.responseCode)
                assertEquals("bytes ${part.first}-${part.last}/100000", c.getHeaderField("Content-Range"))
                assertArrayEquals(a.sliceArray(part), c.bytes())
            }
            for (range in listOf("bytes=100000-", "bytes=5-2", "bytes=-", "bytes=99999999999999999999-")) assertEquals(range, 416, get("${h.url}/0", range).responseCode)
        }
    }

    @Test fun `nobody gets anything without the link, or anything else with it`() {
        hand(file("secret".toByteArray(), "secret.html", "text/html"), file(byteArrayOf(1), "p.svg", "image/svg+xml")) { h ->
            val port = URI(h.url).port
            val key = h.url.substringAfterLast('/')
            for (path in listOf("", "/", "/all", "/0", "/x/0", "/${key.dropLast(1)}/0", "/${key}0/0", "/${key.uppercase().let { if (it == key) "x" else it }}", "/$key/2", "/$key/-1", "/$key/../0", "/$key/0/../../etc/passwd", "/$key/%2e%2e", "/$key/all/x", "/favicon.ico")) {
                val c = get("http://127.0.0.1:$port$path")
                assertEquals(path, 404, c.responseCode)
                assertFalse(path, key in c.headerFields.toString())
            }
            // Something that could do things in a browser is only ever saved.
            for (n in 0..1) get("${h.url}/$n").let { assertTrue(it.getHeaderField("Content-Disposition").startsWith("attachment")); assertEquals("application/octet-stream", it.contentType) }
            for (bad in listOf("POST /$key/0 HTTP/1.1\r\n\r\n", "DELETE /$key/0 HTTP/1.1\r\n\r\n", "GET\r\n\r\n", "\r\n\r\n", "GET /$key/0 HTTP/1.1 more\r\n\r\n", "x".repeat(9_000))) assertEquals(bad.take(20), "", raw(h, bad))
            assertFalse("secret" in raw(h, "HEAD /$key/0 HTTP/1.1\r\n\r\n").substringAfter("\r\n\r\n"))
            assertEquals("nobody opened it", 0, taken.devices)
        }
    }

    @Test fun `names can't add anything to the answer or get out of a folder`() {
        hand(file(byteArrayOf(1), "a\r\nSet-Cookie: x=1\r\n\"; .pdf"), file(byteArrayOf(2), "../../up.txt", dir = "../..")) { h ->
            val c = get("${h.url}/0")
            assertNull(c.getHeaderField("Set-Cookie"))
            assertArrayEquals(byteArrayOf(1), c.bytes())
            ZipInputStream(ByteArrayInputStream(get("${h.url}/all").bytes())).use { z -> while (true) (z.nextEntry ?: break).name.let { n -> assertTrue(n, n.split('/').none { it == ".." } && !n.startsWith("/") && '\n' !in n) } }
        }
    }

    @Test fun `half a file never looks like a whole one`() {
        hand(file(ByteArray(1_000), "short.bin", size = 5_000)) { h ->
            assertTrue(runCatching { get("${h.url}/0/save").bytes() }.isFailure)
            assertTrue(runCatching { ZipInputStream(ByteArrayInputStream(get("${h.url}/all").bytes())).use { z -> z.nextEntry; z.readBytes(); z.nextEntry } }.isFailure)
            Thread.sleep(100)
            assertEquals(0, taken.files)
        }
    }

    @Test(timeout = 40_000) fun `slow and greedy visitors don't keep others out, and it's gone when it's closed`() {
        lateinit var url: String
        hand(file(ByteArray(10), "a.bin")) { h ->
            url = h.url
            val idle = List(40) { Socket(here, URI(h.url).port) }
            Thread.sleep(300)
            // Those from one address are cut off beyond a few, and the others give up after ten seconds.
            Thread.sleep(11_000)
            assertEquals(10, get("${h.url}/0").bytes().size)
            idle.forEach { it.close() }
        }
        assertTrue(runCatching { get(url).bytes() }.isFailure)
        assertTrue("only on a network at home", runCatching { Handout(emptyList(), "x", InetAddress.getByName("8.8.8.8"), { null }) {} }.isFailure)
    }

    @Test fun `codes for a camera`() {
        val out = System.getenv("FILEX_CODES")?.let(::File)
        for (n in 1..104) {
            val text = "http://192.168.100.200:65535/".take(n).padEnd(n, 'a') .let { it.dropLast(1) + "0123456789abcdef"[n % 16] }
            val code = Qr.of(text)
            assertTrue(code.size in 21..41 && code.all { it.size == code.size })
            out?.let { File(it, "$n.txt").writeText(text + "\n" + code.joinToString("\n") { r -> r.joinToString("") { if (it) "1" else "0" } }) }
        }
        assertTrue(runCatching { Qr.of("a".repeat(107)) }.isFailure)
    }

    // --- Shared folders --------------------------------------------------------------------

    @Test fun `nothing outside a shared folder can be seen or had`() {
        val home = tmp.newFolder("home")
        val store = Store(home)
        val open = tmp.newFolder("open")
        val private = tmp.newFolder("private").also { File(it, "diary.txt").writeText("dear") }
        File(open, "a.txt").writeText("a")
        File(open, "Sub/Deep").mkdirs()
        File(open, "Sub/Deep/b.txt").writeText("b")
        File(open, ".hidden").writeText("x")
        Files.createSymbolicLink(File(open, "out").toPath(), private.toPath())
        Files.createSymbolicLink(File(open, "diary").toPath(), File(private, "diary.txt").toPath())
        Files.createSymbolicLink(File(open, "Sub/loop").toPath(), open.toPath())
        store.shared = listOf(Shared("s", "Open") to open)
        val shelf = OpenFolders(store, home)
        assertEquals("nobody, until the person says so", emptyList<Shared>(), shelf.shared("me"))
        store.setMayGet("me", true)
        assertEquals(listOf(Shared("s", "Open")), shelf.shared("me"))
        assertEquals(emptyList<Shared>(), shelf.shared("you"))
        assertEquals(setOf("a.txt", "Sub"), shelf.list("s", emptyList()).map { it.name }.toSet())
        for (way in listOf(listOf(".."), listOf("out"), listOf("Sub", ".."), listOf(private.path), listOf(""), listOf("."), listOf("Sub/Deep"), listOf("a.txt"), listOf("SUB"))) assertTrue("$way", runCatching { shelf.list("s", way) }.isFailure)
        for (name in listOf("diary", "out", "..", "../private/diary.txt", ".hidden", "a")) assertTrue(name, runCatching { shelf.collect("s", emptyList(), setOf(name)) }.isFailure)
        assertTrue(runCatching { shelf.list("other", emptyList()) }.isFailure)
        // Going round in a circle comes to an end.
        assertEquals(listOf("" to "a.txt", "Sub/Deep" to "b.txt"), shelf.collect("s", emptyList(), setOf("a.txt", "Sub")).map { it.dir to it.name }.filter { !it.first.startsWith("Sub/loop") }.sortedBy { it.first })
        // What belongs to Filex itself, with the keys in it, isn't there, whatever is shared.
        store.shared = listOf(Shared("t", "All") to tmp.root)
        assertFalse("home" in shelf.list("t", emptyList()).map { it.name })
        assertTrue(runCatching { shelf.list("t", listOf("home")) }.isFailure)
        store.shared = listOf(Shared("h", "Home") to home)
        assertEquals(emptyList<Entry>(), shelf.list("h", emptyList()))
        assertEquals("kept", listOf("h"), Store(home).shared.map { it.first.id })
        store.forget("me")
        assertEquals(emptyList<Shared>(), shelf.shared("me"))
    }

    // --- Circles ---------------------------------------------------------------------------

    private fun t(id: Int, peer: String, there: Boolean = true) = Target(id, peer, "Nearby", there, peer = peer)
    private fun names(front: Front, vararg all: Target, inside: String? = null, several: Boolean = true) = circles(all.toList(), front, inside, several).shown.map { it.name }

    @Test fun `never more than six circles, and people share one`() {
        val all = Array(9) { t(it + 1, "d$it", there = it != 0) }
        assertEquals(listOf("d1", "d2", "d3", "d4", "Everyone else", "QR code"), names(Front(), *all))
        assertEquals("the latest first", listOf("d7", "d5", "d1", "d2", "Everyone else", "QR code"), names(Front().used("d5").used("d7"), *all))
        val nick = Front().own("d6", "Nick").own("d7", " nick ").own("d8", "Liv")
        assertEquals("written in another way", "Nick", nick.owners["d7"])
        val pinned = nick.pin(nick.key("d6"), true).pin("d3", true)
        assertEquals(listOf("Nick", "d3", "d1", "d2", "Everyone else", "QR code"), names(pinned, *all))
        assertEquals("a circle for a person leads to their devices", listOf("d6", "d7", "Back"), names(pinned, *all, inside = pinned.key("d6")))
        assertEquals("someone with one device goes straight there", 9, circles(all.toList(), pinned.pin(pinned.key("d8"), true), null, true).shown.first { it.name == "Liv" }.id)
        assertEquals("not a fifth", 4, (0..4).fold(Front()) { f, i -> f.pin("d$i", true) }.pins.size)
        assertEquals("the code can go", listOf("d1", "Several phones"), names(Front(code = false), all[1]))
        assertEquals("nobody at all", listOf("Several phones", "QR code"), names(Front()))
        assertEquals("a circle for one more would be a waste", listOf("d1", "d2", "d3", "d4", "d5", "QR code"), names(Front(), *all.copyOfRange(1, 6), several = false))
        assertEquals(6, names(Front(), *all, several = false).size)
    }

    @Test fun `who has a circle is kept, and follows a new name`() {
        val f = Front().own("a", "Nick").own("b", "Nick").let { it.pin(it.key("a"), true) }.pin("c", true).used("c").copy(code = false)
        assertEquals(f, Front.read(f.write()))
        assertEquals(Front(), Front.read(null))
        assertEquals("the other one still has it", listOf("who nick", "c"), f.own("a", "Me").pins)
        assertEquals("both have gone", listOf("a", "c"), f.own("b", "Me").own("a", "").pins)
        assertEquals("a device takes its circle along", listOf("who nick", "who liv"), f.own("c", "Liv").pins)
        assertEquals(listOf("c"), f.without(listOf("a", "b")).pins)
        assertEquals("a name can't make a mess of the list", Front().own("a", "x\ty\nz"), Front.read(Front().own("a", "x\ty\nz").write()))
    }
}

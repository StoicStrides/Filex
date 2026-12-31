package app.filex

import app.filex.core.Watch
import app.filex.core.Spot
import app.filex.core.Shared
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import androidx.test.core.app.ApplicationProvider
import app.filex.core.Msg
import app.filex.core.Twice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File

/** Stands in for the part of Android that lets apps into a folder that the person picked. */
class FakeStorage : DocumentsProvider() {
    override fun onCreate() = true
    override fun queryRoots(projection: Array<String>?) = MatrixCursor(arrayOf())
    private fun cursor(files: List<File>, projection: Array<String>?) = MatrixCursor(projection!!).apply {
        for (f in files) addRow(projection.map { c ->
            when (c) {
                Document.COLUMN_DOCUMENT_ID -> id(f)
                Document.COLUMN_DISPLAY_NAME -> f.name
                Document.COLUMN_MIME_TYPE -> if (f.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream"
                Document.COLUMN_SIZE -> f.length()
                else -> null
            }
        })
    }
    private fun id(f: File) = "primary:" + f.relativeTo(home).path
    private fun file(id: String) = File(home, id.substringAfter(':'))
    override fun queryDocument(documentId: String, projection: Array<String>?) = cursor(listOf(file(documentId)), projection)
    override fun queryChildDocuments(parent: String, projection: Array<String>?, sortOrder: String?) = cursor(file(parent).listFiles()!!.toList(), projection)
    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode))
    override fun createDocument(parent: String, mimeType: String, displayName: String): String {
        val f = File(file(parent), displayName)
        check(if (mimeType == Document.MIME_TYPE_DIR) f.mkdir() else f.createNewFile())
        return id(f)
    }
    override fun deleteDocument(documentId: String) { check(file(documentId).delete()) }
    override fun renameDocument(documentId: String, displayName: String): String {
        val to = File(file(documentId).parentFile, displayName)
        check(!to.exists() && file(documentId).renameTo(to))
        return id(to)
    }
    override fun isChildDocument(parent: String, documentId: String) = documentId.startsWith(parent)

    companion object {
        lateinit var home: File
        const val AUTHORITY = "com.android.externalstorage.documents"
    }
}

/** Android's own folder access, from reading a folder to moving an album somewhere else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StorageTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<FilexApp>()
    private val places = HashMap<Kind, Uri>()
    private val received = ArrayList<Received>()
    private val storage by lazy { Storage(app, places::get) { received += it } }
    private fun tree(path: String) = DocumentsContract.buildTreeDocumentUri(FakeStorage.AUTHORITY, "primary:$path")

    @Before fun start() {
        FakeStorage.home = tmp.newFolder("phone")
        Robolectric.buildContentProvider(FakeStorage::class.java).create(ProviderInfo().apply {
            authority = FakeStorage.AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        })
    }

    private fun file(path: String, text: String = path) = File(FakeStorage.home, path).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun all(path: String) = File(FakeStorage.home, path).let { h -> h.walkTopDown().filter(File::isFile).map { it.relativeTo(h).path }.sorted().toList() }

    @Test fun `a picked folder can be read and sent`() {
        file("Music/Holocene/1.flac")
        file("Music/Holocene/Scans/cover.jpg")
        val files = storage.readFolder(tree("Music/Holocene"))
        assertEquals(listOf("Holocene" to "1.flac", "Holocene/Scans" to "cover.jpg"), files.map { it.dir to it.name })
        assertEquals("Music/Holocene/1.flac", storage.open(files[0].ref)!!.reader().readText())
        assertEquals(21L, files[0].size)
    }

    /** What Android had to say, for when something here fails. */
    private fun log() = ShadowLog.getLogs().filter { it.type >= android.util.Log.WARN }.takeLast(5)
        .joinToString("\n") { "${it.tag}: ${it.msg} ${it.throwable?.stackTraceToString().orEmpty().take(900)}" }

    @Test fun `folders and files can be made in a picked folder`() {
        File(FakeStorage.home, "Music").mkdirs()
        val docs = TreeDocs(app.contentResolver, tree("Music"))
        val folder = docs.create(docs.root, "Live", Document.MIME_TYPE_DIR) ?: throw AssertionError("no folder. ${log()}")
        val song = docs.create(folder.id, "1.flac", "application/octet-stream") ?: throw AssertionError("no file. ${log()}")
        assertEquals(4L, docs.write(song, "song".byteInputStream()))
        assertEquals("song", File(FakeStorage.home, "Music/Live/1.flac").readText())
        docs.delete(song)
        assertEquals(emptyList<String>(), all("Music"))
    }

    @Test fun `an album goes to the chosen music folder, cover and all, and can be moved on`() {
        file("Music/Albums/Other/a.flac")
        File(FakeStorage.home, "SD").mkdirs()
        places[Kind.MUSIC] = tree("Music/Albums")
        for ((name, mime) in listOf("1.flac" to "audio/flac", "cover.jpg" to "image/jpeg")) {
            val f = tmp.newFile().apply { writeText(name) }
            assertTrue(storage.save(f, Msg.Meta(1, name, mime, f.length(), "Holocene", true)))
        }
        assertEquals(log(), listOf("Holocene/1.flac", "Holocene/cover.jpg", "Other/a.flac"), all("Music/Albums"))
        assertEquals(setOf("Music/Albums"), received.map { it.where }.toSet())

        val steps = ArrayList<Int>()
        val moved = storage.move(received, tree("SD")) { steps += it }
        assertEquals(listOf(1, 2), steps)
        assertEquals(listOf("Holocene/1.flac", "Holocene/cover.jpg"), all("SD"))
        assertEquals("nothing else was touched", listOf("Other/a.flac"), all("Music/Albums"))
        assertEquals("1.flac", app.contentResolver.openInputStream(moved[0].uri)!!.reader().readText())
    }

    @Test fun `a newer file replaces the old one in a picked folder, and moving never replaces anything`() {
        file("Docs/plan.txt")
        File(FakeStorage.home, "SD").mkdirs()
        file("SD/plan.txt")
        places[Kind.FILES] = tree("Docs")
        fun save(what: String) = assertTrue(storage.save(tmp.newFile().apply { writeText(what) }, Msg.Meta(1, "plan.txt", "text/plain", what.length.toLong())))
        val prefs = Prefs(app)
        prefs.setTwice(Kind.FILES, Twice.REPLACE)
        try {
            // Music has its own way.
            assertEquals(listOf(Twice.BOTH, Twice.BOTH, Twice.REPLACE), Kind.entries.map(prefs::twice))
            assertTrue(storage.skips)
            storage.begins("")
            save("new")
            assertEquals(log(), listOf("plan.txt"), all("Docs"))
            assertEquals("new", File(FakeStorage.home, "Docs/plan.txt").readText())
            storage.move(received, tree("SD")) {}
            assertEquals(emptyList<String>(), all("Docs"))
            assertEquals(listOf("plan (1).txt", "plan.txt"), all("SD"))
            assertEquals("new", File(FakeStorage.home, "SD/plan (1).txt").readText())
        } finally {
            prefs.setTwice(Kind.FILES, Twice.BOTH)
        }
    }

    @Test fun `what can't be moved stays where it was`() {
        places[Kind.MUSIC] = tree("Music")
        File(FakeStorage.home, "Music").mkdirs()
        val f = tmp.newFile().apply { writeText("song") }
        assertTrue(storage.save(f, Msg.Meta(1, "1.flac", "audio/flac", 4, "Live", true)))
        assertEquals(received, storage.move(received, tree("not there")) {})
        assertEquals(listOf("Live/1.flac"), all("Music"))
    }

    @Test fun `what's sent to one of the person's own folders goes there, by the rules of that folder`() {
        for (f in listOf("Trip", "Backups", "Music/Albums")) File(FakeStorage.home, f).mkdirs()
        places[Kind.MUSIC] = tree("Music/Albums")
        val prefs = Prefs(app)
        val trip = Own.of(tree("Trip"))
        val backups = Own.of(tree("Backups")).copy(twice = Twice.REPLACE)
        assertEquals("Trip", trip.spot.name)
        prefs.own = listOf(trip, backups)
        assertEquals("kept", listOf(trip, backups), Prefs(app).own)
        fun send(text: String, place: String, name: String = "a.flac") = tmp.newFile().apply { writeText(text) }.let { storage.save(it, Msg.Meta(1, name, "audio/flac", it.length(), place = place)) }
        assertTrue(send("one", trip.spot.id) && send("two", trip.spot.id))
        assertEquals("both", listOf("a (1).flac", "a.flac").size, all("Trip").size)
        assertTrue(send("one", backups.spot.id))
        storage.begins("next")
        assertTrue(send("three", backups.spot.id))
        assertEquals(listOf("a.flac"), all("Backups"))
        assertEquals("three", File(FakeStorage.home, "Backups/a.flac").readText())
        assertEquals("nothing went with the music", emptyList<String>(), all("Music/Albums"))
        assertTrue("one that has been taken off the list", send("four", "0badf00d", "b.flac"))
        assertEquals(listOf("b.flac"), all("Music/Albums"))
        // Who gets to see them.
        assertEquals(emptyList<Spot>(), prefs.spots("liv"))
        prefs.setMayPick("liv", true)
        assertEquals(listOf("Sorted by type", "Trip", "Backups"), prefs.spots("liv").map { it.name })
        assertEquals(emptyList<Spot>(), prefs.spots("nick"))
        assertTrue(prefs.uses(tree("Trip")) && !prefs.uses(tree("Other")))
        prefs.own = emptyList()
        assertEquals("nothing to pick", emptyList<Spot>(), prefs.spots("liv"))
    }

    @Test fun `others only see what's in the shared folders, and only if they may`() {
        file("Music/Holocene/1.flac")
        file("Music/Holocene/Scans/cover.jpg")
        file("Music/.secret")
        file("Private/diary.txt")
        val prefs = Prefs(app)
        prefs.shared = listOf(Shared("m", "Music") to tree("Music"))
        val open = OpenFolders(prefs, app.contentResolver, storage::describe)
        assertEquals(emptyList<Shared>(), open.shared("me"))
        prefs.setMayGet("me", true)
        assertEquals(listOf("Music"), open.shared("me").map { it.name })
        assertEquals(emptyList<Shared>(), open.shared("you"))
        assertEquals(listOf("Holocene" to true), open.list("m", emptyList()).map { it.name to it.folder })
        for (way in listOf(listOf(".."), listOf("../Private"), listOf("primary:Private"), listOf(""), listOf("Holocene", ".."), listOf("Holocene", "1.flac"))) assertTrue("$way", runCatching { open.list("m", way) }.isFailure)
        for (name in listOf("..", ".secret", "../Private/diary.txt")) assertTrue(name, runCatching { open.collect("m", emptyList(), setOf(name)) }.isFailure)
        val all = open.collect("m", emptyList(), setOf("Holocene"))
        assertEquals(listOf("Holocene" to "1.flac", "Holocene/Scans" to "cover.jpg"), all.map { it.dir to it.name })
        assertEquals("Music/Holocene/1.flac", storage.open(all[0].ref)!!.reader().readText())
        assertTrue("Android keeps the access", prefs.uses(tree("Music")))
        prefs.remember("me", ByteArray(32)); prefs.rename("me", "x")
        prefs.forget("me")
        assertTrue(!prefs.mayGet("me") && prefs.secret("me") == null && prefs.name("me") == null)
    }

    @Test fun `everything in a watched folder is found, apart from what isn't worth sending`() {
        file("Music/Holocene/1.flac")
        file("Music/Holocene/Scans/cover.jpg")
        file("Music/note.txt")
        file("Music/.nomedia")
        file("Music/half.part")
        val prefs = Prefs(app)
        val w = Watch("w", "Music", tree("Music").toString(), "pc", "s", far = true)
        prefs.watches = listOf(w)
        prefs.into = "s"
        assertEquals(listOf(w), Prefs(app).watches)
        assertEquals("s", Prefs(app).into)
        assertTrue("Android keeps the access", prefs.uses(tree("Music")))
        val all = PhoneGrounds(app.contentResolver).look(w.folder)!!
        assertEquals(listOf("Holocene/1.flac", "Holocene/Scans/cover.jpg", "note.txt"), all.map { it.path }.sorted())
        assertEquals("Holocene", all.first { it.path == "Holocene/1.flac" }.file.dir)
        assertTrue("kept with the music", all.first { it.path == "Holocene/1.flac" }.file.album)
        assertEquals("Music/Holocene/1.flac", storage.open(all.first { it.path == "Holocene/1.flac" }.file.ref)!!.reader().readText())
        assertNull("not there isn't the same as empty", PhoneGrounds(app.contentResolver).look(tree("Nowhere").toString()))
    }
}

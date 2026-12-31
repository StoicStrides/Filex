package app.filex.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.unit.dp
import app.filex.Page
import app.filex.Person
import app.filex.WaysBack
import app.filex.core.Kept
import app.filex.core.LinkState
import app.filex.core.OutFile
import app.filex.core.Recent
import app.filex.core.Watch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import java.awt.dnd.DropTargetEvent
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.SwingUtilities

/** What a wide window has beside the middle. */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class SidesTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()
    private val done = CopyOnWriteArrayList<String>()
    private val ready = LinkState.Ready("Phone", true)
    private val file = OutFile(File("a.txt"), "a.txt", "text/plain", 4_000)
    private val ways = WaysBack()
    private var size by mutableStateOf(1_000.dp to 700.dp)
    private var state by mutableStateOf(
        DeskState(
            link = ready, devices = listOf(Device(1, ready, "p0")), offers = mapOf("p0" to emptyList()),
            people = listOf(Person("p0", "Phone", 0, ready), Person("p1", "Laptop", 0, LinkState.Searching, computer = true), Person("p2", "Tablet", -2, ready)),
            recent = listOf(Recent("Phone", 1_766_000_000_000, listOf(Kept("/x/song.flac", "song.flac")))), watches = listOf(Watch("w", "Scans", "D:/Scans", "p0")),
        ),
    )
    private val act = DeskActions(
        choose = { done += "choose" }, send = { done += "send" }, finish = { done += "finish" }, aim = { done += "aim $it" }, setSides = { state = state.copy(sides = it) },
        dropOn = { who, files -> done += "$who ${files.map { it.name }}" }, sendFiles = { done += "files for $it" }, sendFolder = { done += "folder for $it" },
        get = app.filex.GetActions(open = { done += "get from $it" }), openRecent = { done += "open ${it.name}"; null }, showRecent = { done += "show ${it.name}"; null },
    )

    private fun see() = rule.setContent { Box(Modifier.requiredSize(size.first, size.second)) { DeskScreen(state, act, version = "test", glass = false, ways = ways) } }
    private fun count(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().size

    @Test fun `the sides are there when there's room, and can be turned off`() {
        see()
        rule.onNodeWithText("Laptop").assertExists()
        rule.onNodeWithText("song.flac").assertExists()
        rule.onNodeWithText("Scans").assertExists()
        assertEquals("only once", 1, count("Recent"))
        for ((width, left, right) in listOf(Triple(800, 1, 0), Triple(690, 0, 0), Triple(480, 0, 0), Triple(1_000, 1, 1))) {
            size = width.dp to 700.dp
            rule.waitForIdle()
            assertEquals("$width", left, count("Laptop"))
            assertEquals("$width", right, count("song.flac"))
            assertEquals("always one way to get there", 1, count("Settings"))
            // What there was before keeps its room.
            val middle = rule.onNodeWithText("Choose files").fetchSemanticsNode().boundsInRoot.width
            assertTrue("$width: $middle", middle >= 330)
        }
        rule.onNodeWithText("Settings").performClick()
        rule.onNodeWithText("Layout").performClick()
        // The list is still beside it.
        rule.onNodeWithText("Saving files").assertExists()
        rule.onNodeWithText("Settings side by side").performClick()
        rule.waitForIdle()
        assertEquals(0, count("Saving files"))
        rule.onNodeWithText("Back").performClick()
        rule.onNodeWithText("Saving files").assertExists()
        rule.onNodeWithText("Layout").performClick()
        rule.onNodeWithText("Devices on the left").performClick()
        rule.onNodeWithText("Recent on the right").performClick()
        rule.onNodeWithText("Done").performClick()
        rule.waitForIdle()
        assertEquals(0, count("Laptop") + count("song.flac"))
        assertEquals(listOf(1, 1), listOf(count("Settings"), count("Recent")))
    }

    @Test fun `a device beside the middle can be clicked, also with the other button`() {
        see()
        fun menu(who: String, vararg all: String) {
            rule.onNodeWithText(who).performMouseInput { rightClick() }
            rule.waitForIdle()
            for (one in listOf("Send files", "Send a folder", "Get files", "Name and settings")) assertEquals("$who: $one", if (one in all) 1 else 0, count(one))
        }
        fun did(what: String, click: () -> Unit) { done.clear(); click(); rule.waitForIdle(); assertEquals(listOf(what), done.toList()) }
        did("files for p0") { rule.onNodeWithText("Phone").performClick() }
        did("files for p2") { rule.onNodeWithText("Tablet").performClick() }
        // "Get files" is a button in the middle, too.
        state = state.copy(offers = emptyMap())
        did("files for p0") { menu("Phone", "Send files", "Send a folder", "Name and settings"); rule.onNodeWithText("Send files").performClick() }
        did("folder for p0") { menu("Phone", "Send files", "Send a folder", "Name and settings"); rule.onNodeWithText("Send a folder").performClick() }
        done.clear()
        menu("Laptop", "Name and settings")
        rule.onNodeWithText("Name and settings").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Forget this device").assertExists()
        rule.onNodeWithText("Done").performClick()
        assertTrue("$done", done.isEmpty())
        did("open song.flac") { rule.onNodeWithText("song.flac").performClick() }
        // They're chosen already, so it's about who they're for.
        state = state.copy(files = listOf(file))
        rule.waitForIdle()
        did("aim 1") { rule.onAllNodesWithText("Phone").let { all -> all[all.fetchSemanticsNodes().indexOfFirst { it.boundsInRoot.left < 200 }].performClick() } }
        rule.onNodeWithText("Scans").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Stop watching").assertExists()
    }

    @Test fun `the keys do what the screen says, and nothing behind a page`() {
        see()
        rule.waitForIdle()
        ways.on!!()
        assertEquals(listOf("choose"), done.toList())
        assertTrue(ways.idle)
        rule.runOnIdle { ways.settings!!() }
        rule.waitForIdle()
        rule.onNodeWithText("Shared folders").assertExists()
        assertNull(ways.on)
        assertFalse(ways.idle)
        // Something to agree with has to be clicked.
        rule.runOnIdle { ways.go() }
        for (s in listOf(state.copy(browse = app.filex.core.Browse("p0", "Phone", emptyList())), state.copy(news = listOf(app.filex.core.News(1, listOf("New")))))) {
            state = s
            rule.waitForIdle()
            assertNull(ways.on)
            assertFalse(ways.idle)
        }
    }

    @Test fun `what's chosen is kept`() {
        val home = tmp.newFolder()
        assertEquals(Sides(), Store(home).sides)
        Store(home).apply { sides = Sides(false, true, false); window = 1_200 to 800 }
        assertEquals(Sides(false, true, false), Store(home).sides)
        assertEquals(1_200 to 800, Store(home).window)
        for (odd in listOf("", "x", "true,false", "1,2,3,4")) assertEquals(Sides(), Sides.read(odd))
    }

    private class Dragged(val files: List<File>) : Transferable {
        override fun getTransferDataFlavors() = arrayOf(DataFlavor.javaFileListFlavor)
        override fun isDataFlavorSupported(flavor: DataFlavor) = flavor == DataFlavor.javaFileListFlavor
        override fun getTransferData(flavor: DataFlavor) = files
    }

    private fun all(c: Component): List<Component> = listOf(c) + if (c is Container) c.components.flatMap(::all) else emptyList()

    /** In a real window, because that's what Windows drops them on. */
    @Test fun `files go to the device that they're dropped on, and only when it can be seen`() {
        assumeFalse("needs a screen", GraphicsEnvironment.isHeadless())
        fun <T> on(what: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(what) }; return r!!.getOrThrow() }
        var over by mutableStateOf(false)
        val middle = object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { over = true }
            override fun onExited(event: DragAndDropEvent) { over = false }
            override fun onDrop(event: DragAndDropEvent) = true.also { done += "middle ${filesIn(event.awtTransferable).map { it.name }}" }
        }
        val window = on {
            ComposeWindow().apply {
                setSize(1_000, 700)
                setContent { Box(Modifier.fillMaxSize().dragAndDropTarget({ true }, middle)) { DeskScreen(this@SidesTest.state, act, version = "test", glass = false, ways = ways) } }
                isVisible = true
            }
        }
        try {
            Thread.sleep(1_500)
            // They're all below one title.
            fun row(i: Int) = Point(120, 76 + 40 * i)
            val target = on { all(window).first { it.dropTarget != null }.dropTarget }
            fun drop(at: Point, vararg names: String) {
                val what = Dragged(names.map(::File))
                class Drag(at: Point) : DropTargetDragEvent(target.dropTargetContext, at, DnDConstants.ACTION_COPY, DnDConstants.ACTION_COPY) {
                    override fun getTransferable() = what
                    override fun acceptDrag(op: Int) = Unit
                    override fun rejectDrag() = Unit
                    override fun isDataFlavorSupported(df: DataFlavor) = what.isDataFlavorSupported(df)
                }
                on { target.dragEnter(Drag(Point(500, 300))) }
                on { target.dragOver(Drag(Point(500, 301))) }
                on { target.dragOver(Drag(at)) }
                Thread.sleep(150)
                on {
                    target.drop(object : DropTargetDropEvent(target.dropTargetContext, at, DnDConstants.ACTION_COPY, DnDConstants.ACTION_COPY) {
                        override fun getTransferable() = what
                        override fun acceptDrop(op: Int) = Unit
                        override fun rejectDrop() = Unit
                        override fun dropComplete(success: Boolean) = Unit
                    })
                }
                Thread.sleep(150)
            }
            fun did(what: String, at: Point, name: String) { done.clear(); drop(at, name); assertEquals(listOf(what), done.toList()) }
            val phone = row(0); val laptop = row(1); val tablet = row(2)
            did("p0 [a.jpg]", phone, "a.jpg")
            did("p2 [b.jpg]", tablet, "b.jpg")
            did("middle [c.jpg]", Point(500, 400), "c.jpg")
            // It can't be reached, so they're only chosen.
            did("middle [d.jpg]", laptop, "d.jpg")
            // Settings covers everyone.
            on { ways.settings!!() }
            Thread.sleep(800)
            did("middle [e.jpg]", phone, "e.jpg")
        } finally {
            on { window.dispose() }
        }
    }
}

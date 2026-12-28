package app.filex.desktop

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.SwingUtilities

/** A finger on a touchscreen does on a PC what it does on a phone. On Windows it's a real one, as far as Windows can tell. */
class TouchTest {
    private val scroll = ScrollState(0)
    private val list = LazyListState()
    private val clicked = CopyOnWriteArrayList<String>()
    @Volatile private var pulled = 0f
    private var typed by mutableStateOf("")
    @Volatile private var focused = false
    private lateinit var window: ComposeWindow
    private lateinit var canvas: Component
    private val heard = CopyOnWriteArrayList<String>()

    private fun <T> onScreen(what: () -> T): T {
        var it: Result<T>? = null
        SwingUtilities.invokeAndWait { it = runCatching(what) }
        return it!!.getOrThrow()
    }

    private fun wait(what: String, test: () -> Boolean) {
        val end = System.currentTimeMillis() + 8_000
        while (!onScreen(test)) {
            assertTrue("$what: scrolled ${scroll.value}, list ${list.firstVisibleItemIndex}, clicked $clicked, pulled $pulled, heard ${heard.takeLast(30)}", System.currentTimeMillis() < end)
            Thread.sleep(30)
        }
    }

    private fun all(c: Component): List<Component> = listOf(c) + if (c is Container) c.components.flatMap(::all) else emptyList()

    /** From the top: a column that scrolls, a list, and something to pull. Each is 200 high. Then there's a field to type in. */
    private fun show() {
        window = onScreen {
            ComposeWindow().apply {
                setSize(400, 700)
                setLocation(80, 40)
                isAlwaysOnTop = true
                setContent {
                    Column(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxWidth().height(200.dp).verticalScroll(scroll)) {
                            for (n in 0 until 100) Box(Modifier.fillMaxWidth().height(40.dp).clickable { clicked += "row $n" })
                        }
                        LazyColumn(Modifier.fillMaxWidth().height(200.dp), list) {
                            items(100) { n -> Box(Modifier.fillMaxWidth().height(40.dp).clickable { clicked += "item $n" }) }
                        }
                        Box(Modifier.fillMaxWidth().height(200.dp).draggable(rememberDraggableState { pulled += it }, Orientation.Vertical))
                        BasicTextField(typed, { typed = it }, Modifier.fillMaxWidth().height(40.dp).onFocusChanged { focused = it.isFocused })
                    }
                }
                isVisible = true
                toFront()
            }
        }
        wait("open") { window.isShowing && scroll.maxValue in 1 until Int.MAX_VALUE }
        assertTrue("the listeners are where they're expected", onScreen { window.feelFingers() })
        canvas = onScreen { all(window).first { c -> c.mouseListeners.any { it.javaClass.name.endsWith("Fingers") } } }
        onScreen {
            java.awt.Toolkit.getDefaultToolkit().addAWTEventListener({ e -> heard += "${e.toString().substringBefore(',').substringAfterLast('.')}${(e as MouseEvent).point.let { " ${it.x} ${it.y}" }}" }, java.awt.AWTEvent.MOUSE_EVENT_MASK or java.awt.AWTEvent.MOUSE_MOTION_EVENT_MASK)
        }
    }

    private fun tryAll(finger: Finger) {
        finger.swipe(100 to 180, 100 to 60)
        // The ARM machine that this runs on asks how it should be set up, all over the screen.
        if (onWindows && System.getProperty("os.arch") == "aarch64") assumeFalse("something else is in front", heard.isEmpty())
        wait("a swipe scrolls") { scroll.value > 80 }
        wait("and then it stops") { !scroll.isScrollInProgress }
        assertEquals("without a click on what's under it", emptyList<String>(), clicked)
        val before = onScreen { scroll.value }
        finger.swipe(100 to 60, 100 to 180)
        wait("the other way") { scroll.value < before - 80 }
        wait("it stops") { !scroll.isScrollInProgress }

        finger.swipe(100 to 380, 100 to 230)
        wait("a list as well") { list.firstVisibleItemIndex > 1 }
        wait("it stops") { !list.isScrollInProgress }
        assertEquals(emptyList<String>(), clicked)

        finger.swipe(100 to 560, 100 to 440)
        wait("something is pulled") { pulled < -60 }

        val row = onScreen { ((scroll.value / canvas.graphicsConfiguration.defaultTransform.scaleX + 100) / 40).toInt() }
        finger.swipe(100 to 100, 100 to 100)
        wait("a tap is a click") { clicked.isNotEmpty() }
        assertEquals(listOf("row $row"), clicked)
        finger.swipe(100 to 615, 100 to 615)
        wait("a field can be typed in") { focused }
    }

    private fun interface Finger { fun swipe(from: Pair<Int, Int>, to: Pair<Int, Int>) }

    @Test fun `a finger scrolls, pulls and taps`() {
        assumeFalse("no screen here", GraphicsEnvironment.isHeadless())
        onScreen { checkFingers() }
        show()
        try {
            tryAll(if (onWindows) Screen() else Finger { from, to ->
                // What Java makes of a finger on Windows.
                val insides = Class.forName("sun.awt.AWTAccessor").getMethod("getMouseEventAccessor").invoke(null)
                val mark = Class.forName("sun.awt.AWTAccessor\$MouseEventAccessor").getMethod("setCausedByTouchEvent", MouseEvent::class.java, Boolean::class.java)
                fun send(id: Int, x: Int, y: Int, touch: Boolean) = SwingUtilities.invokeAndWait {
                    val e = MouseEvent(canvas, id, System.currentTimeMillis(), if (id == MouseEvent.MOUSE_PRESSED || id == MouseEvent.MOUSE_DRAGGED) InputEvent.BUTTON1_DOWN_MASK else 0, x, y, 1, false, if (id == MouseEvent.MOUSE_PRESSED || id == MouseEvent.MOUSE_RELEASED) MouseEvent.BUTTON1 else 0)
                    mark.invoke(insides, e, touch)
                    canvas.dispatchEvent(e)
                }
                // Windows brings the mouse along first.
                send(MouseEvent.MOUSE_ENTERED, from.first, from.second, false)
                send(MouseEvent.MOUSE_MOVED, from.first, from.second, false)
                send(MouseEvent.MOUSE_PRESSED, from.first, from.second, true)
                for (n in 1..12) {
                    Thread.sleep(8)
                    if (from != to) send(MouseEvent.MOUSE_DRAGGED, from.first + (to.first - from.first) * n / 12, from.second + (to.second - from.second) * n / 12, false)
                }
                send(MouseEvent.MOUSE_RELEASED, to.first, to.second, true)
            })
            aMouseIsStillAMouse()
        } finally {
            onScreen { window.dispose() }
        }
    }

    private fun aMouseIsStillAMouse() {
        val before = onScreen { scroll.value }
        clicked.clear()
        fun send(id: Int, y: Int) = SwingUtilities.invokeAndWait {
            canvas.dispatchEvent(MouseEvent(canvas, id, System.currentTimeMillis(), if (id == MouseEvent.MOUSE_RELEASED) 0 else InputEvent.BUTTON1_DOWN_MASK, 100, y, 1, false, if (id == MouseEvent.MOUSE_DRAGGED) 0 else MouseEvent.BUTTON1))
        }
        send(MouseEvent.MOUSE_PRESSED, 180)
        for (y in 170 downTo 60 step 10) send(MouseEvent.MOUSE_DRAGGED, y)
        send(MouseEvent.MOUSE_RELEASED, 60)
        Thread.sleep(200)
        // A row that's pressed comes into view as a whole, and it's 40 high.
        assertTrue("a mouse doesn't scroll by dragging", kotlin.math.abs(onScreen { scroll.value } - before) < 40 * canvas.graphicsConfiguration.defaultTransform.scaleX)
        send(MouseEvent.MOUSE_PRESSED, 100)
        send(MouseEvent.MOUSE_RELEASED, 100)
        wait("a click is a click") { clicked.isNotEmpty() }
    }

    /** Has Windows believe that there's a finger on its screen. */
    private inner class Screen : Finger {
        private val user = Native("user32")
        private val inject = user.numbers("InjectTouchInput", 'I', "IL")
        private val place = user.space(SIZE)
        init { check(user.numbers("InitializeTouchInjection", 'I', "II").invokeWithArguments(1, 1) as Int != 0) { "Windows doesn't take fingers here" } }

        private fun tell(flags: Int, at: Point) {
            val b: ByteBuffer = user.look(place, SIZE).order(ByteOrder.nativeOrder())
            for (n in 0 until SIZE.toInt()) b.put(n, 0)
            b.putInt(0, 2) // A finger.
            b.putInt(12, flags)
            b.putInt(32, at.x).putInt(36, at.y)
            // How big it is, which way it points, and how hard it presses.
            b.putInt(100, 1 or 2 or 4)
            b.putInt(104, at.x - 2).putInt(108, at.y - 2).putInt(112, at.x + 2).putInt(116, at.y + 2)
            b.putInt(136, 90).putInt(140, 512)
            check(inject.invokeWithArguments(1, place) as Int != 0) { "Windows didn't take the finger" }
        }

        override fun swipe(from: Pair<Int, Int>, to: Pair<Int, Int>) {
            val corner = onScreen { canvas.locationOnScreen }
            val scale = onScreen { canvas.graphicsConfiguration.defaultTransform.scaleX }
            fun at(part: Double) = Point(((corner.x + from.first + (to.first - from.first) * part) * scale).toInt(), ((corner.y + from.second + (to.second - from.second) * part) * scale).toInt())
            tell(IN_RANGE or IN_CONTACT or DOWN, at(0.0))
            for (n in 1..12) {
                Thread.sleep(10)
                tell(IN_RANGE or IN_CONTACT or UPDATE, at(n / 12.0))
            }
            tell(UP, at(1.0))
            Thread.sleep(700)
        }
    }

    private companion object {
        /** Of a POINTER_TOUCH_INFO. */
        const val SIZE = 144L
        const val IN_RANGE = 2
        const val IN_CONTACT = 4
        const val DOWN = 0x10000
        const val UPDATE = 0x20000
        const val UP = 0x40000
    }
}

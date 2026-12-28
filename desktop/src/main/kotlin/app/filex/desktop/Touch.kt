package app.filex.desktop

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.scene.ComposeScenePointer
import java.awt.Component
import java.awt.Container
import java.awt.event.MouseEvent
import java.awt.event.MouseListener
import java.awt.event.MouseMotionListener
import java.lang.reflect.Method

/**
 * On a touchscreen, Windows and Java turn a finger into a mouse. A click is a click, but nothing scrolls when a mouse is
 * dragged. So this tells everything on the screen that it's a finger, and then it does what it does on a phone. A real
 * mouse goes the way it always went. True when it's in place. If it can't be, because the insides of Compose have changed,
 * everything stays as it was.
 */
@OptIn(InternalComposeUiApi::class)
fun Container.feelFingers(): Boolean {
    var found = false
    for (c in everything()) for (l in c.mouseListeners) {
        if (l !is MouseMotionListener || !l.javaClass.name.startsWith(MEDIATOR) || l !in c.mouseMotionListeners) continue
        val fingers = runCatching { Fingers(l, l, sceneOf(l), causedByTouch()) }.getOrNull() ?: continue
        c.removeMouseListener(l)
        c.removeMouseMotionListener(l)
        c.addMouseListener(fingers)
        c.addMouseMotionListener(fingers)
        found = true
    }
    return found
}

private const val MEDIATOR = "androidx.compose.ui.scene.ComposeSceneMediator"

private fun Component.everything(): List<Component> = listOf(this) + if (this is Container) components.flatMap { it.everything() } else emptyList()

@OptIn(InternalComposeUiApi::class)
private fun sceneOf(listener: Any): ComposeScene {
    val mediator = listener.javaClass.declaredFields.single { it.type.name == MEDIATOR }.apply { isAccessible = true }.get(listener)
    return mediator.javaClass.getDeclaredMethod("getScene").apply { isAccessible = true }.invoke(mediator) as ComposeScene
}

/** Java knows when a finger went down, but only tells its own parts. */
private fun causedByTouch(): (MouseEvent) -> Boolean {
    val insides = Class.forName("sun.awt.AWTAccessor").getMethod("getMouseEventAccessor").invoke(null)
    val method: Method = Class.forName("sun.awt.AWTAccessor\$MouseEventAccessor").getMethod("isCausedByTouchEvent", MouseEvent::class.java)
    return { method.invoke(insides, it) as Boolean }
}

@OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
private class Fingers(
    private val clicks: MouseListener, private val moves: MouseMotionListener, private val scene: ComposeScene, private val touches: (MouseEvent) -> Boolean,
) : MouseListener, MouseMotionListener {
    /** Which finger it is, one after the other, or null while none is down. */
    private var finger: Long? = null
    private var last = 0L

    override fun mousePressed(e: MouseEvent) {
        if (e.button != MouseEvent.BUTTON1 || !touches(e)) return clicks.mousePressed(e)
        lost()
        // Windows brings the mouse along to where the finger is. While that's over something, Compose doesn't look at fingers.
        clicks.mouseExited(MouseEvent(e.component, MouseEvent.MOUSE_EXITED, e.`when`, 0, e.x, e.y, 0, false))
        finger = ++last
        tell(PointerEventType.Press, e, true)
    }

    override fun mouseDragged(e: MouseEvent) = if (finger == null) moves.mouseDragged(e) else tell(PointerEventType.Move, e, true)

    override fun mouseReleased(e: MouseEvent) {
        if (finger == null || e.button != MouseEvent.BUTTON1) return clicks.mouseReleased(e)
        tell(PointerEventType.Release, e, false)
        finger = null
    }

    private fun tell(what: PointerEventType, e: MouseEvent, down: Boolean) {
        val scale = e.component.graphicsConfiguration.defaultTransform.scaleX.toFloat()
        val at = Offset(e.x * scale, e.y * scale)
        scene.sendPointerEvent(what, listOf(ComposeScenePointer(PointerId(finger!!), at, down, PointerType.Touch)), timeMillis = e.`when`)
    }

    // The mouse that Windows makes of it also comes and goes. That isn't a finger.
    override fun mouseClicked(e: MouseEvent) = clicks.mouseClicked(e)
    override fun mouseEntered(e: MouseEvent) = if (finger == null) clicks.mouseEntered(e) else Unit
    override fun mouseExited(e: MouseEvent) = if (finger == null) clicks.mouseExited(e) else Unit
    override fun mouseMoved(e: MouseEvent) {
        // Nothing is held down any more, so Windows kept the end of it to itself.
        lost()
        moves.mouseMoved(e)
    }

    private fun lost() {
        if (finger != null) scene.cancelPointerInput()
        finger = null
    }
}

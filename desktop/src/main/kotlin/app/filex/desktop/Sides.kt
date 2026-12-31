package app.filex.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.Corner
import app.filex.LocalTone
import app.filex.Page
import app.filex.Person
import app.filex.Scene
import app.filex.core.Kept
import app.filex.core.LinkState
import app.filex.core.Recent
import app.filex.files
import app.filex.surface
import app.filex.whenWas
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.File

/** What a wide window has beside the middle, and whether Settings has its list next to the page. The person can turn off each of them. */
data class Sides(val devices: Boolean = true, val recent: Boolean = true, val settings: Boolean = true) {
    fun write() = "$devices,$recent,$settings"

    companion object {
        /** The middle always has as much room as it had before there was anything beside it. */
        val MIDDLE = 460.dp
        val LEFT = 236.dp
        val RIGHT = 256.dp
        fun read(text: String?) = text?.split(',')?.map { it != "false" }?.takeIf { it.size == 3 }?.let { Sides(it[0], it[1], it[2]) } ?: Sides()
    }
}

/** How wide each side is in a window of this width. Nothing, when the middle would have to give way for it. */
internal fun DeskState.sides(width: Dp): Pair<Dp, Dp> {
    val left = if (sides.devices && people.isNotEmpty() && width >= Sides.LEFT + Sides.MIDDLE) Sides.LEFT else 0.dp
    val right = if (sides.recent && (recent.isNotEmpty() || watches.isNotEmpty()) && width - left >= Sides.RIGHT + Sides.MIDDLE) Sides.RIGHT else 0.dp
    return left to right
}

@Composable
private fun Title(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(start = 12.dp, top = 14.dp, bottom = 4.dp), color = LocalTone.current.soft, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)

/** One line in a panel. The other mouse button opens [menu], if there's something in it. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Line(
    title: String, detail: String? = null, modifier: Modifier = Modifier, lit: Boolean = false, dim: Boolean = false, says: String? = null,
    mark: (DrawScope.(Color) -> Unit)? = null, there: Boolean? = null, menu: List<Pair<String, () -> Unit>> = emptyList(), onClick: () -> Unit,
) {
    val tone = LocalTone.current
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    var open by remember { mutableStateOf<DpOffset?>(null) }
    val shape = RoundedCornerShape(14.dp)
    Box {
        Row(
            modifier.fillMaxWidth().clip(shape).background(if (lit) tone.ink.copy(alpha = 0.16f) else if (hovered || open != null) tone.ink.copy(alpha = 0.07f) else Color.Transparent)
                .then(if (lit) Modifier.border(1.5.dp, tone.ink.copy(alpha = 0.5f), shape) else Modifier)
                .onPointerEvent(PointerEventType.Press) { e ->
                    if (e.button == PointerButton.Secondary && menu.isNotEmpty()) e.changes.first().let { open = DpOffset(it.position.x.toDp(), it.position.y.toDp()); it.consume() }
                }
                .clickable(touch, null, role = Role.Button, onClick = onClick).semantics { if (says != null) stateDescription = says }
                .heightIn(min = 40.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
        ) {
            if (mark != null) Canvas(Modifier.size(18.dp)) { mark(if (dim) tone.soft else tone.ink) }
            Column(Modifier.weight(1f)) {
                Text(title, color = if (dim) tone.soft else tone.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (detail != null) Text(detail, color = tone.soft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (there != null) Canvas(Modifier.size(8.dp)) { if (there) drawCircle(tone.ink) else drawCircle(tone.soft, size.minDimension / 2 - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx())) }
        }
        DropdownMenu(open != null, { open = null }, offset = (open ?: DpOffset.Zero).let { DpOffset(it.x, it.y - 40.dp) }, shape = RoundedCornerShape(18.dp), containerColor = tone.card, border = androidx.compose.foundation.BorderStroke(1.dp, tone.ink.copy(alpha = 0.1f))) {
            for ((text, go) in menu) Text(
                text, Modifier.clickable(role = Role.Button) { open = null; go() }.padding(horizontal = 18.dp, vertical = 11.dp).width(180.dp), color = tone.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium,
            )
        }
    }
}

private fun DrawScope.phone(ink: Color) = drawRoundRect(ink, Offset(size.width * 0.24f, size.height * 0.04f), Size(size.width * 0.52f, size.height * 0.92f), CornerRadius(size.width * 0.14f), style = Stroke(size.width * 0.1f))
private fun DrawScope.screen(ink: Color) {
    drawRoundRect(ink, Offset(size.width * 0.05f, size.height * 0.14f), Size(size.width * 0.9f, size.height * 0.56f), CornerRadius(size.width * 0.12f), style = Stroke(size.width * 0.1f))
    drawLine(ink, Offset(size.width * 0.3f, size.height * 0.9f), Offset(size.width * 0.7f, size.height * 0.9f), size.width * 0.1f, StrokeCap.Round)
}
private fun DrawScope.squares(ink: Color) {
    val w = size.width
    for ((x, y) in listOf(0.06f to 0.06f, 0.58f to 0.06f, 0.06f to 0.58f)) drawRoundRect(ink, Offset(x * w, y * w), Size(0.36f * w, 0.36f * w), CornerRadius(0.07f * w), style = Stroke(0.1f * w))
    for ((x, y) in listOf(0.56f to 0.56f, 0.8f to 0.8f, 0.8f to 0.56f, 0.56f to 0.8f)) drawRect(ink, Offset(x * w, y * w), Size(0.15f * w, 0.15f * w))
}
private fun DrawScope.lines(ink: Color) {
    val w = size.width
    for ((y, x) in listOf(0.22f to 0.68f, 0.5f to 0.32f, 0.78f to 0.6f)) {
        drawLine(ink, Offset(0.08f * w, y * w), Offset(0.92f * w, y * w), 0.1f * w, StrokeCap.Round)
        drawCircle(ink, 0.13f * w, Offset(x * w, y * w))
    }
}
private fun DrawScope.folder(ink: Color) {
    val w = size.width
    drawRoundRect(ink, Offset(0.05f * w, 0.26f * w), Size(0.9f * w, 0.58f * w), CornerRadius(0.1f * w), style = Stroke(0.1f * w))
    drawLine(ink, Offset(0.12f * w, 0.17f * w), Offset(0.4f * w, 0.17f * w), 0.1f * w, StrokeCap.Round)
}

/** Everyone, those of one person together. A click sends something, and files can be dropped right onto one of them. */
@Composable
internal fun DevicesSide(s: DeskState, act: DeskActions, /** Nothing is in front of it. */ clear: () -> Boolean, code: () -> Unit, settings: (page: String?) -> Unit, modifier: Modifier) = Column(
    modifier.width(Sides.LEFT).fillMaxHeight().padding(start = 12.dp, top = 12.dp, bottom = 12.dp).surface(26.dp, LocalTone.current.card).padding(8.dp),
) {
    val (owned, others) = s.people.partition { it.peer in s.front.owners }
    val now = s.aim?.peer.takeIf { s.files.isNotEmpty() }
    @Composable
    fun rows(all: List<Person>) { for (p in all) key(p.peer) { DeviceLine(p, s, act, clear, p.peer == now) { settings(Page.DEVICE + p.peer) } } }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        for ((_, all) in owned.groupBy { s.front.key(it.peer) }.toSortedMap()) {
            Title(s.front.owners.getValue(all[0].peer))
            rows(all)
        }
        if (others.isNotEmpty()) {
            Title(if (owned.isEmpty()) "Devices" else "Others")
            rows(others)
        }
    }
    if (s.front.code) Line("QR code", mark = { squares(it) }, onClick = code)
    Line("Settings", mark = { lines(it) }) { settings(null) }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun DeviceLine(p: Person, s: DeskState, act: DeskActions, clear: () -> Boolean, picked: Boolean, settings: () -> Unit) {
    val here = s.there(p.peer)
    // Those far away get things later, too.
    val takes = here || p.on
    var over by remember { mutableStateOf(false) }
    val drop by rememberUpdatedState { files: List<File> -> act.dropOn(p.peer, files) }
    // Files being dragged would find it below a page that covers it, and go to someone that can't be seen.
    val free by rememberUpdatedState { clear() && takes }
    val target = remember {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { over = free() }
            override fun onExited(event: DragAndDropEvent) { over = false }
            override fun onEnded(event: DragAndDropEvent) { over = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                over = false
                if (!free()) return false
                val files = runCatching { filesIn(event.awtTransferable) }.getOrDefault(emptyList())
                if (files.isNotEmpty()) drop(files)
                return files.isNotEmpty()
            }
        }
    }
    Line(
        if (over) "Drop to send" else p.name,
        modifier = Modifier.dragAndDropTarget({ e -> free() && e.awtTransferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor) }, target),
        lit = over || picked, dim = !takes, says = if (here) "Connected" else if (p.link is LinkState.Ready) "Far away" else "Not connected",
        mark = { if (p.computer) screen(it) else phone(it) }, there = here || p.link is LinkState.Ready,
        menu = listOfNotNull(
            ("Send files" to { act.sendFiles(p.peer) }).takeIf { takes }, ("Send a folder" to { act.sendFolder(p.peer) }).takeIf { takes },
            ("Get files" to { act.get.open(p.peer) }).takeIf { p.peer in s.offers }, "Name and settings" to settings,
        ),
    ) {
        val to = s.targets.firstOrNull { it.peer == p.peer }
        when {
            !takes -> settings()
            // They're chosen already, so this says who they're for.
            (s.scene == Scene.CHOSEN || s.scene == Scene.ARMED) && to != null -> act.aim(to.id)
            else -> act.sendFiles(p.peer)
        }
    }
}

/** What came lately, and the folders that are watched. */
@Composable
internal fun RecentSide(s: DeskState, act: DeskActions, all: () -> Unit, settings: (page: String) -> Unit, modifier: Modifier) = Column(
    modifier.width(Sides.RIGHT).fillMaxHeight().padding(end = 12.dp, top = 12.dp, bottom = 12.dp).surface(26.dp, LocalTone.current.card).verticalScroll(rememberScrollState()).padding(8.dp),
) {
    if (s.recent.isNotEmpty()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Title("Recent", Modifier.weight(1f))
            Text("All", Modifier.padding(top = 8.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = all).padding(horizontal = 12.dp, vertical = 6.dp), color = LocalTone.current.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        for (r in s.recent.take(8)) key(r.at) {
            r.files.firstOrNull()?.let { RecentLine(r, it, act) }
        }
    }
    if (s.watches.isNotEmpty()) {
        Title("Watched folders")
        for (w in s.watches) key(w.id) { Line(w.name, s.watching.words(w), mark = { folder(it) }) { settings(Page.WATCH + w.id) } }
    }
}

@Composable
private fun RecentLine(r: Recent, first: Kept, act: DeskActions) {
    val dir = first.dir.takeIf { d -> d.isNotEmpty() && r.files.all { it.dir == d } }
    var said by remember { mutableStateOf<String?>(null) }
    val show = { said = act.showRecent(first) }
    val open = { said = act.openRecent(first) }
    Line(
        if (r.count == 1) first.name else dir ?: files(r.count), said ?: "${r.from}, ${whenWas(r.at)}",
        menu = if (r.count == 1) listOf("Open" to open, "Show in folder" to show) else listOf("Show in folder" to show), onClick = if (r.count == 1) open else show,
    )
}

internal fun filesIn(t: Transferable?): List<File> =
    if (t?.isDataFlavorSupported(DataFlavor.javaFileListFlavor) != true) emptyList()
    else (t.getTransferData(DataFlavor.javaFileListFlavor) as List<*>).filterIsInstance<File>()

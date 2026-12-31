package app.filex

import app.filex.core.OutFile
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.core.Browse
import app.filex.core.Entry
import app.filex.core.Shared
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What can be done while looking through another device. */
class GetActions(
    val open: (peer: String) -> Unit = {},
    val into: (Shared) -> Unit = {},
    val enter: (folder: String) -> Unit = {},
    /** One step up, or out when there's nothing above. */
    val back: () -> Unit = {},
    val pick: (String) -> Unit = {},
    val get: () -> Unit = {},
    val again: () -> Unit = {},
    /** Says which folder here some of what's picked goes to. */
    val put: (List<OutFile>, String) -> Unit = { _, _ -> },
    val close: () -> Unit = {},
    /** The folders here that others can look in, and who they are. */
    val share: () -> Unit = {},
    val unshare: (id: String) -> Unit = {},
    val setMayGet: (peer: String, may: Boolean) -> Unit = { _, _ -> },
)

/** The devices with something to get, or what's in the one that was picked. */
@Composable
fun GetSheet(browse: Browse?, devices: List<Pair<String, String>>, feel: Feel, act: GetActions, modifier: Modifier = Modifier, close: () -> Unit) {
    val tone = LocalTone.current
    var into by remember { mutableStateOf(false) }
    val picks = browse != null && browse.files.isNotEmpty() && !browse.getting
    LaunchedEffect(picks) { if (!picks) into = false }
    if (into && picks) return Cover { BoxWithConstraints(Modifier.fillMaxSize().then(modifier).padding(horizontal = 26.dp), Alignment.Center) {
        val most = (maxHeight - 240.dp).coerceIn(120.dp, 420.dp)
        Box(Modifier.widthIn(max = 480.dp)) { FolderChoice("Into which folder?", browse!!.files, browse.going, feel, act.put, { into = false }, most) { into = false } }
    } }
    OnBack(go = if (browse == null) close else act.back)
    Cover { Column(Modifier.fillMaxSize().then(modifier).padding(horizontal = 26.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 528.dp).fillMaxWidth().padding(top = 12.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            Corner("Back", feel, if (browse == null) close else act.back)
            Text(browse?.title ?: "Get files from", Modifier.weight(1f), color = tone.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (browse != null && (browse.path.isNotEmpty() || browse.at != null && browse.shared.size > 1)) Corner("Cancel", feel, close)
        }
        when {
            browse == null -> Column(Modifier.widthIn(max = 528.dp).verticalScroll(rememberScrollState())) {
                Rows { for ((peer, name) in devices) Goto(name, null, feel) { act.open(peer) } }
            }
            browse.at == null -> Column(Modifier.widthIn(max = 528.dp).verticalScroll(rememberScrollState())) {
                Rows { for (f in browse.shared) Goto(f.name, null, feel) { act.into(f) } }
            }
            else -> Inside(browse, feel, act, { into = true }, Modifier.widthIn(max = 528.dp).weight(1f))
        }
    } }
}

@Composable
private fun Inside(b: Browse, feel: Feel, act: GetActions, into: () -> Unit, modifier: Modifier) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    val tone = LocalTone.current
    var newest by remember { mutableStateOf(false) }
    val all = b.entries
    val shown = remember(all, newest) { if (newest) all?.sortedByDescending(Entry::time) else all }
    if (shown.isNullOrEmpty()) Box(Modifier.fillMaxWidth().weight(1f), Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(b.problem ?: if (all == null) "Looking" else "Nothing in here", color = tone.soft, fontSize = 16.sp, textAlign = TextAlign.Center)
            if (b.problem != null) Quiet("Try again", feel, act.again)
        }
    } else {
        key(b.at?.id, b.path, newest) {
            LazyColumn(Modifier.fillMaxWidth().weight(1f).surface(22.dp, tone.card), rememberLazyListState()) {
                items(shown, { it.name }) { e -> Line(e, e.name in b.picked, feel, act) }
                if (b.more) item { Box(Modifier.padding(18.dp)) { Note("There's more in here than fits. Get the whole folder to have all of it.") } }
            }
        }
        if (b.problem != null) Text(b.problem!!, Modifier.padding(top = 10.dp), color = tone.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (b.getting) Text("Asking for them", Modifier.padding(vertical = 18.dp), color = tone.soft, fontSize = 16.sp)
        else if (b.picked.isNotEmpty()) {
            // The same choice as when something is sent.
            if (b.spots.any { it.id.isNotEmpty() }) Quiet("Goes to ${b.going.words(b.files)}", feel, into)
            Big("Get ${b.picked.size}", feel, onClick = act.get)
        }
        else if ((all?.size ?: 0) > 1) Quiet(if (newest) "Sort by name" else "Newest first", feel) { newest = !newest }
    }
}

@Composable
private fun Line(e: Entry, picked: Boolean, feel: Feel, act: GetActions) {
    val tone = LocalTone.current
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (e.folder) "Open" else "Pick") { feel.press(); if (e.folder) act.enter(e.name) else act.pick(e.name) }
            .heightIn(min = 58.dp).padding(start = 18.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(e.name, color = tone.ink, fontSize = 16.sp, fontWeight = if (e.folder) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(listOfNotNull(if (e.folder) "Folder" else size(e.size), e.time.takeIf { it > 0 }?.let(::day)).joinToString(" · "), color = tone.soft, fontSize = 13.sp, maxLines = 1)
        }
        Box(
            Modifier.size(50.dp).toggleable(picked, role = Role.Checkbox) { feel.press(); act.pick(e.name) }.semantics { contentDescription = "Pick ${e.name}" }, Alignment.Center,
        ) {
            Canvas(Modifier.size(24.dp)) {
                val r = size.minDimension / 2 - 1.dp.toPx()
                if (!picked) return@Canvas drawCircle(tone.soft, r, style = Stroke(2.dp.toPx()))
                drawCircle(tone.ink, r)
                val w = 2.5.dp.toPx()
                drawLine(tone.back, center + Offset(-r * 0.42f, 0f), center + Offset(-r * 0.1f, r * 0.34f), w, StrokeCap.Round)
                drawLine(tone.back, center + Offset(-r * 0.1f, r * 0.34f), center + Offset(r * 0.45f, -r * 0.32f), w, StrokeCap.Round)
            }
        }
    }
}

private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)
private fun day(time: Long) = runCatching { DAY.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())) }.getOrNull()

/** Which folders here others can get files from, and who they are. Nobody can until the person says so. */
@Composable
fun SharedFolders(shared: List<Pair<Shared, String>>, people: List<Person>, feel: Feel, act: GetActions) {
    if (shared.isNotEmpty()) Rows {
        for ((f, path) in shared) Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                Text(f.name, color = LocalTone.current.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(path, color = LocalTone.current.soft, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            }
            Quiet("Remove", feel) { act.unshare(f.id) }
        }
    }
    Big("Share a folder", feel, main = false, onClick = act.share)
    if (shared.isNotEmpty() && people.isNotEmpty()) {
        Heading("Who can get files from here")
        Rows { for (p in people) key(p.peer) { Toggle(p.name, null, p.mayGet) { feel.press(); act.setMayGet(p.peer, it) } } }
    }
    Note("They can look in these folders and copy what's inside, also when you're not here. They can't change or delete anything. Only turn it on for your own devices.")
}

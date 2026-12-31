package app.filex

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.core.Going
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Progress

/** Files that go to somebody nearby once it's their turn. [why] is what went wrong, and then they wait for the person. */
data class Queued(
    val id: Int, val peer: String, val name: String, val files: List<OutFile>, val put: Map<Any, String> = emptyMap(), val why: String? = null,
    /** Not before this moment, because that device was busy with something else. */
    val after: Long = 0,
)

/** Files that were picked while others were on their way, until it's clear who they're for, and in which folder. */
data class Next(val files: List<OutFile>, val to: Target? = null, val put: Map<Any, String> = emptyMap())

/** One that didn't get all the way there: what's left of it goes back in line, and when it can go again. */
fun List<Queued>.putBack(rest: Queued, p: Progress, now: Long) = when (p.outcome) {
    // First again, as soon as that device is back.
    Outcome.LOST -> listOf(rest) + this
    Outcome.BUSY -> this + rest.copy(after = now + 8_000)
    else -> this + rest.copy(why = p.short())
}

/** What the screens can do with the queue. */
class QueueActions(
    /** Someone else after all. */
    val unpick: () -> Unit = {},
    val pick: (Target) -> Unit = {},
    val putIn: (List<OutFile>, String) -> Unit = { _, _ -> },
    /** The folders are picked. */
    val settle: () -> Unit = {},
    /** Not these files after all. */
    val clear: () -> Unit = {},
    val take: (Int) -> Unit = {},
    val again: (Int) -> Unit = {},
)

/** What to say about files that didn't get there, when others go on after them. */
fun Progress.short() = when {
    outcome == Outcome.NO_ROOM -> "Not enough room there"
    outcome == Outcome.CANCELLED -> "They stopped it"
    unread > 0 && unread == failedFiles -> "Couldn't be read"
    else -> "Didn't get there"
}

/** The way to the queue, on the screen of a transfer. */
@Composable
fun QueueButton(queue: List<Queued>, feel: Feel, open: () -> Unit) = Quiet(if (queue.isEmpty()) "Send something else" else "Queue (${queue.size})", feel, open)

@Composable
fun QueueRows(queue: List<Queued>, there: (String) -> Boolean, moving: Boolean, feel: Feel, act: QueueActions) {
    val tone = LocalTone.current
    for (q in queue) Row(
        Modifier.fillMaxWidth().surface(22.dp, tone.card).padding(start = 18.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
            Text("${files(q.files.size)} for ${q.name}", color = tone.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(q.why ?: if (!there(q.peer)) "When it's here" else if (moving) "Waiting its turn" else "Getting ready", color = tone.soft, fontSize = 14.sp)
        }
        if (q.why != null) Quiet("Try again", feel) { act.again(q.id) }
        Quiet("Cancel", feel) { act.take(q.id) }
    }
}

/**
 * What goes next, and a way to add to it. Opens by itself while [next] still needs an answer. [add] has the buttons for
 * choosing files, which aren't the same on a phone and a computer.
 */
@Composable
fun QueueSheet(
    queue: List<Queued>, next: Next?, going: Going?, targets: List<Target>, there: (String) -> Boolean, feel: Feel, act: QueueActions, modifier: Modifier = Modifier,
    close: () -> Unit, add: @Composable () -> Unit,
) {
    val tone = LocalTone.current
    Cover { BoxWithConstraints(Modifier.fillMaxSize().then(modifier).padding(horizontal = 26.dp), Alignment.TopCenter) {
        val most = (maxHeight - 190.dp).coerceIn(120.dp, 420.dp)
        // With a folder still to choose, that has a way back of its own.
        OnBack(next?.to == null, if (next == null) close else act.clear)
        val step = if (next == null) 0 else if (next.to == null) 1 else 2
        AnimatedContent(step, transitionSpec = { (fadeIn(tween(220)) + slideInVertically { it / 12 }) togetherWith fadeOut(tween(120)) }, label = "queue") { at ->
            // What it was about stays while it goes away.
            var files by rememberSaveable { mutableStateOf(0) }
            LaunchedEffect(next) { if (next != null) files = next.files.size }
            if (at == 2) Box(Modifier.fillMaxSize(), Alignment.Center) {
                if (next?.to != null && going != null) Box(Modifier.widthIn(max = 480.dp)) { FolderChoice("Where on ${next.to.name}?", next.files, going, feel, act.putIn, act.settle, most, act.unpick) }
            } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                Row(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(top = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text(if (at == 1) "Who's it for?" else "Queue", color = tone.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    if (at == 1) Quiet("Cancel", feel, act.clear) else Quiet("Back", feel, close)
                }
                Column(Modifier.widthIn(max = 480.dp), Arrangement.spacedBy(10.dp)) {
                    if (at == 1) {
                        Text("${files(maxOf(files, next?.files?.size ?: 0))} to send next.", color = tone.soft, fontSize = 16.sp)
                        for (t in targets) Row(
                            Modifier.fillMaxWidth().surface(22.dp, tone.card).clickable { feel.press(); act.pick(t) }.padding(18.dp, 14.dp),
                            Arrangement.SpaceBetween, Alignment.CenterVertically,
                        ) {
                            Text(t.name, Modifier.weight(1f), color = tone.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(t.words, color = tone.soft, fontSize = 14.sp)
                        }
                        if (targets.isEmpty()) Text("Nobody is here right now.", color = tone.soft, fontSize = 16.sp, textAlign = TextAlign.Center)
                    } else {
                        QueueRows(queue, there, moving = true, feel, act)
                        if (queue.isEmpty()) Text("What you choose here goes after this one, by itself.", Modifier.padding(bottom = 6.dp), color = tone.soft, fontSize = 16.sp, lineHeight = 23.sp)
                        add()
                    }
                }
            }
        }
    } }
}

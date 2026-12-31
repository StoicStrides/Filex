package app.filex

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.filex.core.Spot
import app.filex.core.Watch
import app.filex.core.Watched

class WatchActions(
    val add: () -> Unit = {},
    val set: (Watch) -> Unit = {},
    val stop: (id: String) -> Unit = {},
    /** Sends what was there before it was watched too. */
    val everything: (id: String) -> Unit = {},
)

/** Everything about the watched folders that the pages show. [there] is whether someone is nearby, and [spots] the folders over there. */
class Watching(val all: List<Watch>, val now: Map<String, Watched>, val people: List<Person>, val there: (String) -> Boolean, val spots: Map<String, List<Spot>>) {
    fun person(w: Watch) = people.firstOrNull { it.peer == w.peer }
    fun spots(w: Watch) = spots[w.peer].orEmpty()

    fun words(w: Watch): String {
        val s = now[w.id] ?: Watched()
        val p = person(w)
        return when {
            p == null -> "Choose where it goes"
            s.missing -> "The folder isn't there"
            !w.on -> if (s.waiting > 0) "Paused, ${s.waiting} new" else "Paused"
            w.spot.isNotEmpty() && spots(w).none { it.id == w.spot } -> "Its folder on ${p.name} is gone"
            s.sending -> "Sending"
            s.waiting > 0 -> "${s.waiting} waiting" + if (there(w.peer)) "" else " for ${p.name}"
            s.sent > 0 -> "${files(s.sent)} sent"
            else -> "Up to date"
        }
    }
}

@Composable
fun WatchList(w: Watching, feel: Feel, act: WatchActions, open: (page: String) -> Unit) {
    // A new one still needs to know where to.
    var before by remember { mutableStateOf(w.all.map { it.id }) }
    LaunchedEffect(w.all) {
        w.all.firstOrNull { it.id !in before }?.let { open(Page.WATCH + it.id) }
        before = w.all.map { it.id }
    }
    if (w.all.isNotEmpty()) Rows {
        for (one in w.all) Goto(one.name, w.person(one)?.let { "To ${it.name}" }, feel, w.words(one)) { open(Page.WATCH + one.id) }
    }
    if (w.all.size < Watch.MOST) Big("Watch a folder", feel, main = false, onClick = act.add)
    Note("New files in it go to another device by themselves, and wait if it isn't there. Nothing comes back, and deleting a file here leaves the one there alone.")
}

@Composable
fun WatchPage(one: Watch, path: String, w: Watching, feel: Feel, act: WatchActions, gone: () -> Unit) {
    val p = w.person(one)
    Rows { Toggle(w.words(one), path, one.on && p != null) { feel.press(); act.set(one.copy(on = it)) } }
    Heading("Send to")
    Pills(w.people.map { it.name to it.peer }, p?.peer, feel, wraps = true) { act.set(one.copy(peer = it, spot = "", far = false)) }
    if (p == null) return
    val spots = w.spots(one).filter { it.id.isNotEmpty() }
    if (spots.isNotEmpty()) {
        Heading("Into")
        Pills(listOf((w.spots(one).firstOrNull { it.id.isEmpty() }?.name ?: USUAL) to "") + spots.map { it.name to it.id }, one.spot, feel, wraps = true) { act.set(one.copy(spot = it)) }
    }
    if (p.on) Rows { Toggle("Far away too", "Over the internet, when it isn't nearby", one.far) { feel.press(); act.set(one.copy(far = it)) } }
    var sure by remember(one.id) { mutableStateOf(false) }
    if (!sure) Big("Copy what's there now", feel, main = false) { sure = true }
    else {
        Note("Everything in ${one.name} goes to ${p.name}, not just what's new. What it has already follows its own rule for files that are there.")
        Big("Copy everything", feel) { sure = false; act.everything(one.id) }
        Box(Modifier.fillMaxWidth(), Alignment.Center) { Quiet("Not now", feel) { sure = false } }
    }
    Box(Modifier.fillMaxWidth(), Alignment.Center) { Quiet("Stop watching", feel) { gone(); act.stop(one.id) } }
}

/** Where files that this device gets go, unless the person says otherwise right then. */
@Composable
fun IntoUsually(spots: List<Spot>, into: String, feel: Feel, set: (String) -> Unit) {
    if (spots.none { it.id.isNotEmpty() }) return
    Heading("Files you get from others go into")
    Pills(spots.map { it.name to it.id }, into.takeIf { id -> spots.any { it.id == id } }.orEmpty(), feel, wraps = true, pick = set)
    Note("You can still choose each time.")
}

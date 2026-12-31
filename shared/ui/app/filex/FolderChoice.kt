package app.filex

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.core.Batch
import app.filex.core.Going
import app.filex.core.OutFile
import app.filex.core.batches

/** What the folder is called that everything goes to when nothing else was picked. */
const val USUAL = "Usual folder"

/** The folders to choose from. The usual one comes first, and its own name is only known if the other device says so. */
private val Going.all get() = listOf("" to (name("") ?: USUAL)) + offered.filter { it.id.isNotEmpty() }.map { it.id to it.name }

/** Which folders these files go to, in words. */
fun Going.words(files: List<OutFile>) = spots(files).let { s -> s.singleOrNull()?.let { name(it) ?: USUAL } ?: "${s.size} folders" }

/** Asks which folder on [other] the files go to: all of them at once, or split up as far as the person likes. */
@Composable
fun FolderChoice(title: String, files: List<OutFile>, going: Going, feel: Feel, put: (List<OutFile>, String) -> Unit, done: () -> Unit, most: Dp = 460.dp, back: () -> Unit) {
    val tone = LocalTone.current
    val batches = remember(files) { files.batches() }
    var apart by remember { mutableStateOf(going.spots(files).size > 1) }
    val split = apart && batches.size > 1
    val step = { if (split) apart = false else back() }
    OnBack(go = step)
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth()) { Corner("Back", feel, step) }
        Text(title, Modifier.fillMaxWidth(), color = tone.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        AnimatedContent(apart, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(120)) }, label = "apart") { split ->
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
                val card = Modifier.fillMaxWidth().heightIn(max = most).surface(22.dp, tone.card)
                if (split) {
                    Batches(batches, going, feel, card, put)
                    Big("Done", feel, onClick = done)
                    Quiet("All in one folder", feel) { apart = false }
                } else {
                    val now = going.spots(files).singleOrNull()
                    LazyColumn(card.padding(vertical = 4.dp)) {
                        items(going.all) { (id, name) ->
                            Row(
                                Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { feel.press(); put(files, id); done() }.semantics { selected = id == now }
                                    .padding(horizontal = 18.dp, vertical = 15.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(name, Modifier.weight(1f), color = tone.ink, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (id == now && going.before.isNotEmpty()) Text("Last time", color = tone.soft, fontSize = 14.sp)
                                else if (id.isEmpty() && name != USUAL) Text(USUAL, color = tone.soft, fontSize = 14.sp)
                            }
                        }
                    }
                    if (batches.size > 1) Quiet("Split them up", feel) { apart = true }
                }
            }
        }
    }
}

/** One line in the list, and how deep it is. */
private class Line(val key: String, val batch: Batch, val depth: Int)

/** Every kind of file, with where it goes. A tap picks another folder for it, or splits it up further. */
@Composable
private fun Batches(all: List<Batch>, going: Going, feel: Feel, modifier: Modifier, put: (List<OutFile>, String) -> Unit) {
    val tone = LocalTone.current
    var open by remember { mutableStateOf<String?>(null) }
    var split by remember { mutableStateOf(emptySet<String>()) }
    val lines = remember(all, split) {
        ArrayList<Line>().apply {
            fun walk(some: List<Batch>, before: String, depth: Int): Unit = some.forEachIndexed { i, b ->
                val key = "$before/$i"
                add(Line(key, b, depth))
                if (key in split) walk(b.parts, key, depth + 1)
            }
            walk(all, "", 0)
        }
    }
    LazyColumn(modifier.padding(vertical = 4.dp)) {
        items(lines, { it.key }) { line ->
            val b = line.batch
            val spots = remember(b, going) { going.spots(b.files) }
            Column(Modifier.fillMaxWidth().animateItem()) {
                Row(
                    Modifier.fillMaxWidth().clickable(onClickLabel = "Pick a folder", role = Role.Button) { feel.press(); open = line.key.takeIf { open != it } }
                        .padding(start = 18.dp + 16.dp * line.depth, end = 18.dp, top = 13.dp, bottom = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (b.files.size > 1) "${b.title}, ${b.files.size}" else b.title, Modifier.weight(1f), color = tone.ink, fontSize = if (line.depth == 0) 16.sp else 15.sp,
                        fontWeight = if (line.depth == 0) FontWeight.Medium else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                    )
                    Text(going.words(b.files), Modifier.padding(start = 14.dp), color = if (spots.singleOrNull().isNullOrEmpty()) tone.soft else tone.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
                AnimatedVisibility(open == line.key) {
                    Column(Modifier.padding(start = 18.dp + 16.dp * line.depth, end = 18.dp, bottom = 10.dp)) {
                        Pills(going.all.map { (id, name) -> name to id }, spots.singleOrNull(), feel, wraps = true, inside = true) { put(b.files, it); open = null }
                        if (b.parts.isNotEmpty()) Box(Modifier.padding(top = 4.dp)) {
                            Quiet(if (line.key in split) "Keep together" else if (b.byFormat) "Split by format" else "One by one", feel) {
                                split = if (line.key in split) split.filterTo(HashSet()) { !it.startsWith(line.key) } else split + line.key
                                open = null
                            }
                        }
                    }
                }
            }
        }
    }
}

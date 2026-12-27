package app.filex

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.core.Spot

/** Where the files go on the other device: sorted by type, or to one of the places that it offers. */
@Composable
fun Spots(spots: List<Spot>, picked: String?, feel: Feel, wraps: Boolean = false, pick: (String?) -> Unit) =
    Pills(listOf<Pair<String, String?>>("Sort by type" to null) + spots.map { it.name to it.id }, picked, feel, wraps, pick)

/** A choice between things that can have any name. On a phone they're in one line, because swiping up means something else there. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> Pills(options: List<Pair<String, T>>, picked: T?, feel: Feel, wraps: Boolean, pick: (T) -> Unit) {
    if (wraps) FlowRow(
        Modifier.heightIn(max = 150.dp).verticalScroll(rememberScrollState()),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Arrangement.spacedBy(8.dp),
    ) { for ((name, it) in options) Pill(name, it == picked) { feel.press(); pick(it) } }
    else Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        for ((name, it) in options) Pill(name, it == picked) { feel.press(); pick(it) }
    }
}

/** Something small that's on or off. */
@Composable
fun Tag(name: String, on: Boolean, set: (Boolean) -> Unit) {
    val tone = LocalTone.current
    val back by animateColorAsState(if (on) tone.ink else tone.back, label = "tag")
    Text(
        name, Modifier.clip(RoundedCornerShape(13.dp)).background(back).toggleable(on, role = Role.Checkbox, onValueChange = set).padding(horizontal = 13.dp, vertical = 8.dp),
        color = if (on) tone.back else tone.soft, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1,
    )
}

@Composable
private fun Pill(name: String, on: Boolean, onClick: () -> Unit) {
    val tone = LocalTone.current
    val back by animateColorAsState(if (on) tone.ink else tone.card, label = "pill")
    Text(
        name,
        Modifier.clip(RoundedCornerShape(16.dp)).background(back).clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { selected = on }.padding(horizontal = 16.dp, vertical = 12.dp),
        color = if (on) tone.back else tone.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

package app.filex

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Who can be reached from far away, and whose files are saved without asking. */
@Composable
fun FarPeople(people: List<Person>, standing: (Person) -> String, feel: Feel, setFar: (String, Boolean) -> Unit, setNoAsk: (String, Boolean) -> Unit, setStraight: (String, Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(LocalTone.current.card).padding(vertical = 4.dp)) {
        for (p in people) {
            Toggle(p.name, if (p.on) standing(p) else null, p.on) { feel.press(); setFar(p.peer, it) }
            AnimatedVisibility(p.on) {
                Column {
                    Toggle("Don't ask", "Only for your own devices", p.noAsk, inside = true) { feel.press(); setNoAsk(p.peer, it) }
                    Toggle("Direct", "Faster, but you can see each other's internet address", p.mayStraight, inside = true) { feel.press(); setStraight(p.peer, it) }
                }
            }
        }
    }
}

/** Which devices get what's copied here. */
@Composable
fun ClipPeople(people: List<Person>, feel: Feel, set: (String, Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(LocalTone.current.card).padding(vertical = 4.dp)) {
        for (p in people) Toggle(p.name, null, p.getsClips) { feel.press(); set(p.peer, it) }
    }
}

/** Which devices can pick where their files go here. */
@Composable
fun PlacePeople(people: List<Person>, feel: Feel, set: (String, Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(LocalTone.current.card).padding(vertical = 4.dp)) {
        for (p in people) Toggle(p.name, null, p.mayPick) { feel.press(); set(p.peer, it) }
    }
}

@Composable
private fun Toggle(title: String, detail: String?, on: Boolean, inside: Boolean = false, set: (Boolean) -> Unit) {
    val tone = LocalTone.current
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = set).padding(start = if (inside) 34.dp else 18.dp, end = 18.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = tone.ink, fontSize = if (inside) 15.sp else 16.sp, fontWeight = FontWeight.Medium)
            if (detail != null) Text(detail, color = tone.soft, fontSize = if (inside) 13.sp else 14.sp)
        }
        Switch(
            on, null,
            colors = SwitchDefaults.colors(
                checkedTrackColor = tone.ink, checkedThumbColor = tone.back, checkedBorderColor = tone.ink,
                uncheckedTrackColor = tone.card, uncheckedThumbColor = tone.soft, uncheckedBorderColor = tone.soft,
            ),
        )
    }
}

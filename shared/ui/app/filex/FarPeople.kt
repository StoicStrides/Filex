package app.filex

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Whether one device can be reached from far away, and how. A computer has [setNoAsk] somewhere else. */
@Composable
fun FarPerson(p: Person, standing: String, feel: Feel, setFar: (String, Boolean) -> Unit, setNoAsk: ((String, Boolean) -> Unit)?, setStraight: (String, Boolean) -> Unit) = Rows {
    Toggle("Far away", if (p.on) standing else null, p.on) { feel.press(); setFar(p.peer, it) }
    AnimatedVisibility(p.on) {
        Column {
            if (setNoAsk != null) Toggle("Don't ask", "Only for your own devices", p.noAsk, inside = true) { feel.press(); setNoAsk(p.peer, it) }
            Toggle("Direct", "Faster, but shows your internet address", p.mayStraight, inside = true) { feel.press(); setStraight(p.peer, it) }
        }
    }
}

@Composable
fun Toggle(title: String, detail: String?, on: Boolean, inside: Boolean = false, set: (Boolean) -> Unit) {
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

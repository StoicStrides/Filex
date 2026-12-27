package app.filex

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.core.LinkState

/** What it says while pairing with someone far away: a headline, and a line below it. */
fun Meet.words(): Pair<String, String> = when {
    link is LinkState.Code -> link.code.let { "${it.take(3)} ${it.drop(3)}" } to if (link.waiting) "Now they need to say yes." else "Call them. Do they see the same number?"
    over -> "That code ran out" to "Make a new one, and send them that."
    calling -> "Looking for them" to "Their Filex has to be open, with the code showing."
    else -> "Pair far away" to "Send them this code, or type in theirs."
}

/** The code to give to someone far away, and a place for theirs. */
@Composable
fun MeetPanel(m: Meet, tor: Int, trouble: Trouble?, feel: Feel, copy: (String) -> Unit, enter: (String) -> Boolean, again: () -> Unit, stop: () -> Unit) {
    val tone = LocalTone.current
    var typed by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var copied by remember(m.code) { mutableStateOf(false) }
    fun go() { wrong = !enter(typed) }
    val shape = RoundedCornerShape(22.dp)
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
        if (m.over) Big("New code", feel, onClick = again)
        else {
            if (!m.calling) Row(
                Modifier.fillMaxWidth().clip(shape).background(tone.card).padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(m.code, Modifier.weight(1f), color = tone.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
                Quiet(if (copied) "Copied" else "Copy", feel) { copy(m.code); copied = true }
            }
            if (!m.calling || tor < 100) Text(
                if (wrong) "That isn't the whole code from their screen." else if (tor < 100) torWords(tor, trouble) else "Works once, for 10 minutes.",
                color = if (wrong) tone.ink else tone.soft, fontSize = 14.sp, textAlign = TextAlign.Center,
            )
            if (!m.calling) {
                BasicTextField(
                    typed, { typed = it.take(400); wrong = false },
                    Modifier.fillMaxWidth().clip(shape).border(1.dp, tone.soft.copy(alpha = 0.4f), shape).padding(horizontal = 18.dp, vertical = 18.dp).semantics { contentDescription = "Their code" },
                    singleLine = true, textStyle = TextStyle(color = tone.ink, fontSize = 18.sp, fontFamily = FontFamily.Monospace), cursorBrush = SolidColor(tone.ink),
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { go() }),
                    decorationBox = { field ->
                        if (typed.isEmpty()) Text("Their code", color = tone.soft, fontSize = 18.sp)
                        field()
                    },
                )
                if (typed.isNotBlank()) Big("Connect", feel) { go() }
            }
        }
        Quiet("Cancel", feel, stop)
    }
}

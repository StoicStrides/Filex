package app.filex

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** What this device is called on the others, and what they are called here. Nothing at all gives one its own name back. */
@Composable
fun Names(mine: String, people: List<Person>, computer: Boolean, call: (peer: String?, name: String) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(LocalTone.current.card).padding(vertical = 4.dp)) {
        Named(mine, if (computer) "This PC, on your other devices" else "This phone, on your other devices", "Name of this device") { call(null, it) }
        for (p in people) key(p.peer) { Named(p.name, if (p.computer) "Computer" else "Phone", "Name of ${p.name}") { call(p.peer, it) } }
    }
}

@Composable
private fun Named(name: String, detail: String, label: String, set: (String) -> Unit) = Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 9.dp)) {
    NameField(name, label, set)
    Text(detail, color = LocalTone.current.soft, fontSize = 14.sp)
}

/** A name that can be typed over. [set] is told once the typing stops, and gets nothing at all when it was left empty. */
@Composable
fun NameField(name: String, label: String, set: (String) -> Unit) {
    val tone = LocalTone.current
    val focus = LocalFocusManager.current
    var text by remember { mutableStateOf(name) }
    var typing by remember { mutableStateOf(false) }
    val now by rememberUpdatedState(text)
    val was by rememberUpdatedState(name)
    val tell by rememberUpdatedState(set)
    LaunchedEffect(text) {
        delay(700)
        // Someone who empties it is about to type something else.
        if (text != name && text.isNotBlank()) set(text)
    }
    LaunchedEffect(name, typing) { if (!typing && text.isNotBlank()) text = name }
    DisposableEffect(Unit) { onDispose { if (now != was) tell(now) } }
    BasicTextField(
        text, { text = it.take(40) },
        Modifier.fillMaxWidth().semantics { contentDescription = label }.onFocusChanged {
            if (typing && !it.isFocused) {
                if (text != name) set(text)
                if (text.isBlank()) text = name
            }
            typing = it.isFocused
        },
        singleLine = true, textStyle = TextStyle(color = tone.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium), cursorBrush = SolidColor(tone.ink),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
    )
}

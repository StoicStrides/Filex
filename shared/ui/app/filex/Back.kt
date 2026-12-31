package app.filex

import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember

/** What goes back does on this device: Android's own way back, or a key and a button on the mouse. */
val LocalBack = compositionLocalOf<@Composable (on: Boolean, go: () -> Unit) -> Unit> { { _, _ -> } }

/** One step back happens while [on]. When there are several, it's the one that came last. */
@Composable
fun OnBack(on: Boolean = true, go: () -> Unit) = LocalBack.current(on, go)

/** The ways back on a computer, which has none of its own. */
class WaysBack {
    /** What the other keys do right now: the one for going on, and the ones for what's always there. */
    var on: (() -> Unit)? = null
    var settings: (() -> Unit)? = null
    /** Lets the files fly off. */
    var send: (() -> Unit)? = null
    /** Nothing is in front of the middle. */
    var idle = true

    private class One(var on: Boolean, var go: () -> Unit)
    private val all = ArrayList<One>()

    /** False when there's nothing to go back from. */
    fun go(): Boolean {
        (all.lastOrNull { it.on } ?: return false).go()
        return true
    }

    @Composable
    fun Handler(on: Boolean, go: () -> Unit) {
        val one = remember { One(on, go) }
        SideEffect {
            one.on = on
            one.go = go
        }
        DisposableEffect(Unit) {
            all += one
            onDispose { all -= one }
        }
    }
}

/** Someone went back while files are on their way. That stops them, so they're asked first. */
@Composable
fun Stopping(sending: Boolean, feel: Feel, modifier: Modifier = Modifier, keep: () -> Unit, stop: () -> Unit) = Cover {
    val tone = LocalTone.current
    OnBack(go = keep)
    Column(Modifier.fillMaxSize().then(modifier).padding(30.dp), Arrangement.spacedBy(10.dp, Alignment.Bottom), Alignment.CenterHorizontally) {
        Text(if (sending) "Stop sending?" else "Stop getting these?", color = tone.ink, fontSize = 32.sp, lineHeight = 37.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp, textAlign = TextAlign.Center)
        Text("What has arrived already stays.", Modifier.padding(bottom = 12.dp), color = tone.soft, fontSize = 16.sp, textAlign = TextAlign.Center)
        Column(Modifier.widthIn(max = 480.dp), Arrangement.spacedBy(10.dp)) {
            Big("Keep going", feel, onClick = keep)
            Big("Stop and go back", feel, main = false, onClick = stop)
        }
    }
}

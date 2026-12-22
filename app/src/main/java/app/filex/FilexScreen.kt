package app.filex

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.core.BumpDetector
import app.filex.core.LinkState
import app.filex.core.Progress

private val Ink = Color(0xFF1B1526)
private val Paper = Color(0xFFE7E4EE)
private val Coral = Color(0xFFFF7352)

private val Headline = TextStyle(
    fontSize = 40.sp, lineHeight = 43.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1.2).sp, color = Ink,
)
private val Body = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, color = Ink)

class Actions(
    val allow: () -> Unit = {},
    val pickMedia: () -> Unit = {},
    val pickFiles: () -> Unit = {},
    val clearFiles: () -> Unit = {},
    val send: () -> Unit = {},
    val answerCode: (Boolean) -> Unit = {},
    val pairNew: () -> Unit = {},
    val forgetAll: () -> Unit = {},
    val setThreshold: (Float) -> Unit = {},
    val open: (Received) -> Unit = {},
)

/**
 * The top edge is where the phones touch, so everything happens from there: the colour pours out
 * through the top of the phone that sends and into the top of the phone that receives.
 */
@Composable
fun FilexScreen(s: UiState, act: Actions) {
    MaterialTheme(lightColorScheme(primary = Ink, onPrimary = Color.White, surface = Paper, onSurface = Ink)) {
        val moving = s.progress?.takeIf { !it.finished }
        val fill by animateFloatAsState(
            when {
                moving != null -> if (moving.sending) 1f - moving.share() else moving.share()
                s.progress?.finished == true && !s.progress.sending && s.received.isNotEmpty() -> 1f
                s.link is LinkState.Ready && s.files.isNotEmpty() -> 1f
                else -> 0f
            },
            tween(450), label = "fill",
        )
        val ripple = remember { Animatable(1f) }
        LaunchedEffect(s.bumps) {
            if (s.bumps > 0) {
                ripple.snapTo(0f)
                ripple.animateTo(1f, tween(900, easing = LinearEasing))
            }
        }
        var settings by rememberSaveable { mutableStateOf(false) }

        Column(
            Modifier.fillMaxSize().background(Paper)
                .drawBehind { pour(fill, s.link is LinkState.Ready, ripple.value) }
                .safeDrawingPadding().padding(horizontal = 24.dp),
        ) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceBetween) {
                Text(linkLine(s), Modifier.weight(1f).padding(vertical = 12.dp), style = Body.copy(fontSize = 15.sp))
                if (s.allowed) TextButton({ settings = true }) { Text("Settings", color = Ink, fontSize = 15.sp) }
            }
            Spacer(Modifier.weight(1f))
            Middle(s, act)
            Spacer(Modifier.weight(1f))
            Bottom(s, act)
            Spacer(Modifier.height(16.dp))
        }
        if (settings) Settings(s, act) { settings = false }
    }
}

private fun Progress.share() = if (totalBytes > 0) (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f

private fun DrawScope.pour(fill: Float, ready: Boolean, ripple: Float) {
    drawRect(Coral, size = Size(size.width, size.height * fill))
    val contact = Offset(size.width / 2, 0f)
    // The spot to bump, ready once the phones are connected.
    if (ready) drawCircle(if (fill > 0.05f) Ink else Coral, 26.dp.toPx(), contact)
    if (ripple < 1f) for (i in 0..2) {
        val r = ripple - i * 0.12f
        if (r > 0) drawCircle(Ink.copy(alpha = (1 - r) * 0.7f), r * size.height * 0.6f, contact, style = Stroke(6.dp.toPx()))
    }
}

private fun linkLine(s: UiState) = when (val l = s.link) {
    is LinkState.Ready -> l.name + if (l.fast) ", on fast Wi-Fi" else ", on Bluetooth (slow)"
    LinkState.Connecting -> "Connecting"
    else -> "Filex"
}

@Composable
private fun Middle(s: UiState, act: Actions) {
    val link = s.link
    val p = s.progress
    val (title, detail) = when {
        !s.allowed -> "Let Filex find the other phone" to
            "It needs Android's Nearby devices permission to connect two phones directly. Nothing goes through the internet."
        link is LinkState.Code -> "${link.code.take(3)} ${link.code.drop(3)}" to
            if (link.waiting) "Now tap Yes on the other phone." else "Does the other phone show the same code?"
        p != null && !p.finished ->
            (if (p.sending) "Sending ${files(p.count)}" else "Getting ${files(p.count)}") to
                "${size(p.doneBytes)} of ${size(p.totalBytes)}. Keep Filex open on both phones."
        link is LinkState.Problem -> "Can't connect yet" to link.text
        link !is LinkState.Ready && s.pairing -> "Pair your phones" to
            "Open Filex on the other phone and hold them close together. You only do this once."
        link !is LinkState.Ready -> "Looking for your other phone" to "Open Filex on it too, and keep it nearby."
        p != null && p.failedFiles > 0 -> "${files(p.failedFiles)} didn't make it" to
            if (p.sending) "Bump again to try once more." else "Ask the other phone to send again."
        s.files.isNotEmpty() -> "Bump to send ${files(s.files.size)}" to
            "Tap the top edges of the phones together."
        p != null && p.sending -> "Sent" to "${files(p.count)} arrived on ${link.name}."
        s.received.isNotEmpty() -> "Got ${files(s.received.size)}" to "Saved in the Filex folder."
        else -> "Ready to bump" to "Choose something to send, or wait for ${link.name} to bump you."
    }
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Text(title, style = if (link is LinkState.Code && s.allowed) Headline.copy(fontSize = 76.sp, lineHeight = 80.sp, letterSpacing = (-2).sp) else Headline)
        Text(detail, Modifier.padding(top = 12.dp), style = Body)
        s.notice?.let { Text(it, Modifier.padding(top = 12.dp), style = Body.copy(fontWeight = FontWeight.SemiBold)) }
    }
    if (s.adding) Text("Opening files", Modifier.padding(top = 20.dp), style = Body)
    val names = if (s.files.isNotEmpty()) s.files.map { it.name } else s.received.map { it.name }
    if (s.allowed && link !is LinkState.Code && names.isNotEmpty()) {
        Column(
            Modifier.padding(top = 20.dp).fillMaxWidth().heightIn(max = 190.dp)
                .clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = 0.55f))
                .verticalScroll(rememberScrollState()).padding(vertical = 6.dp),
        ) {
            names.forEachIndexed { i, name ->
                val row = Modifier.fillMaxWidth()
                val tap = if (s.files.isEmpty()) row.clickable(onClickLabel = "Open") { act.open(s.received[i]) } else row
                Row(tap.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.SpaceBetween) {
                    Text(name, Modifier.weight(1f), style = Body.copy(fontSize = 16.sp), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    if (s.files.isEmpty()) Text("Open", Modifier.padding(start = 12.dp), style = Body.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold))
                }
            }
        }
    }
}

@Composable
private fun Bottom(s: UiState, act: Actions) {
    val link = s.link
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when {
            !s.allowed -> Main("Allow", act.allow)
            link is LinkState.Code -> {
                if (!link.waiting) Main("Yes, same code") { act.answerCode(true) }
                Second(if (link.waiting) "Cancel" else "No") { act.answerCode(false) }
            }
            s.progress?.finished == false -> Unit
            else -> {
                if (s.files.isNotEmpty()) Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    TextButton(act.clearFiles) { Text("Clear", color = Ink, fontSize = 16.sp) }
                    if (link is LinkState.Ready) TextButton(act.send) { Text("Send without bumping", color = Ink, fontSize = 16.sp) }
                }
                Main("Photos and videos", act.pickMedia)
                Second("Documents and other files", act.pickFiles)
            }
        }
    }
}

@Composable
private fun Main(text: String, onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 58.dp), shape = RoundedCornerShape(18.dp)) {
        Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }

@Composable
private fun Second(text: String, onClick: () -> Unit) =
    Button(
        onClick, Modifier.fillMaxWidth().heightIn(min = 58.dp), shape = RoundedCornerShape(18.dp),
        colors = ButtonDefaults.buttonColors(Color.White.copy(alpha = 0.7f), Ink),
    ) { Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Settings(s: UiState, act: Actions, close: () -> Unit) {
    ModalBottomSheet(close, containerColor = Paper) {
        Column(Modifier.padding(horizontal = 24.dp).navigationBarsPadding(), Arrangement.spacedBy(10.dp)) {
            Text("How hard to bump", style = Body.copy(fontWeight = FontWeight.SemiBold))
            Text("Pick Gentle if bumps get missed. Set it on both phones.", style = Body.copy(fontSize = 15.sp))
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                listOf("Gentle" to BumpDetector.GENTLE, "Normal" to BumpDetector.NORMAL, "Firm" to BumpDetector.FIRM)
                    .forEach { (label, value) ->
                        val on = s.threshold == value
                        Button(
                            { act.setThreshold(value) }, Modifier.weight(1f).heightIn(min = 50.dp)
                                .semantics { stateDescription = if (on) "Selected" else "Not selected" },
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(if (on) Ink else Color.White, if (on) Color.White else Ink),
                        ) { Text(label, maxLines = 1) }
                    }
            }
            Spacer(Modifier.height(8.dp))
            Second("Pair another phone") { act.pairNew(); close() }
            TextButton({ act.forgetAll(); close() }, Modifier.fillMaxWidth()) { Text("Forget all paired phones", color = Ink) }
            Spacer(Modifier.height(12.dp))
        }
    }
}

private fun size(bytes: Long) = when {
    bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
    bytes >= 1_000_000 -> "%.0f MB".format(bytes / 1e6)
    else -> "%.0f KB".format(bytes / 1e3)
}

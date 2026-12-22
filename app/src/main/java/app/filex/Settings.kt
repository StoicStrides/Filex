package app.filex

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.core.BumpDetector

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Settings(s: UiState, act: Actions, close: () -> Unit) {
    val tone = LocalTone.current
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = tone.back) {
        SettingsContent(s, act, close)
    }
}

@Composable
fun SettingsContent(s: UiState, act: Actions, close: () -> Unit = {}) {
    val tone = LocalTone.current
    val look = s.look
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding(),
        Arrangement.spacedBy(12.dp),
    ) {
        Sample(look)
        Heading("Glow colour")
        (Glows.keys + Look.OWN).chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                row.forEach { name ->
                    Swatch(name, Look(glow = name, hue = look.hue).colors, look.glow == name, Modifier.weight(1f)) {
                        act.feel.press()
                        act.setLook(look.copy(glow = name))
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (look.glow == Look.OWN) Hue(look.hue, act.feel) { act.setLook(look.copy(hue = it)) }
        Heading("Glow thickness")
        Choice(listOf("Slim" to Look.SLIM, "Normal" to Look.NORMAL, "Thick" to Look.THICK), look.thickness, act.feel) {
            act.setLook(look.copy(thickness = it))
        }
        Heading("Haptics")
        Choice(listOf("Off" to 0, "Soft" to 1, "Strong" to 2), look.haptics, act.feel) { act.setLook(look.copy(haptics = it)) }
        Heading("Theme")
        Choice(listOf("Auto" to Mode.AUTO, "Light" to Mode.LIGHT, "Dark" to Mode.DARK), look.mode, act.feel) {
            act.setLook(look.copy(mode = it))
        }
        Heading("How hard to bump")
        Choice(
            listOf("Gentle" to BumpDetector.GENTLE, "Normal" to BumpDetector.NORMAL, "Firm" to BumpDetector.FIRM),
            s.threshold, act.feel, act.setThreshold,
        )
        Text("Set this on both phones. Pick Gentle if bumps get missed.", color = tone.soft, fontSize = 14.sp, lineHeight = 20.sp)
        Spacer(Modifier.height(6.dp))
        Big("Add to Quick Settings", act.feel, main = false, onClick = act.addTile)
        Big("Pair another phone", act.feel, main = false) { act.pairNew(); close() }
        Box(Modifier.fillMaxWidth(), Alignment.Center) { Quiet("Forget all paired phones", act.feel) { act.forgetAll(); close() } }
        Text(
            "Filex ${s.version}. No internet, no tracking.", Modifier.fillMaxWidth().padding(bottom = 18.dp),
            color = tone.soft, fontSize = 13.sp, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun Heading(text: String) =
    Text(text, Modifier.padding(top = 8.dp), color = LocalTone.current.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)

/** A little screen that shows the glow, and plays a bump whenever something changes. */
@Composable
private fun Sample(look: Look) {
    val tone = LocalTone.current
    var bumps by remember { mutableIntStateOf(0) }
    LaunchedEffect(look.glow, look.thickness, look.hue.toInt() / 12) { bumps++ }
    Box(
        Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(30.dp)).background(if (tone.dark) Color.Black else tone.card)
            .clickable(onClickLabel = "Play the glow") { bumps++ },
        Alignment.Center,
    ) {
        Glow(
            Scene.ARMED, bumps, 0f, look.colors, look.thickness, with(LocalDensity.current) { 30.dp.toPx() }, tone.dark,
            Modifier.fillMaxSize(), base = 17.dp,
        )
        Text("Make it yours", color = tone.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Swatch(name: String, colors: List<Color>, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val tone = LocalTone.current
    val ring by animateDpAsState(if (on) 4.dp else 11.dp, spring(0.5f, 500f), label = "ring")
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { selected = on }.padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(52.dp).drawBehind {
                if (on) drawCircle(tone.ink, style = Stroke(2.5.dp.toPx()))
                drawCircle(Brush.sweepGradient(colors + colors[0]), size.minDimension / 2 - (ring.toPx() + 2.dp.toPx()) / 1.5f)
            },
        )
        Text(name, Modifier.padding(top = 4.dp), color = tone.ink, fontSize = 13.sp, maxLines = 1, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun Hue(hue: Float, feel: Feel, onChange: (Float) -> Unit) {
    val tone = LocalTone.current
    val change by rememberUpdatedState(onChange)
    val now by rememberUpdatedState(hue)
    fun pick(x: Float, width: Int) {
        val to = (x / width * 360f).coerceIn(0f, 359f)
        if (to.toInt() / 15 != now.toInt() / 15) feel.tick(0.4f)
        change(to)
    }
    Box(
        Modifier.fillMaxWidth().height(44.dp).clip(CircleShape)
            .background(Brush.horizontalGradient(List(13) { Color.hsv(it * 30f % 360f, 0.8f, 1f) }))
            .pointerInput(Unit) { detectTapGestures { pick(it.x, size.width) } }
            .pointerInput(Unit) { detectHorizontalDragGestures { p, _ -> p.consume(); pick(p.position.x, size.width) } }
            .semantics {
                contentDescription = "Colour"
                progressBarRangeInfo = ProgressBarRangeInfo(hue, 0f..359f)
                setProgress { change(it.coerceIn(0f, 359f)); true }
            }
            .drawBehind {
                val x = (hue / 360f * size.width).coerceIn(22.dp.toPx(), size.width - 22.dp.toPx())
                drawCircle(Color.White, 18.dp.toPx(), Offset(x, center.y))
                drawCircle(Color.hsv(hue, 0.82f, 1f), 13.dp.toPx(), Offset(x, center.y))
            }
            .border(1.dp, tone.ink.copy(alpha = 0.12f), CircleShape),
    )
}

@Composable
private fun <T> Choice(options: List<Pair<String, T>>, selected: T, feel: Feel, onPick: (T) -> Unit) {
    val tone = LocalTone.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(tone.card).padding(4.dp), Arrangement.spacedBy(4.dp)) {
        options.forEach { (label, value) ->
            val on = value == selected
            val back by animateColorAsState(if (on) tone.ink else tone.card, label = "choice")
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(back)
                    .clickable(role = Role.RadioButton) { onPick(value); feel.press() }
                    .semantics { this.selected = on }.padding(vertical = 13.dp),
                Alignment.Center,
            ) { Text(label, color = if (on) tone.back else tone.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium) }
        }
    }
}

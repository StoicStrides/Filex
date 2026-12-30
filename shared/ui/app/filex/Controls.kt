package app.filex

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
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
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import app.filex.core.Twice

/** Everything about the look that can be changed. */
@Composable
fun LookSettings(look: Look, feel: Feel, haptics: Boolean, onChange: (Look) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Sample(look)
        Heading("Glow colour")
        (Glows.keys + Look.OWN).chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                row.forEach { name ->
                    Swatch(name, Look(glow = name, hue = look.hue).colors, look.glow == name, Modifier.weight(1f)) {
                        feel.press()
                        onChange(look.copy(glow = name))
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (look.glow == Look.OWN) Hue(look.hue, feel) { onChange(look.copy(hue = it)) }
        Heading("Glow thickness")
        Choice(listOf("Slim" to Look.SLIM, "Normal" to Look.NORMAL, "Thick" to Look.THICK), look.thickness, feel) {
            onChange(look.copy(thickness = it))
        }
        if (haptics) {
            Heading("Haptics")
            Choice(listOf("Off" to 0, "Soft" to 1, "Strong" to 2), look.haptics, feel) { onChange(look.copy(haptics = it)) }
        }
        Heading("Buttons and cards")
        Choice(listOf("Glass" to true, "Solid" to false), look.glass, feel) { onChange(look.copy(glass = it)) }
        Heading("Theme")
        Choice(listOf("Auto" to Mode.AUTO, "Light" to Mode.LIGHT, "Dark" to Mode.DARK), look.mode, feel) {
            onChange(look.copy(mode = it))
        }
    }
}

@Composable
fun Heading(text: String) =
    Text(text, Modifier.padding(top = 8.dp), color = LocalTone.current.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)

/** A little screen that shows the glow, and plays a bump whenever something changes. */
@Composable
fun Sample(look: Look) {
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
fun Swatch(name: String, colors: List<Color>, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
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
fun Hue(hue: Float, feel: Feel, onChange: (Float) -> Unit) {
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
fun <T> Choice(options: List<Pair<String, T>>, selected: T, feel: Feel, onPick: (T) -> Unit) {
    val tone = LocalTone.current
    Row(Modifier.fillMaxWidth().surface(18.dp, tone.card).padding(4.dp), Arrangement.spacedBy(4.dp)) {
        options.forEach { (label, value) ->
            val on = value == selected
            val back by animateColorAsState(if (on) tone.ink else tone.ink.copy(alpha = 0f), label = "choice")
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(back)
                    .clickable(role = Role.RadioButton) { onPick(value); feel.press() }
                    .semantics { this.selected = on }.padding(vertical = 13.dp),
                Alignment.Center,
            ) { Text(label, color = if (on) tone.back else tone.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium) }
        }
    }
}

/** The same in a word or two, for a list of folders. */
val Twice.short get() = when (this) {
    Twice.BOTH -> "Keep both"
    Twice.REPLACE -> "Replace"
    Twice.SKIP -> "Skip"
}

/** What to do with a file when there's one with its name already. */
@Composable
fun AlreadyThere(twice: Twice, feel: Feel, onPick: (Twice) -> Unit) {
    Choice(listOf("Keep both" to Twice.BOTH, "Replace it" to Twice.REPLACE, "Skip it" to Twice.SKIP), twice, feel, onPick)
    val what = when (twice) {
        Twice.BOTH -> "The new one gets a number."
        Twice.REPLACE -> "The new one takes its place, and the old one is gone."
        Twice.SKIP -> "It only skips a file that's exactly the same."
    }
    Text(what, color = LocalTone.current.soft, fontSize = 14.sp, lineHeight = 20.sp)
}

/** Light gathers under the finger. */
private fun Modifier.lightsUp(touch: InteractionSource) = this then Lit(touch)

private data class Lit(val touch: InteractionSource) : ModifierNodeElement<LitNode>() {
    override fun create() = LitNode(touch)
    override fun update(node: LitNode) = Unit
}

private class LitNode(private val touch: InteractionSource) : Modifier.Node(), DrawModifierNode {
    private var finger = Offset.Zero
    private val strength = Animatable(0f)
    // Always the same light, that's only moved.
    private val light = Brush.radialGradient(listOf(Color.White.copy(alpha = 0.34f), Color.White.copy(alpha = 0.10f), Color.Transparent), Offset.Zero, 1f)

    override fun onAttach() {
        coroutineScope.launch {
            touch.interactions.collect { i ->
                if (i is PressInteraction.Press) finger = i.pressPosition
                launch { strength.animateTo(if (i is PressInteraction.Press) 1f else 0f, if (i is PressInteraction.Press) tween(90) else tween(420)) }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val s = strength.value
        if (s > 0.004f) withTransform({ translate(finger.x, finger.y); scale(size.width * (0.35f + 0.2f * s), size.width * (0.35f + 0.2f * s), Offset.Zero) }) { drawCircle(light, 1f, Offset.Zero, s) }
        drawContent()
    }
}

/** Gives way a little under the finger. */
@Composable
fun Big(text: String, feel: Feel, main: Boolean = true, onClick: () -> Unit) {
    val tone = LocalTone.current
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val glassy = LocalBehind.current != null
    // Glass swells a little under the finger, and anything else gives way.
    val size by animateFloatAsState(if (!pressed) 1f else if (glassy) 1.025f else 0.955f, spring(0.45f, 700f), label = "press")
    LaunchedEffect(pressed) { if (pressed) feel.press() }
    Box(
        Modifier.fillMaxWidth().graphicsLayer { scaleX = size; scaleY = size }
            .then(if (main) Modifier.surface(22.dp, tone.ink, 0.86f) else Modifier.surface(22.dp, tone.card)).then(if (glassy) Modifier.lightsUp(touch) else Modifier).clickable(touch, null, role = Role.Button, onClick = onClick)
            .heightIn(min = 60.dp).padding(horizontal = 16.dp),
        Alignment.Center,
    ) {
        Text(text, color = if (main) tone.back else tone.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

/** For the corners of a screen, where glass floats over whatever is there. */
@Composable
fun Corner(text: String, feel: Feel, onClick: () -> Unit) {
    if (LocalBehind.current == null) return Quiet(text, feel, onClick)
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val size by animateFloatAsState(if (pressed) 1.06f else 1f, spring(0.45f, 700f), label = "press")
    LaunchedEffect(pressed) { if (pressed) feel.press() }
    Text(
        text,
        Modifier.graphicsLayer { scaleX = size; scaleY = size }.surface(20.dp, LocalTone.current.card).lightsUp(touch).clickable(touch, null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        color = LocalTone.current.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
    )
}

@Composable
fun Quiet(text: String, feel: Feel, onClick: () -> Unit) {
    val tone = LocalTone.current
    Text(
        text,
        Modifier.clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button) { feel.press(); onClick() }
            .padding(horizontal = 14.dp, vertical = 13.dp),
        color = tone.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium,
    )
}

/** Puts what a text file says on the clipboard. [copy] says whether that worked. */
@Composable
fun CopyText(feel: Feel, size: TextUnit, copy: () -> Boolean) {
    var said by remember { mutableStateOf("Copy") }
    Text(
        said, Modifier.clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button) { feel.press(); said = if (copy()) "Copied" else "Too long" }
            .padding(horizontal = 10.dp, vertical = 14.dp),
        color = LocalTone.current.ink, fontSize = size, fontWeight = FontWeight.SemiBold,
    )
}

package app.filex

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.sin

/** Someone, or a computer, that the chosen files can go to. [id] is their connection's number, or [SEVERAL]. */
data class Target(val id: Int, val name: String, val words: String, val there: Boolean = true, val screen: Boolean = false, val peer: String? = null, /** Several devices, and [peer] is what [Front] calls whoever has them. */ val person: Boolean = false) {
    companion object {
        const val SEVERAL = Int.MIN_VALUE
        const val MORE = SEVERAL + 1
        const val CODE = SEVERAL + 2
        const val BACK = SEVERAL + 3
        internal fun person(key: String) = Int.MIN_VALUE / 2 - (key.hashCode() and 0xFFFFFF)
    }
}

/** What a circle has in it. */
internal enum class Mark { LETTER, SCREEN, SEVERAL, FOLDER, CODE, BACK }

/** A circle with a name below it. [share] is how far its files have come, while they're on their way. */
internal class Spot(
    val name: String, val words: String, val mark: Mark = Mark.LETTER, val lit: Boolean = true, val quiet: Boolean = false,
    val share: Float? = null, val done: Boolean = false, val enabled: Boolean = true,
    /** How many files have landed in it. It gives a little with each one. */
    val landed: Int = 0,
)

/** Where the middle of each circle goes, for [n] of them: up to four in an arc, and as many rows as it takes. */
internal fun places(n: Int, wide: Dp, tall: Dp): List<Pair<Dp, Dp>> {
    val rows = (n + 3) / 4
    return List(rows) { row -> n / rows + if (row < n % rows) 1 else 0 }.flatMapIndexed { row, many ->
        List(many) { i ->
            val x = (i + 0.5f) / many
            // The ones in the middle sit a little higher.
            val arc = (x - 0.5f) * (x - 0.5f) * 0.16f
            wide * (0.03f + 0.94f * x) to tall * ((if (rows == 1) 0.185f else 0.135f + 0.14f * row) + if (many > 1) arc else 0f)
        }
    }
}

/** Everyone that the chosen files can go to. */
@Composable
fun Targets(targets: List<Target>, colors: List<Color>, feel: Feel, onTap: (Target) -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val places = places(targets.size, maxWidth, maxHeight)
    val big = if (targets.size <= 4) 68.dp else 56.dp
    targets.forEachIndexed { i, t ->
        key(t.id) {
            val x by animateDpAsState(places[i].first, spring(0.7f, 220f), label = "x")
            val y by animateDpAsState(places[i].second, spring(0.7f, 220f), label = "y")
            val mark = if (t.id == Target.SEVERAL || t.id == Target.MORE) Mark.SEVERAL else if (t.id == Target.CODE) Mark.CODE else if (t.id == Target.BACK) Mark.BACK else if (t.screen) Mark.SCREEN else Mark.LETTER
            Circle(Spot(t.name, t.words, mark, t.there), colors, big, i, feel, Modifier.offset(x - 48.dp, y - big / 2)) { onTap(t) }
        }
    }
}

@Composable
internal fun Circle(f: Spot, colors: List<Color>, big: Dp, index: Int, feel: Feel, at: Modifier, onTap: () -> Unit) {
    val tone = LocalTone.current
    val color = colors[index % 4]
    val second = colors[(index + 2) % 4]
    val size = remember { Animatable(0f) }
    LaunchedEffect(Unit) { size.animateTo(1f, spring(0.45f, 320f)) }
    // A small jump when it's done.
    LaunchedEffect(f.done) {
        if (!f.done) return@LaunchedEffect
        size.animateTo(1.18f, tween(110))
        size.animateTo(1f, spring(0.35f, 420f))
    }
    var bounced by remember { mutableStateOf(0L) }
    LaunchedEffect(f.landed) {
        // Lots of small ones at once would only make it shiver.
        val now = System.nanoTime() / 1_000_000
        if (f.landed == 0 || f.done || now - bounced < 260) return@LaunchedEffect
        bounced = now
        size.animateTo(1.1f, tween(80))
        size.animateTo(1f, spring(0.4f, 500f))
    }
    val float by rememberLoop(3_200 + 420 * index)
    val lit by animateFloatAsState(if (f.lit) 1f else 0.38f, tween(250), label = "lit")
    val full by animateFloatAsState(if (f.done) 1f else 0f, tween(320), label = "full")
    val share by animateFloatAsState(f.share ?: if (f.done) 1f else 0f, tween(350, easing = LinearEasing), label = "share")
    val touch = remember { MutableInteractionSource() }
    Column(
        at.width(96.dp).graphicsLayer {
            translationY = sin(float * 2 * PI.toFloat()) * 3.dp.toPx()
            scaleX = size.value
            scaleY = size.value
            alpha = size.value.coerceIn(0f, 1f)
        }.semantics { stateDescription = f.words }
            .clickable(touch, null, enabled = f.enabled, role = Role.Button) { feel.press(); onTap() },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(big).graphicsLayer { alpha = lit }, Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val line = 4.dp.toPx()
                val r = this.size.minDimension / 2 - line / 2
                drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.5f), Color.Transparent), center, r * 1.5f), r * 1.5f)
                drawCircle(tone.card, r)
                if (full > 0) drawCircle(Brush.linearGradient(listOf(color, second)), r * full, alpha = full)
                drawCircle(color.copy(alpha = if (f.share != null) 0.25f else 0.9f), r, style = Stroke(line))
                if (f.share != null) drawArc(color, -90f, 360f * share, false, Offset(center.x - r, center.y - r), Size(2 * r, 2 * r), style = Stroke(line * 1.4f, cap = StrokeCap.Round))
                if (full > 0) tick(full) else if (f.mark == Mark.SCREEN) screen(tone.ink) else if (f.mark == Mark.SEVERAL) several(colors) else if (f.mark == Mark.CODE) code(tone.ink) else if (f.mark == Mark.BACK) back(tone.ink) else if (f.mark == Mark.FOLDER) folder(tone.ink, color, second, share)
            }
            if (full < 0.5f && f.mark == Mark.LETTER) Text(f.name.take(1).uppercase(), color = tone.ink, fontSize = (big.value * 0.38f).sp, fontWeight = FontWeight.Bold)
        }
        Text(
            f.name, Modifier.padding(top = 6.dp), color = tone.ink.copy(alpha = if (f.quiet) 0.5f else 1f), fontSize = 13.sp, lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
        Text(f.words, color = tone.soft, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

private fun DrawScope.screen(ink: Color) {
    val u = size.minDimension / 68f
    drawRoundRect(ink, center + Offset(-14f * u, -12f * u), Size(28f * u, 18f * u), CornerRadius(3.5f * u), style = Stroke(3f * u))
    drawLine(ink, center + Offset(-7f * u, 12f * u), center + Offset(7f * u, 12f * u), 3f * u, StrokeCap.Round)
}

/** The corners of a QR code. */
private fun DrawScope.code(ink: Color) {
    val u = size.minDimension / 68f
    for ((x, y) in listOf(-13f to -13f, 3f to -13f, -13f to 3f)) drawRoundRect(ink, center + Offset(x * u, y * u), Size(10f * u, 10f * u), CornerRadius(2f * u), style = Stroke(3f * u))
    for ((x, y) in listOf(2f to 2f, 10f to 2f, 6f to 6f, 2f to 10f, 10f to 10f)) drawRect(ink, center + Offset(x * u, y * u), Size(4f * u, 4f * u))
}

private fun DrawScope.back(ink: Color) {
    val u = size.minDimension / 68f
    val tip = center + Offset(-11f * u, 0f)
    drawLine(ink, tip, center + Offset(12f * u, 0f), 3.4f * u, StrokeCap.Round)
    for (y in listOf(-9f, 9f)) drawLine(ink, tip, center + Offset(-2f * u, y * u), 3.4f * u, StrokeCap.Round)
}

/** A folder that fills up from the bottom, as far as [share] goes. */
private fun DrawScope.folder(ink: Color, color: Color, second: Color, share: Float) {
    val u = size.minDimension / 68f
    val a = center + Offset(-15f * u, -12f * u)
    val shape = Path().apply {
        moveTo(a.x + 3f * u, a.y)
        lineTo(a.x + 10f * u, a.y)
        lineTo(a.x + 14f * u, a.y + 4.5f * u)
        lineTo(a.x + 27f * u, a.y + 4.5f * u)
        quadraticTo(a.x + 30f * u, a.y + 4.5f * u, a.x + 30f * u, a.y + 7.5f * u)
        lineTo(a.x + 30f * u, a.y + 21f * u)
        quadraticTo(a.x + 30f * u, a.y + 24f * u, a.x + 27f * u, a.y + 24f * u)
        lineTo(a.x + 3f * u, a.y + 24f * u)
        quadraticTo(a.x, a.y + 24f * u, a.x, a.y + 21f * u)
        lineTo(a.x, a.y + 3f * u)
        quadraticTo(a.x, a.y, a.x + 3f * u, a.y)
        close()
    }
    if (share > 0) clipPath(shape) {
        val top = a.y + 24f * u * (1 - share)
        drawRect(Brush.linearGradient(listOf(second, color), Offset(a.x, a.y), Offset(a.x, a.y + 24f * u)), Offset(a.x, top), Size(30f * u, 24f * u * share))
    }
    drawPath(shape, ink, style = Stroke(2.8f * u, join = StrokeJoin.Round))
}

private fun DrawScope.several(colors: List<Color>) {
    val u = size.minDimension / 68f
    for ((i, at) in listOf(Offset(-9f, 6f), Offset(9f, 6f), Offset(0f, -9f)).withIndex()) drawCircle(colors[i], 7f * u, center + at * u)
}

private fun DrawScope.tick(t: Float) {
    val u = size.minDimension / 68f
    val a = center + Offset(-13f * u, 1f * u)
    val b = center + Offset(-4f * u, 10f * u)
    val d = center + Offset(14f * u, -9f * u)
    val first = (t / 0.4f).coerceAtMost(1f)
    val second = ((t - 0.4f) / 0.6f).coerceIn(0f, 1f)
    drawLine(Color.White, a, a + (b - a) * first, 5f * u, StrokeCap.Round)
    if (second > 0) drawLine(Color.White, b, b + (d - b) * second, 5f * u, StrokeCap.Round)
}


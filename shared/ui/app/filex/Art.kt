package app.filex

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** What gets close to each other in the picture. */
enum class Duo { PHONES, COMPUTER, COMPUTERS }

/**
 * Two phones, top to top, or a phone under a computer screen. While searching they call out; once
 * connected they keep bumping.
 */
@Composable
fun Hero(connected: Boolean, who: Duo, colors: List<Color>, modifier: Modifier) {
    val tone = LocalTone.current
    val t by rememberInfiniteTransition("hero").animateFloat(
        0f, 1f, infiniteRepeatable(tween(if (connected) 2600 else 3400, easing = LinearEasing)), "hero",
    )
    val near = remember { Animatable(if (connected) 1f else 0f) }
    LaunchedEffect(connected) { near.animateTo(if (connected) 1f else 0f, spring(0.7f, 120f)) }
    Canvas(modifier) {
        val w = 88.dp.toPx()
        val h = 150.dp.toPx()
        val mid = Offset(size.width / 2, size.height / 2)
        // Rushes in, touches at 0.4, springs back.
        val knock = when {
            t < 0.4f -> 1f - (t / 0.4f).pow(3)
            else -> 1f - 0.5f.pow((t - 0.4f) * 16f) * kotlin.math.cos((t - 0.4f) * 15f)
        }
        val apart = (30.dp.toPx() + 7.dp.toPx() * sin(t * 2 * PI.toFloat())) * (1 - near.value) + 11.dp.toPx() * knock * near.value
        if (near.value < 0.9f) for (i in 0..2) {
            val r = (t + i / 3f) % 1f
            drawCircle(
                colors[i % 4].copy(alpha = (1 - r) * 0.55f * (1 - near.value)),
                20.dp.toPx() + r * size.minDimension * 0.5f, mid, style = Stroke(3.dp.toPx() * (1.4f - r)),
            )
        }
        val since = t - 0.4f
        if (since in 0f..0.4f) {
            val r = since / 0.4f
            drawCircle(
                Brush.radialGradient(
                    listOf(colors[0].copy(alpha = (1 - r) * 0.75f * near.value), Color.Transparent),
                    mid, 26.dp.toPx() + r * 120.dp.toPx(),
                ),
                26.dp.toPx() + r * 120.dp.toPx(), mid,
            )
            for (i in 0..1) {
                val reach = 14.dp.toPx() + r * 54.dp.toPx()
                val side = if (i == 0) -1 else 1
                for (k in -1..1) drawLine(
                    colors[(k + 5) % 4].copy(alpha = (1 - r) * near.value),
                    mid + Offset(side * (w / 2 + 4.dp.toPx()), k * 5.dp.toPx()),
                    mid + Offset(side * (w / 2 + reach), k * (6.dp.toPx() + r * 20.dp.toPx())),
                    4.dp.toPx() * (1 - r), StrokeCap.Round,
                )
            }
        }
        if (who == Duo.COMPUTERS) laptop(Offset(mid.x, mid.y + apart / 2), tone, colors)
        else phone(Offset(mid.x - w / 2, mid.y + apart / 2), Size(w, h), tone, colors, up = true)
        if (who != Duo.PHONES) {
            screen(Offset(mid.x, mid.y - apart / 2), tone, colors)
        } else {
            phone(Offset(mid.x - w / 2, mid.y - apart / 2 - h), Size(w, h), tone, colors, up = false)
        }
    }
}

private fun DrawScope.laptop(top: Offset, tone: Tone, colors: List<Color>) {
    val w = 168.dp.toPx()
    val h = 106.dp.toPx()
    val base = 10.dp.toPx()
    val at = Offset(top.x - w / 2, top.y)
    val round = CornerRadius(14.dp.toPx())
    drawRoundRect(tone.ink, at, Size(w, h), round)
    drawRect(tone.ink, at + Offset(0f, h / 2), Size(w, h / 2))
    val rim = 5.dp.toPx()
    drawRoundRect(
        Brush.verticalGradient(listOf(colors[0], colors[1].copy(alpha = 0.75f), tone.card), at.y, at.y + h),
        at + Offset(rim, rim), Size(w - 2 * rim, h - 2 * rim), CornerRadius(10.dp.toPx()),
    )
    drawRoundRect(tone.ink, Offset(top.x - w / 2 - 16.dp.toPx(), top.y + h), Size(w + 32.dp.toPx(), base), CornerRadius(base / 2))
}

private fun DrawScope.screen(foot: Offset, tone: Tone, colors: List<Color>) {
    val w = 196.dp.toPx()
    val h = 118.dp.toPx()
    val base = 7.dp.toPx()
    val neck = 15.dp.toPx()
    drawRoundRect(tone.ink, Offset(foot.x - 38.dp.toPx(), foot.y - base), Size(76.dp.toPx(), base), CornerRadius(base / 2))
    drawRect(tone.ink, Offset(foot.x - 8.dp.toPx(), foot.y - base - neck), Size(16.dp.toPx(), neck))
    val at = Offset(foot.x - w / 2, foot.y - base - neck - h)
    drawRoundRect(tone.ink, at, Size(w, h), CornerRadius(14.dp.toPx()))
    val rim = 5.dp.toPx()
    drawRoundRect(
        Brush.verticalGradient(listOf(tone.card, colors[1].copy(alpha = 0.75f), colors[0]), at.y, at.y + h),
        at + Offset(rim, rim), Size(w - 2 * rim, h - 2 * rim), CornerRadius(10.dp.toPx()),
    )
}

private fun DrawScope.phone(at: Offset, s: Size, tone: Tone, colors: List<Color>, up: Boolean) {
    val round = CornerRadius(20.dp.toPx())
    drawRoundRect(tone.ink, at, s, round)
    val rim = 5.dp.toPx()
    val glow = listOf(colors[0], colors[1].copy(alpha = 0.75f), tone.card)
    drawRoundRect(
        Brush.verticalGradient(if (up) glow else glow.reversed(), at.y, at.y + s.height * if (up) 0.75f else 1f),
        at + Offset(rim, rim), Size(s.width - 2 * rim, s.height - 2 * rim), CornerRadius(15.dp.toPx()),
    )
    val camera = at + Offset(s.width / 2, if (up) 14.dp.toPx() else s.height - 14.dp.toPx())
    drawCircle(tone.ink, 3.5.dp.toPx(), camera)
}

/** Sparks that stream out through the top while sending, or in from it while receiving. */
@Composable
fun Stream(leaving: Boolean, colors: List<Color>, modifier: Modifier) {
    val sparks = remember { Random(7).let { r -> List(34) { floatArrayOf(r.nextFloat(), r.nextFloat(), r.nextFloat()) } } }
    val t by rememberInfiniteTransition("stream").animateFloat(
        0f, 1f, infiniteRepeatable(tween(3000, easing = LinearEasing)), "stream",
    )
    Canvas(modifier) {
        sparks.forEachIndexed { i, (x, start, depth) ->
            // Whole laps only, so the loop has no seam.
            val laps = if (depth > 0.5f) 2 else 1
            val along = (start + t * laps) % 1f
            val y = if (leaving) 1f - along else along
            // Narrow at the top, where the phones touch.
            val spread = 0.12f + 0.5f * y
            val px = size.width * (0.5f + (x - 0.5f) * 2f * spread)
            val long = (10 + 26 * depth).dp.toPx()
            val fade = sin(along * PI.toFloat())
            drawLine(
                colors[i % 4].copy(alpha = fade * (0.35f + 0.5f * depth)),
                Offset(px, y * size.height), Offset(px, y * size.height + long),
                (2 + 3 * depth).dp.toPx(), StrokeCap.Round,
            )
        }
    }
}

/** A tick that draws itself. */
@Composable
fun Tick(colors: List<Color>, modifier: Modifier) {
    val disc = remember { Animatable(0f) }
    val line = remember { Animatable(0f) }
    LaunchedEffect(Unit) { disc.animateTo(1f, spring(0.5f, 300f)) }
    LaunchedEffect(Unit) { line.animateTo(1f, tween(380, delayMillis = 160)) }
    Canvas(modifier) {
        val r = 62.dp.toPx() * disc.value
        val c = center
        drawCircle(Brush.linearGradient(listOf(colors[0], colors[2]), c - Offset(r, r), c + Offset(r, r)), r, c)
        val a = c + Offset(-24.dp.toPx(), 2.dp.toPx())
        val b = c + Offset(-7.dp.toPx(), 19.dp.toPx())
        val d = c + Offset(26.dp.toPx(), -17.dp.toPx())
        val first = (line.value / 0.35f).coerceAtMost(1f)
        val second = ((line.value - 0.35f) / 0.65f).coerceIn(0f, 1f)
        val ink = Color.White
        if (first > 0) drawLine(ink, a, a + (b - a) * first, 8.dp.toPx(), StrokeCap.Round)
        if (second > 0) drawLine(ink, b, b + (d - b) * second, 8.dp.toPx(), StrokeCap.Round)
    }
}

package app.filex

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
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
import kotlin.random.Random

/** What a circle has in it. */
private enum class Mark { LETTER, SCREEN, SEVERAL }

/** A circle with a name below it. [share] is how far its files have come, while they're on their way. */
private class Spot(
    val name: String, val words: String, val mark: Mark = Mark.LETTER, val lit: Boolean = true, val quiet: Boolean = false,
    val share: Float? = null, val done: Boolean = false, val enabled: Boolean = true,
)

/** Where the middle of each circle goes, for [n] of them: up to four in an arc, and as many rows as it takes. */
private fun places(n: Int, wide: Dp, tall: Dp): List<Pair<Dp, Dp>> {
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
fun Targets(targets: List<Target>, colors: List<Color>, feel: Feel, onTap: (Int) -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val places = places(targets.size, maxWidth, maxHeight)
    val big = if (targets.size <= 4) 68.dp else 56.dp
    targets.forEachIndexed { i, t ->
        key(t.id) {
            val x by animateDpAsState(places[i].first, spring(0.7f, 220f), label = "x")
            val y by animateDpAsState(places[i].second, spring(0.7f, 220f), label = "y")
            val mark = if (t.id == Target.SEVERAL) Mark.SEVERAL else if (t.id > 0) Mark.SCREEN else Mark.LETTER
            Circle(Spot(t.name, t.words, mark, t.there), colors, big, i, feel, Modifier.offset(x - 48.dp, y - big / 2)) { onTap(t.id) }
        }
    }
}

/**
 * Everyone who has come, each with a stream of light of their own while the files go over. [calling] is while
 * more can come, and [middle] is where the files are, from 0 at the top to 1.
 */
@Composable
fun Friends(friends: List<Friend>, colors: List<Color>, feel: Feel, calling: Boolean, middle: Float, onTap: (String) -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    if (calling) Calls(colors, middle)
    val places = places(friends.size, maxWidth, maxHeight)
    val big = if (friends.size <= 4) 68.dp else 56.dp
    val from = maxHeight * middle
    friends.forEachIndexed { i, f ->
        key(f.peer) {
            val x by animateDpAsState(places[i].first, spring(0.7f, 220f), label = "x")
            val y by animateDpAsState(places[i].second, spring(0.7f, 220f), label = "y")
            if (f.moving) Beam(colors[i % 4], colors[(i + 1) % 4], { from }, { x to y }, big, f.progress!!.doneBytes > 0)
            val spot = Spot(f.name, f.words(), lit = f.there && !f.out, quiet = f.out, share = f.progress?.share?.takeIf { f.moving }, done = f.done, enabled = f.open)
            Circle(spot, colors, big, i, feel, Modifier.offset(x - 48.dp, y - big / 2)) { onTap(f.peer) }
        }
    }
}

/** Rings that go out from the files, to whoever is around. */
@Composable
private fun Calls(colors: List<Color>, middle: Float) {
    val t by rememberInfiniteTransition("calls").animateFloat(0f, 1f, infiniteRepeatable(tween(4200, easing = LinearEasing)), "calls")
    Canvas(Modifier.fillMaxSize()) {
        for (i in 0..2) {
            val r = (t + i / 3f) % 1f
            drawCircle(
                colors[i % 4].copy(alpha = (1 - r) * (r * 8f).coerceAtMost(1f) * 0.4f),
                80.dp.toPx() + r * size.width * 0.75f, Offset(size.width / 2, size.height * middle), style = Stroke(3.dp.toPx() * (1.3f - r)),
            )
        }
    }
}

@Composable
private fun Circle(f: Spot, colors: List<Color>, big: Dp, index: Int, feel: Feel, at: Modifier, onTap: () -> Unit) {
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
    val float by rememberInfiniteTransition("float").animateFloat(0f, 1f, infiniteRepeatable(tween(3200 + 420 * index, easing = LinearEasing)), "float")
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
                if (full > 0) tick(full) else if (f.mark == Mark.SCREEN) screen(tone.ink) else if (f.mark == Mark.SEVERAL) several(colors)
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

/** Sparks from the files to one friend, after a card of its own that leads the way. [flowing] is when files really move. */
@Composable
private fun Beam(color: Color, second: Color, from: () -> Dp, to: () -> Pair<Dp, Dp>, big: Dp, flowing: Boolean) {
    val sparks = remember { Random(color.value.toLong()).let { r -> List(16) { floatArrayOf(r.nextFloat(), r.nextFloat() - 0.5f, r.nextFloat()) } } }
    val t by rememberInfiniteTransition("beam").animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing)), "beam")
    val lead = remember { Animatable(0f) }
    LaunchedEffect(Unit) { lead.animateTo(1f, tween(720)) }
    val strong by animateFloatAsState(if (flowing) 1f else 0.35f, tween(400), label = "strong")
    Canvas(Modifier.fillMaxSize()) {
        val a = Offset(size.width / 2, from().toPx())
        val b = to().let { (x, y) -> Offset(x.toPx(), y.toPx() + big.toPx() * 0.45f) }
        // Straight up first, and then over to them.
        val c = Offset(a.x + (b.x - a.x) * 0.12f, a.y + (b.y - a.y) * 0.62f)
        fun point(k: Float): Offset {
            val j = 1 - k
            return a * (j * j) + c * (2 * j * k) + b * (k * k)
        }
        sparks.forEachIndexed { i, (start, side, depth) ->
            // Whole laps only, so the loop has no seam.
            val k = (start + t * if (depth > 0.5f) 2 else 1) % 1f
            // Further behind than the card is where nothing has come yet.
            if (k > lead.value) return@forEachIndexed
            val shift = Offset(side * 26.dp.toPx() * (1 - k), 0f)
            drawLine(
                (if (i % 3 == 0) second else color).copy(alpha = sin(k * PI.toFloat()).coerceAtLeast(0f) * (0.4f + 0.55f * depth) * strong),
                point(k) + shift, point((k + 0.035f + 0.05f * depth).coerceAtMost(1f)) + shift * 0.96f, (2 + 3 * depth).dp.toPx(), StrokeCap.Round,
            )
        }
        val p = lead.value
        if (p < 1f) {
            val at = point(p)
            val w = 46.dp.toPx() * (1 - 0.65f * p)
            val h = w * 1.29f
            rotate((b.x - a.x) / size.width * 60f * p, at) {
                drawRoundRect(Brush.linearGradient(listOf(color, second), at - Offset(w, h) / 2f, at + Offset(w, h) / 2f), at - Offset(w, h) / 2f, Size(w, h), CornerRadius(w * 0.2f), alpha = 1f - p * p * p)
            }
        }
    }
}

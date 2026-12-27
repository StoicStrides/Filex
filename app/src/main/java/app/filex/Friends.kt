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

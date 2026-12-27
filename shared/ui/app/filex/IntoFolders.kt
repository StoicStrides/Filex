package app.filex

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.filex.core.Part
import app.filex.core.Progress
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** A folder that files are going into. [files] is 0 and [share] null while it isn't clear how much it gets, and [now] is when it's getting something. */
data class Stop(val name: String, val files: Int, val doneFiles: Int, val share: Float?, val now: Boolean) {
    val done get() = files in 1..doneFiles
    val words get() = if (done || files == 0) files(maxOf(doneFiles, files)) else "$doneFiles of $files"
}

/** Every folder that these files go to, by what [name] says it's called. */
fun Progress.stops(name: (Part) -> String): List<Stop> {
    val names = parts.map(name)
    val all = parts.indices.groupBy { names[it] }
    return all.map { (name, some) ->
        val here = some.map { parts[it] }
        val bytes = here.sumOf { it.bytes }
        // Without knowing how much each one gets, it's still clear when there's only one.
        val sure = here.all { it.files > 0 }
        Stop(
            name, if (sure) here.sumOf { it.files } else if (all.size == 1) count else 0, here.sumOf { it.doneFiles },
            if (sure && bytes > 0) (here.sumOf { it.doneBytes }.toFloat() / bytes).coerceIn(0f, 1f) else if (all.size == 1) share else null, now in some,
        )
    }
}

/**
 * The files split up on their way, with a stream that bends to whichever folder is getting something. [middle] is where
 * the files are, and [at] where the folders go, both from 0 at the top to 1.
 */
@Composable
fun IntoFolders(moving: Boolean, stops: List<Stop>, colors: List<Color>, middle: Float, at: Float) {
    // They stay for a moment after the last file, to show that they're full.
    var last by remember { mutableStateOf(stops) }
    LaunchedEffect(stops, moving) { if (moving) last = stops else last = last.map { it.copy(now = false) } }
    AnimatedVisibility(moving && stops.isNotEmpty(), Modifier.fillMaxSize(), enter = fadeIn(tween(150)), exit = fadeOut(tween(420, delayMillis = 380))) {
        val all = (if (moving && stops.isNotEmpty()) stops else last).take(MOST)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val below = at > middle
            val big = if (all.size <= 4) 68.dp else 56.dp
            // The same rows as for people, starting from another height.
            val rows = places(all.size, maxWidth, maxHeight)
            val places = rows.map { (x, y) -> x to maxHeight * at + (y - rows[0].second) }
            val from = maxHeight * middle
            all.forEachIndexed { i, s ->
                key(s.name) {
                    val x by animateDpAsState(places[i].first, spring(0.7f, 220f), label = "x")
                    val y by animateDpAsState(places[i].second, spring(0.7f, 220f), label = "y")
                    if (!s.done) Beam(colors[i % 4], colors[(i + 1) % 4], { from }, { x to y }, big, s.now, below, idle = 0.1f)
                    Circle(
                        Spot(s.name, s.words, Mark.FOLDER, share = s.share ?: 0f, done = s.done, enabled = false, landed = s.doneFiles),
                        colors, big, i, Quietly, Modifier.offset(x - 48.dp, y - big / 2),
                    ) {}
                }
            }
        }
    }
}

private val Quietly = object : Feel {}

/** More folders than this don't fit, and hardly anyone sends to that many at once. */
private const val MOST = 8

/** Sparks from the files to one friend or folder, which can also be [below] them, after a card of its own that leads the way. [flowing] is when files really move. */
@Composable
internal fun Beam(color: Color, second: Color, from: () -> Dp, to: () -> Pair<Dp, Dp>, big: Dp, flowing: Boolean, below: Boolean = false, idle: Float = 0.35f) {
    val sparks = remember { Random(color.value.toLong()).let { r -> List(16) { floatArrayOf(r.nextFloat(), r.nextFloat() - 0.5f, r.nextFloat()) } } }
    val t by rememberInfiniteTransition("beam").animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing)), "beam")
    val lead = remember { Animatable(0f) }
    LaunchedEffect(Unit) { lead.animateTo(1f, tween(720)) }
    val strong by animateFloatAsState(if (flowing) 1f else idle, tween(400), label = "strong")
    Canvas(Modifier.fillMaxSize()) {
        val a = Offset(size.width / 2, from().toPx())
        val b = to().let { (x, y) -> Offset(x.toPx(), y.toPx() + big.toPx() * if (below) -0.45f else 0.45f) }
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
            rotate((b.x - a.x) / size.width * (if (below) -60f else 60f) * p, at) {
                drawRoundRect(Brush.linearGradient(listOf(color, second), at - Offset(w, h) / 2f, at + Offset(w, h) / 2f), at - Offset(w, h) / 2f, Size(w, h), CornerRadius(w * 0.2f), alpha = 1f - p * p * p)
            }
        }
    }
}

package app.filex

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * How the glass breaks when two phones touch. It starts where they do, and follows the pulse around the edge. Every place
 * has a moment, [Splinter.at], from 0 at the point of contact to 1 on the far side, and is open once the crack has come that
 * far. No two are the same: it all follows from [seed].
 */
internal class Web(size: Size, dp: Float, seed: Long) {
    class Splinter(val a: Offset, val b: Offset, val at: Float, val wide: Int, val colour: Int)
    /** A piece between cracks. It has tilted a little, so the light on it is different, and falls off to one side. */
    class Shard(val path: Path, val at: Float, val light: Brush, val shine: Float)

    private val r = Random(seed)
    private val w = size.width
    private val h = size.height
    private val way = w + h
    // Wide windows would get huge cracks otherwise.
    private val unit = minOf(w, 460f * dp)
    private val all = ArrayList<Splinter>()
    val shards = ArrayList<Shard>()

    /** By how wide they are, each with the earliest first. */
    val splinters: List<List<Splinter>>
    /** The two ends of each one after the other, which is how lots of them are drawn at once. */
    val ends: List<List<Offset>>
    val byColour: List<List<List<Offset>>>

    init {
        star()
        for (side in listOf(-1f, 1f)) edge(side)
        shards.sortBy { it.at }
        splinters = List(WIDTHS.size) { n -> all.filter { it.wide == n }.sortedBy { it.at } }
        ends = splinters.map { some -> some.flatMap { listOf(it.a, it.b) } }
        byColour = List(4) { c -> splinters.map { some -> some.filter { it.colour == c }.flatMap { listOf(it.a, it.b) } } }
        all.clear()
    }

    private fun between(a: Float, b: Float) = a + r.nextFloat() * (b - a)
    private fun toward(angle: Float, far: Float) = Offset(cos(angle) * far, sin(angle) * far)

    /** One crack that runs from the edge into the glass, and how far along every point of it is. */
    private class Ray(val at: Float) {
        val points = ArrayList<Pair<Float, Offset>>()
        val long get() = points.last().first
        fun point(far: Float): Offset {
            val n = points.indexOfFirst { it.first >= far }.takeIf { it > 0 } ?: return if (far <= 0f) points[0].second else points.last().second
            val (a, p) = points[n - 1]
            val (b, q) = points[n]
            return lerp(p, q, (far - a) / (b - a))
        }
    }

    /** Nearly straight, with a slow bend and now and then a kink. */
    private fun ray(from: Offset, angle: Float, long: Float, at: Float, wide: Float): Ray {
        val ray = Ray(at)
        ray.points += 0f to from
        var p = from
        var heading = angle
        val bend = between(-0.10f, 0.10f)
        var gone = 0f
        val colour = r.nextInt(4)
        while (gone < long && ray.points.size < 16) {
            val step = minOf(unit * between(0.045f, 0.12f), long - gone + unit * 0.01f)
            heading += bend + if (r.nextFloat() < 0.18f) between(-0.38f, 0.38f) else between(-0.07f, 0.07f)
            val to = p + toward(heading, step)
            val n = (wide * (1f - 0.65f * gone / long)).let { x -> if (x > 0.66f) 0 else if (x > 0.38f) 1 else 2 }
            all += Splinter(p, to, at + gone / way * 0.6f, n, colour)
            gone += step
            p = to
            ray.points += gone to p
            // A fine one that splits off, and goes nowhere.
            if (r.nextFloat() < 0.16f) {
                val turn = between(0.25f, 0.7f) * if (r.nextBoolean()) 1 else -1
                all += Splinter(p, p + toward(heading + turn, unit * between(0.04f, 0.12f)), at + gone / way * 0.6f, 2, colour)
            }
        }
        return ray
    }

    /** What joins two cracks that are next to each other, and the pieces that it leaves between them. */
    private fun join(a: Ray, b: Ray, depths: List<Float>, missing: Float) {
        var before = 0f to 0f
        for ((n, depth) in depths.withIndex()) {
            val far = depth * between(0.88f, 1.12f) to depth * between(0.88f, 1.12f)
            if (far.first > a.long || far.second > b.long) return
            val p = a.point(far.first)
            val q = b.point(far.second)
            val at = maxOf(a.at, b.at) + depth / way * 0.6f + 0.006f
            val bent = lerp(p, q, between(0.3f, 0.7f)) + toward(between(0f, 6.28f), (q - p).getDistance() * 0.07f)
            val there = r.nextFloat() >= missing + 0.12f * n
            if (there) for ((x, y) in listOf(p to bent, bent to q)) all += Splinter(x, y, at, if (n == 0) 1 else 2, r.nextInt(4))
            val corners = listOf(a.point(before.first), p) + (if (there) listOf(bent) else emptyList()) + listOf(q, b.point(before.second))
            piece(corners, at)
            before = far
        }
    }

    private fun piece(corners: List<Offset>, at: Float) {
        val middle = corners.reduce(Offset::plus) / corners.size.toFloat()
        val far = corners.maxOf { (it - middle).getDistance() }
        if (far < 1f) return
        val tilt = toward(between(0f, 6.28f), far)
        val up = r.nextFloat() < 0.6f
        val colour = if (up) Color.White else Color.Black
        shards += Shard(
            Path().apply {
                moveTo(corners[0].x, corners[0].y)
                corners.drop(1).forEach { lineTo(it.x, it.y) }
                close()
            },
            at, Brush.linearGradient(listOf(colour, colour.copy(alpha = 0.12f), Color.Transparent), middle - tilt, middle + tilt), between(0.25f, 1f) * if (up) 0.27f else 0.40f,
        )
    }

    /** Where they touched: cracks in every direction, with rings between them. */
    private fun star() {
        val middle = Offset(w / 2 + between(-0.03f, 0.03f) * unit, 0f)
        val count = r.nextInt(10, 15)
        val rays = List(count) { i ->
            val angle = PI.toFloat() * (0.04f + 0.92f * (i + between(0.15f, 0.85f)) / count)
            ray(middle, angle, unit * between(0.16f, 0.46f) * (0.6f + 0.4f * sin(angle)), 0f, between(0.6f, 1.05f))
        }
        val rings = listOf(between(0.025f, 0.035f), between(0.06f, 0.08f), between(0.11f, 0.14f), between(0.19f, 0.24f), between(0.30f, 0.35f)).map { it * unit }
        for ((a, b) in rays.zipWithNext()) join(a, b, rings, 0.06f)
    }

    /** Along the edge, on one side: cracks that come in from it, mostly leaning the way that the pulse goes. */
    private fun edge(side: Float) {
        var gone = w / 2 * 0.45f + between(0f, 0.12f) * unit
        var last: Ray? = null
        while (gone < way * 0.99f) {
            val s = gone / way
            // Along the top, then down the side, and back in along the bottom.
            val (p, inward, onward) = when {
                gone < w / 2 -> Triple(Offset(w / 2 + side * gone, 0f), Offset(0f, 1f), Offset(side, 0f))
                gone < w / 2 + h -> Triple(Offset(if (side > 0) w else 0f, gone - w / 2), Offset(-side, 0f), Offset(0f, 1f))
                else -> Triple(Offset(w / 2 + side * (way - gone), h), Offset(0f, -1f), Offset(-side, 0f))
            }
            val heading = inward + onward * if (r.nextFloat() < 0.75f) between(0.1f, 1.1f) else between(-0.5f, 0.1f)
            // Weaker the further it has come, but now and then a long one.
            val long = unit * between(0.07f, 0.20f) * (1.1f - 0.5f * s) * if (r.nextFloat() < 0.16f) between(1.5f, 2.4f) else 1f
            val next = ray(p, atan2(heading.y, heading.x), long, s, between(0.4f, 0.95f) * (1.1f - 0.35f * s))
            // Sometimes there's a gap, or it would look like a pattern.
            last?.let { if (r.nextFloat() < 0.78f) join(it, next, listOf(between(0.03f, 0.05f), between(0.075f, 0.11f), between(0.15f, 0.19f)).map { d -> d * unit }, 0.10f) }
            last = next
            gone += unit * if (r.nextFloat() < 0.2f) between(0.16f, 0.30f) else between(0.05f, 0.13f)
        }
    }

    companion object {
        /** In dp. */
        val WIDTHS = listOf(1.35f, 0.85f, 0.5f)
        /** How far the pulse goes on while one splinter opens. */
        const val OPENS = 0.035f
    }
}

/** [far] is how far it has come on the way that the pulse goes, and beyond 1 all of it is open. [warm] is how much light is still in it. */
private fun DrawScope.draw(web: Web, far: Float, warm: Float, colors: List<Color>, dark: Boolean) {
    for (s in web.shards) {
        if (s.at > far) break
        drawPath(s.path, s.light, ((far - s.at) / Web.OPENS).coerceAtMost(1f) * s.shine * (0.55f + 0.45f * warm) * if (dark) 0.8f else 1f)
    }
    // A hint of the colours stays in all of it.
    if (warm > 0.01f && far > 1f) for (c in 0..3) for ((n, ends) in web.byColour[c].withIndex()) drawPoints(ends, PointMode.Lines, colors[c], Web.WIDTHS[n].dp.toPx() * 3.4f, StrokeCap.Round, alpha = 0.34f * warm * ((far - 1f) / (END - 1f)).coerceIn(0f, 1f))
    val silver = if (dark) Color(0xFFF4F1FF) else Color(0xFFFFFFFF)
    val deep = if (dark) Color.Black else Color(0xFF3A3346)
    val strong = 0.55f + 0.45f * warm
    for ((n, some) in web.splinters.withIndex()) {
        val line = Web.WIDTHS[n].dp.toPx()
        // Most of them have been open for a while, and those go all at once.
        val calm = some.count { it.at <= far - HOT }
        if (calm > 0) {
            val ends = web.ends[n].subList(0, calm * 2)
            // The two sides of a crack: one is in the shade, and the other one catches the light.
            translate(0.7.dp.toPx(), 0.9.dp.toPx()) { drawPoints(ends, PointMode.Lines, deep, line * 1.25f, StrokeCap.Butt, alpha = (if (dark) 0.60f else 0.42f) * strong) }
            drawPoints(ends, PointMode.Lines, silver, line, StrokeCap.Butt, alpha = (if (dark) 0.68f else 0.95f) * strong)
        }
        for (i in calm until some.size) {
            val s = some[i]
            if (s.at > far) break
            val to = lerp(s.a, s.b, ((far - s.at) / Web.OPENS).coerceAtMost(1f))
            // The light of the pulse is still in there.
            val hot = exp(-(far - s.at) * 15f)
            drawLine(deep, s.a + Offset(0.7.dp.toPx(), 0.9.dp.toPx()), to + Offset(0.7.dp.toPx(), 0.9.dp.toPx()), line * 1.25f, StrokeCap.Round, alpha = (if (dark) 0.60f else 0.42f) * strong)
            drawLine(colors[s.colour], s.a, to, line * (2f + 7f * hot), StrokeCap.Round, alpha = 0.42f * hot, blendMode = if (dark) BlendMode.Plus else BlendMode.SrcOver)
            drawLine(silver, s.a, to, line * (1f + 0.7f * hot), StrokeCap.Round, alpha = ((if (dark) 0.68f else 0.95f) * strong + 0.32f * hot).coerceAtMost(1f))
        }
    }
}

/** How long, on the way of the pulse, a splinter is drawn by itself. */
private const val HOT = 0.26f

/** The end of the way, with enough to spare for the longest crack there. */
private const val END = 1.3f

/**
 * The glass over the whole screen, which breaks with every one of the [bumps] and mends again: along with the files while
 * those are on their way, or by itself when nothing comes of it.
 */
@Composable
fun Cracks(scene: Scene, bumps: Int, share: Float, colors: List<Color>, feel: Feel, modifier: Modifier = Modifier) {
    val dark = LocalTone.current.dark
    val dp = LocalDensity.current.density
    var web by remember { mutableStateOf<Web?>(null) }
    var size by remember { mutableStateOf(Size.Zero) }
    val far = remember { Animatable(0f) }
    val warm = remember { Animatable(0f) }
    var seen by remember { mutableIntStateOf(0) }
    val live by rememberUpdatedState(share)

    LaunchedEffect(scene, bumps, size == Size.Zero) {
        if (size == Size.Zero) return@LaunchedEffect
        if (bumps > seen) {
            seen = bumps
            web = Web(size, dp, Random.nextLong())
            far.snapTo(-0.01f)
            warm.snapTo(1f)
            coroutineScope {
                launch {
                    delay(60)
                    // It gets quieter the further away it is.
                    val until = System.nanoTime() + 850_000_000
                    while (System.nanoTime() < until) {
                        feel.tick(0.15f + 0.6f * Random.nextFloat() * (until - System.nanoTime()) / 850_000_000f)
                        delay(Random.nextLong(24, 95))
                    }
                }
                delay(45)
                far.animateTo(END, tween(1_060, easing = CubicBezierEasing(0.25f, 0.55f, 0.35f, 1f)))
            }
        }
        if (web == null) return@LaunchedEffect
        when (scene) {
            // Waits for the swipe, with some of the light still in it.
            Scene.ARMED, Scene.PEER_ARMED, Scene.ASKED, Scene.GATHERING -> {
                launch { far.animateTo(END, tween(200)) }
                warm.animateTo(0.3f, tween(1_400))
            }
            Scene.SENDING, Scene.GETTING, Scene.SHARING -> snapshotFlow { live }.collectLatest { far.animateTo((1f - it) * END, tween(350, easing = LinearEasing)) }
            else -> {
                if (far.value > 1f) delay(350)
                launch { warm.animateTo(1f, tween(200)) }
                far.animateTo(-0.02f, tween((900 * far.value.coerceIn(0.2f, 1f)).toInt(), easing = CubicBezierEasing(0.5f, 0f, 0.6f, 1f)))
                web = null
            }
        }
    }

    // In a layer of its own, because it hardly ever changes while everything around it does.
    Canvas(modifier.onSizeChanged { size = Size(it.width.toFloat(), it.height.toFloat()) }.graphicsLayer {}) {
        web?.let { if (far.value > 0f) draw(it, far.value, warm.value, colors, dark) }
    }
}

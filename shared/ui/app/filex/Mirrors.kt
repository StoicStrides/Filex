package app.filex

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * What the screen breaks into when two phones touch: flat, sharp shapes that start where they do and follow the edge around.
 * Every place has a moment, [Shard.at], from 0 at the point of contact to 1 on the far side. No two are the same: it all
 * follows from [seed]. A PC is touched at the bottom, and there it's [flipped]. The files are around [heart], and [files] is
 * how many of the shards show those.
 */
internal class Shards(val size: Size, dp: Float, seed: Long, private val flipped: Boolean = false, private val heart: Float = 0.385f, private val files: Float = 0.8f) {
    /** From [a], where the pulse gets to first. */
    class Edge(val a: Offset, val b: Offset, val at: Float, val wide: Int, val colour: Int)
    /** [light] is for when there's no mirror in it. */
    class Shard(val corners: List<Offset>, val at: Float, val light: Brush, val shine: Float) {
        val middle = corners.reduce(Offset::plus) / corners.size.toFloat()
        val path = Path().apply {
            moveTo(corners[0].x, corners[0].y)
            corners.drop(1).forEach { lineTo(it.x, it.y) }
            close()
        }
    }
    /** A corner of the shapes, and when the pulse gets there. */
    private class Spot(val p: Offset, val at: Float, val row: Int)

    private val r = Random(seed)
    private val w = size.width
    private val h = size.height
    private val way = w + h
    // A wide window would get huge ones otherwise.
    private val unit = min(w, 460f * dp)
    private val spots = ArrayList<Spot>()

    val shards: List<Shard>
    /** By how wide they are, each with the earliest first. */
    val edges: List<List<Edge>>
    /** The two ends of each one after the other, which is how lots of them are drawn at once. */
    val ends: List<List<Offset>>

    /** Which shard every place belongs to, as a colour, and what each of them shows. That's how the shader knows. */
    val map: ImageBitmap
    val facts: ImageBitmap
    val scale: Float

    init {
        star()
        for (side in listOf(-1f, 1f)) side(side)
        val corners = triangles(spots.map { it.p }).filter(::fits)
        // Two that share an edge are sometimes one, for shapes with four sides.
        val beside = HashMap<Long, ArrayList<Int>>()
        corners.forEachIndexed { n, t -> for ((a, b) in sides(t)) beside.getOrPut(key(a, b)) { ArrayList(2) } += n }
        val mine = IntArray(corners.size) { it }
        val taken = BooleanArray(corners.size)
        for (two in beside.values.filter { it.size == 2 }) if (r.nextFloat() < 0.20f && two.none { taken[it] }) {
            if (four(corners[two[0]], corners[two[1]]) == null) continue
            two.forEach { taken[it] = true }
            mine[two[1]] = two[0]
        }
        val groups = corners.indices.groupBy { mine[it] }.values.toList()
        val at = HashMap<Int, Float>()
        shards = groups.map { some ->
            val begins = some.flatMap { corners[it].toList() }.map { spots[it].at }.average().toFloat()
            some.forEach { at[mine[it]] = begins }
            shard(if (some.size == 1) corners[some[0]].map { spots[it].p } else four(corners[some[0]], corners[some[1]])!!, begins)
        }.sortedBy { it.at }
        val all = beside.entries.mapNotNull { (k, two) ->
            if (two.size == 2 && mine[two[0]] == mine[two[1]]) return@mapNotNull null
            val (a, b) = listOf(spots[(k shr 32).toInt()], spots[k.toInt()]).sortedBy { it.at }
            // On the edge of the screen there's nothing to see.
            if (a.p.x == b.p.x && (a.p.x == 0f || a.p.x == w) || a.p.y == b.p.y && (a.p.y == 0f || a.p.y == h)) return@mapNotNull null
            Edge(a.p, b.p, two.minOf { at.getValue(mine[it]) }, if (two.size == 1) 2 else if (max(a.at, b.at) * way < unit * 0.27f) 0 else 1, r.nextInt(4))
        }
        edges = List(WIDTHS.size) { n -> all.filter { it.wide == n }.sortedBy { it.at } }
        ends = edges.map { some -> some.flatMap { listOf(it.a, it.b) } }
        // Fine enough to hide under the edges, and never more than 6 MB.
        scale = min(1f, sqrt(1_400_000f / (w * h)))
        map = map()
        facts = facts()
        spots.clear()
    }

    private fun between(a: Float, b: Float) = a + r.nextFloat() * (b - a)
    private fun spot(p: Offset, at: Float, row: Int) { spots += Spot(if (flipped) Offset(p.x, h - p.y) else p, at, row) }

    /** Rings around where they touched, each turned half a step from the one before, so that there are triangles between them. */
    private fun star() {
        val middle = Offset(w / 2, 0f)
        spot(middle, 0f, 0)
        var many = r.nextInt(3, 6)
        val twist = between(-0.3f, 0.3f)
        for ((n, far) in listOf(between(0.07f, 0.09f), between(0.15f, 0.18f), between(0.22f, 0.26f)).withIndex()) {
            for (i in 0..many) {
                val turn = (i + if (n % 2 == 0) 0f else 0.5f) / many
                if (turn > 1f) continue
                val edge = turn < 0.001f || turn > 0.999f
                val angle = PI.toFloat() * if (edge) turn else (turn + (twist + between(-0.12f, 0.12f)) / many).coerceIn(0.03f, 0.97f)
                val out = unit * far * if (edge) 1f else between(0.92f, 1.08f)
                val p = middle + Offset(cos(angle), sin(angle)) * out
                // The last ring isn't whole.
                if (n == 2 && !edge && r.nextFloat() < 0.3f) continue
                spot(Offset(p.x.coerceIn(0f, w), if (edge) 0f else p.y), out / way, if (edge) 0 else n + 1)
            }
            many += r.nextInt(1, 3)
        }
    }

    /** Along the edge on one side: a row on it, one further in between those, and here and there a third. */
    private fun side(side: Float) {
        /** What's this far along the way, and this deep. */
        fun put(gone: Float, deep: Float, row: Int) {
            val p = when {
                gone < w / 2 -> Offset(w / 2 + side * gone, deep)
                gone < w / 2 + h -> Offset(if (side > 0) w - deep else deep, gone - w / 2)
                else -> Offset(w / 2 + side * (way - gone), h - deep)
            }
            // Around a corner, the rows of both edges would cross.
            val space = min(min(p.x, w - p.x), min(p.y, h - p.y))
            if (space < deep * 0.98f) return
            spot(p, (gone + deep * 0.5f) / way, row)
        }
        val step = unit * between(0.12f, 0.155f)
        var gone = unit * 0.28f + step * between(0.35f, 0.8f)
        // The corners are always there, or it would be cut off next to them.
        val turns = listOf(w / 2, w / 2 + h)
        var last = 0f
        while (gone < way - step * 0.3f) {
            val here = turns.firstOrNull { it > last && it < gone + step * 0.5f } ?: gone
            last = here
            put(here, 0f, 0)
            put(here + step * between(0.42f, 0.58f), unit * between(0.065f, 0.095f), 1)
            if (r.nextFloat() < 0.38f) put(here + step * between(-0.08f, 0.08f), unit * between(0.115f, 0.15f) * (1.1f - 0.3f * gone / way), 2)
            gone = here + step * between(0.9f, 1.1f)
        }
        if (side > 0) spot(Offset(w / 2, h), 1f, 0)
    }

    private fun sides(t: IntArray) = listOf(t[0] to t[1], t[1] to t[2], t[2] to t[0])
    private fun key(a: Int, b: Int) = min(a, b).toLong() shl 32 or max(a, b).toLong()

    /** Leaves out what would reach across the middle, and slivers. A few of the inner ones are missing as well, so that it ends unevenly. */
    private fun fits(t: IntArray): Boolean {
        val (a, b, c) = t.map { spots[it] }
        fun corner(s: Spot) = (s.p.x == 0f || s.p.x == w) && (s.p.y == 0f || s.p.y == h)
        if (corner(a) || corner(b) || corner(c)) return true
        val long = maxOf((a.p - b.p).getDistance(), (b.p - c.p).getDistance(), (c.p - a.p).getDistance())
        if (long > unit * 0.28f) return false
        val area = abs((b.p.x - a.p.x) * (c.p.y - a.p.y) - (b.p.y - a.p.y) * (c.p.x - a.p.x)) / 2
        if (area < long * long * 0.07f) return false
        return minOf(a.row, b.row, c.row) == 0 || maxOf(a.row, b.row, c.row) < 2 || r.nextFloat() > 0.12f
    }

    private fun turns(a: Offset, b: Offset, c: Offset) = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)

    /** The shape of two triangles that share an edge, unless there would be a dent in it. */
    private fun four(one: IntArray, other: IntArray): List<Offset>? {
        val (a, b) = one.filter { it in other }
        val all = listOf(one.first { it !in other }, a, other.first { it !in one }, b).map { spots[it].p }
        val turns = all.indices.map { turns(all[it], all[(it + 1) % 4], all[(it + 2) % 4]) }
        return all.takeIf { turns.all { it > 1f } || turns.all { it < -1f } }
    }

    private fun shard(some: List<Offset>, at: Float): Shard {
        // Always the same way around, so that the shader knows which side of an edge is the inside.
        val corners = if (turns(some[0], some[1], some[2]) < 0) some.reversed() else some
        val middle = corners.reduce(Offset::plus) / corners.size.toFloat()
        val far = corners.maxOf { (it - middle).getDistance() }
        val angle = between(0f, 6.28f)
        val tilt = Offset(cos(angle), sin(angle)) * far
        val up = r.nextFloat() < 0.62f
        val colour = if (up) Color.White else Color.Black
        return Shard(corners, at, Brush.linearGradient(listOf(colour, colour.copy(alpha = 0.12f), Color.Transparent), middle - tilt, middle + tilt), between(0.3f, 1f) * if (up) 0.30f else 0.42f)
    }

    private fun byte(n: Float) = (n.coerceIn(0f, 1f) * 255).roundToInt()

    /** Not smooth at the edges, because a number in between two shards would be a third one. */
    private fun plain() = Paint().apply { isAntiAlias = false }

    private fun map() = ImageBitmap(max(1, (w * scale).roundToInt()), max(1, (h * scale).roundToInt())).also { image ->
        val canvas = Canvas(image)
        val paint = plain()
        paint.color = Color.Black
        canvas.drawRect(Rect(0f, 0f, image.width.toFloat(), image.height.toFloat()), paint)
        canvas.scale(scale, scale)
        shards.forEachIndexed { n, s ->
            paint.color = Color((n + 1) % 256, (n + 1) / 256, 0)
            canvas.drawPath(s.path, paint)
        }
    }

    /** A column for each shard. See the shader for what the rows are. */
    private fun facts() = ImageBitmap(shards.size, 8).also { image ->
        val canvas = Canvas(image)
        val paint = plain()
        shards.forEachIndexed { n, s ->
            val middle = s.middle
            // The others show something close by. So do the ones below a PC's buttons, where words would get in the way.
            val to = if (r.nextFloat() < files && !(flipped && s.at * way < w * 0.6f)) Offset(0.5f + between(-0.19f, 0.19f) * unit / w, heart + between(-0.23f, 0.23f) * unit / h)
            else Offset(middle.x / w + between(-0.16f, 0.16f) * unit / w, middle.y / h + between(-0.2f, 0.2f) * unit / h)
            val rows = listOf(
                Color(byte(middle.x / w), byte(middle.y / h), byte(s.at)),
                // Turned by a twelfth at a time, like in a kaleidoscope.
                Color(byte(to.x), byte(to.y), r.nextInt(12) * 21),
                Color(byte(between(0f, 1f)), byte(between(0f, 1f)), byte(between(0f, 1f))),
                Color(byte(between(0f, 1f)), byte(between(0f, 1f)), 0),
            ) + List(4) {
                // Three of 8 bits are two of 12. The last one is there twice when there are only three.
                val p = s.corners[min(it, s.corners.lastIndex)]
                val x = (p.x / w * 4095).roundToInt()
                val y = (p.y / h * 4095).roundToInt()
                Color(x shr 4, (x and 15 shl 4) or (y shr 8), y and 255)
            }
            rows.forEachIndexed { y, colour ->
                paint.color = colour
                canvas.drawRect(Rect(n.toFloat(), y.toFloat(), n + 1f, y + 1f), paint)
            }
        }
    }

    companion object {
        /** In dp. */
        val WIDTHS = listOf(1.3f, 1f, 0.7f)
        /** How far the pulse goes on while one shard turns over. */
        const val TURNS = 0.24f

        /** Joins points into triangles that are as even as they can be (Delaunay's way, one point after the other). */
        fun triangles(points: List<Offset>): List<IntArray> {
            val far = points.maxOf { max(abs(it.x), abs(it.y)) } * 20 + 1
            val all = points.map { it.x.toDouble() to it.y.toDouble() } + listOf(-far.toDouble() to -far.toDouble(), 3.0 * far to -far.toDouble(), -far.toDouble() to 3.0 * far)
            val n = points.size
            var found = listOf(intArrayOf(n, n + 1, n + 2))
            /** Whether [p] is inside the circle through the corners. */
            fun inside(t: IntArray, p: Pair<Double, Double>): Boolean {
                val (a, b, c) = t.map { all[it].first - p.first to all[it].second - p.second }
                val d = (a.first * a.first + a.second * a.second) * (b.first * c.second - c.first * b.second) -
                    (b.first * b.first + b.second * b.second) * (a.first * c.second - c.first * a.second) +
                    (c.first * c.first + c.second * c.second) * (a.first * b.second - b.first * a.second)
                val (x, y, z) = t.map { all[it] }
                val way = (y.first - x.first) * (z.second - x.second) - (y.second - x.second) * (z.first - x.first)
                return if (way > 0) d > 0 else d < 0
            }
            for (i in 0 until n) {
                val (gone, kept) = found.partition { inside(it, all[i]) }
                val around = HashMap<Pair<Int, Int>, Int>()
                for (t in gone) for ((a, b) in listOf(t[0] to t[1], t[1] to t[2], t[2] to t[0])) around.merge(min(a, b) to max(a, b), 1, Int::plus)
                found = kept + around.filterValues { it == 1 }.keys.map { (a, b) -> intArrayOf(a, b, i) }
            }
            return found.filter { t -> t.all { it < n } }
        }
    }
}

/**
 * Turns every shard over once the pulse gets to it, and then it's a piece of thick glass: you see through it, bent, and the
 * rest of the screen is reflected in it. In facts, a shard has its middle and its moment (0), what it reflects and how that's
 * turned (1), how it faces the light, how much it magnifies and which way it turns over (2), its colour and how it sways (3),
 * and its corners (4 to 7).
 */
private const val MIRRORS = """
uniform shader content;
uniform shader map;
uniform shader facts;
uniform float2 size;
uniform float scale;
uniform float far;
uniform float turns;
uniform float sway;
uniform float dark;
uniform float dp;
layout(color) uniform half4 c0;
layout(color) uniform half4 c1;
layout(color) uniform half4 c2;
layout(color) uniform half4 c3;

half3 paint(float t) {
    half3 c = mix(c0.rgb, c1.rgb, half(smoothstep(0.0, 0.33, t)));
    c = mix(c, c2.rgb, half(smoothstep(0.33, 0.66, t)));
    return mix(c, c3.rgb, half(smoothstep(0.66, 1.0, t)));
}

float shard(float2 p) {
    float3 m = map.eval(p * scale).rgb;
    return floor(m.r * 255.0 + 0.5) + 256.0 * floor(m.g * 255.0 + 0.5) - 0.5;
}

float3 fact(float x, float row) { return facts.eval(float2(x, row + 0.5)).rgb; }

float2 corner(float x, float n) {
    float3 c = floor(fact(x, 4.0 + n) * 255.0 + 0.5);
    float high = floor(c.g / 16.0);
    return float2(c.r * 16.0 + high, (c.g - high * 16.0) * 256.0 + c.b) / 4095.0 * size;
}

float3 look(float2 p) { return content.eval(clamp(p, float2(1.0), size - 2.0)).rgb; }

/** Red, green and blue are bent a little differently. */
float3 look(float2 p, float2 split) { return float3(look(p + split).r, look(p).g, look(p - split).b); }

/** Which way the glass slopes down here, and how far inside the nearest edge it is. It's flat but for a rim. */
float3 slope(float2 p, float x, float rim) {
    float2 a = corner(x, 0.0);
    float2 b = corner(x, 1.0);
    float2 c = corner(x, 2.0);
    float2 e = corner(x, 3.0);
    // All four edges at once: where each begins, and which way it goes.
    float4 x0 = float4(a.x, b.x, c.x, e.x);
    float4 y0 = float4(a.y, b.y, c.y, e.y);
    float4 dx = x0.yzwx - x0;
    float4 dy = y0.yzwx - y0;
    float4 square = dx * dx + dy * dy;
    // Along the edge of the screen it just goes on, and with three corners, one of the edges isn't there.
    float4 there = step(float4(1.0), square) * (1.0 - step(max(x0, x0.yzwx), float4(1.0))) * (1.0 - step(max(y0, y0.yzwx), float4(1.0))) *
        (1.0 - step(float4(size.x - 1.0), min(x0, x0.yzwx))) * (1.0 - step(float4(size.y - 1.0), min(y0, y0.yzwx)));
    float4 one = inversesqrt(max(square, float4(1.0)));
    dx *= one;
    dy *= one;
    float4 in4 = (float4(p.y) - y0) * dx - (float4(p.x) - x0) * dy + (1.0 - there) * 1.0e5;
    float4 steep = 1.0 - clamp(in4 / rim, 0.0, 1.0);
    steep *= steep;
    return float3(dot(steep, dy), -dot(steep, dx), min(min(in4.x, in4.y), min(in4.z, in4.w)));
}

half4 main(float2 p) {
    float2 sun = float2(-0.5, -0.866);
    float2 at = p;
    float x = shard(p);
    bool under = x < 0.0;
    if (under) {
        // The shards are a little above the rest, so there may be a shadow here.
        at = p + sun * 9.0 * dp;
        x = shard(at);
        if (x < 0.0) return content.eval(p);
    }
    float3 a = fact(x, 0.0);
    float open = clamp((far - a.b) / turns, 0.0, 1.0);
    if (open <= 0.0) return content.eval(p);
    float3 rim = slope(at, x, 7.0 * dp);
    if (under) return half4(half3(look(p) * (1.0 - open * smoothstep(0.0, 9.0 * dp, rim.z) * mix(0.16, 0.45, dark))), 1.0);
    float3 b = fact(x, 1.0);
    float3 c = fact(x, 2.0);
    float3 e = fact(x, 3.0);
    open = open * open * (3.0 - 2.0 * open);
    float2 d = p - a.rg * size;
    // It turns around an axis through its middle, so what's on it gets narrow and then wide again.
    float2 axis = float2(cos(c.b * 6.28318), sin(c.b * 6.28318));
    float narrow = cos(open * 3.14159);
    float2 w = d + axis * dot(d, axis) * (1.0 / max(abs(narrow), 0.12) - 1.0);
    float3 tint = float3(paint(e.r));
    // It flashes when it's edge on.
    float edge = (open - 0.5) / 0.20;
    float3 flash = (tint * 0.75 + 0.35) * exp(-edge * edge) * mix(0.35, 0.60, dark);
    if (narrow > 0.0) return half4(half3(clamp(look(a.rg * size + w) + flash, 0.0, 1.0)), 1.0);
    float back = smoothstep(0.5, 0.9, open);
    float steep = min(length(rim.xy), 1.0);

    // Through it: every piece bends that another way, and its rim a lot more.
    float2 lean = axis * (c.r - 0.3) * 22.0 * dp;
    float3 through = look(p + lean - rim.xy * 16.0 * dp, lean * 0.10 + rim.xy * 4.0 * dp);
    through = through * mix(float3(0.93, 0.96, 0.99), float3(0.80), dark) + tint * mix(0.02, 0.05, dark);

    // In it: a turned piece of the screen, by a twelfth at a time, like in a kaleidoscope.
    float turn = floor(b.b * 255.0 / 21.0 + 0.5) * 0.5235988 + sway * (e.g - 0.5) * 0.16;
    float2 seen = float2(cos(turn) * w.x + sin(turn) * w.y, sin(turn) * w.x - cos(turn) * w.y) * mix(0.75, 1.5, c.g);
    float2 side = normalize(d + 0.001);
    float3 mirrored = look(b.rg * size + seen + rim.xy * 10.0 * dp, side * 1.2 * dp + rim.xy * 3.0 * dp);
    float3 k = mix(through, mirrored, clamp(mix(0.38, 0.92, c.r) + 0.10 * steep, 0.0, 1.0));

    // Nothing in it gets as bright as the words over it, or as dark when it's light.
    float l = dot(k, float3(0.30, 0.59, 0.11));
    float3 calm = dark > 0.5 ? k * 0.85 / (0.60 + l) : 1.0 - (1.0 - k) * 0.45 / (1.32 - l);
    k = mix(k, calm * mix(1.0, mix(0.72, 1.32, c.r), dark), back);

    // A rim is a prism, so there are all colours in it.
    float3 prism = 0.5 + 0.5 * cos(6.28318 * (rim.z / (7.0 * dp) * 1.2 + e.r + float3(0.0, 0.33, 0.67)));
    k = mix(k, prism, back * steep * mix(0.10, 0.18, dark));

    // Light from a window falls on it, on every piece somewhere else, and moves when it does.
    float u = fract(dot(p, float2(0.876, 0.482)) / (150.0 * dp) + e.g * 5.0 + sway * 0.05 + dot(rim.xy, sun) * 0.25);
    float streak = smoothstep(0.10, 0.34, u) * (1.0 - smoothstep(0.34, 0.37, u)) + 0.7 * smoothstep(0.42, 0.43, u) * (1.0 - smoothstep(0.46, 0.47, u));
    float gleam = streak * mix(0.35, 1.0, e.r) * mix(0.50, 0.24, dark);

    // The rim that faces the light is bright, and what goes in there comes out on the other side.
    float facing = dot(rim.xy, sun);
    float hair = 1.0 - smoothstep(0.4 * dp, 1.6 * dp, rim.z);
    gleam += max(facing, 0.0) * mix(0.75, 0.55, dark) + hair * mix(0.30, 0.22, dark);
    k *= 1.0 - back * max(-facing, 0.0) * mix(0.22, 0.38, dark);
    k += back * (tint * 0.6 + 0.4) * max(-facing, 0.0) * (1.0 - smoothstep(0.0, 3.0 * dp, rim.z)) * mix(0.15, 0.55, dark);
    k = 1.0 - (1.0 - clamp(k, 0.0, 1.0)) * (1.0 - back * min(gleam, 0.95));

    // There's a hair's breadth between two of them.
    float whole = mix(1.0, clamp(rim.z - 0.45 * dp + 0.5, 0.0, 1.0), back);
    return half4(half3(mix(look(p) * 0.7, clamp(k + flash, 0.0, 1.0), whole)), 1.0);
}
"""

/** Where the shards are, and how far it has come. */
@Stable
class Mirrors internal constructor() {
    internal var shards: Shards? by mutableStateOf(null)
    internal var size by mutableStateOf(Size.Zero)
    /** On the way that the pulse goes. Beyond 1, all of them are open. */
    internal val far = Animatable(0f)
    /** How much light is still in the edges. */
    internal val warm = Animatable(0f)
    private val lens = Lens(MIRRORS)
    private var made: Any? = null
    private var last: RenderEffect? = null

    /** Null while there's nothing broken. Only made again when something has moved, and [turn] isn't asked for before that. */
    internal fun effect(colors: List<Color>, dark: Boolean, dp: Float, turn: () -> Float): RenderEffect? {
        val now = shards?.takeIf { far.value > 0f } ?: return null.also { made = null; last = null }
        val sway = turn()
        val key = listOf(now, far.value, colors, dark, sway)
        if (made == key) return last
        made = key
        return lens.effect(0f) {
            picture("map", now.map)
            picture("facts", now.facts)
            set("size", now.size.width, now.size.height)
            set("scale", now.scale)
            set("far", far.value)
            set("turns", Shards.TURNS)
            set("sway", sway)
            set("dark", if (dark) 1f else 0f)
            set("dp", dp)
            colors.forEachIndexed { i, c -> colour("c$i", c) }
        }.also { last = it }
    }

    /** The edges, and without [mirrors] also the light on the shards. */
    internal fun draw(on: DrawScope, colors: List<Color>, dark: Boolean, mirrors: Boolean) {
        val now = shards ?: return
        if (far.value > 0f) on.draw(now, far.value, warm.value, colors, dark, mirrors)
    }
}

private fun DrawScope.draw(web: Shards, far: Float, warm: Float, colors: List<Color>, dark: Boolean, mirrors: Boolean) {
    if (!mirrors) for (s in web.shards) {
        if (s.at > far) break
        drawPath(s.path, s.light, ((far - s.at) / Shards.TURNS).coerceAtMost(1f) * s.shine)
    }
    val silver = if (dark) Color(0xFFF4F1FF) else Color.White
    val deep = if (dark) Color.Black else Color(0xFF3A3346)
    // The rims of the mirrors are lit by themselves.
    val strong = if (mirrors) 0.45f * warm else 0.6f + 0.4f * warm
    val shift = 0.8.dp.toPx()
    for ((n, some) in web.edges.withIndex()) {
        val line = Shards.WIDTHS[n].dp.toPx()
        // Most of them have been open for a while, and those go all at once.
        val calm = some.count { it.at <= far - HOT }
        if (calm > 0) {
            val ends = web.ends[n].subList(0, calm * 2)
            // One side is in the shade, and the other one catches the light.
            translate(shift, shift) { drawPoints(ends, PointMode.Lines, deep, line, StrokeCap.Butt, alpha = (if (dark) 0.55f else 0.22f) * strong) }
            drawPoints(ends, PointMode.Lines, silver, line, StrokeCap.Butt, alpha = (if (dark) 0.62f else 0.95f) * strong)
        }
        for (i in calm until some.size) {
            val s = some[i]
            if (s.at > far) break
            // It shoots along with the pulse, and some of that light is still in there.
            val a = s.a
            val b = lerp(a, s.b, ((far - s.at) / 0.06f).coerceAtMost(1f))
            val hot = exp(-(far - s.at) * 11f)
            drawLine(deep, a + Offset(shift, shift), b + Offset(shift, shift), line, StrokeCap.Butt, alpha = (if (dark) 0.55f else 0.22f) * strong)
            drawLine(colors[s.colour], a, b, line * (2f + 7f * hot), StrokeCap.Round, alpha = 0.42f * hot, blendMode = if (dark) BlendMode.Plus else BlendMode.SrcOver)
            drawLine(silver, a, b, line * (1f + 0.8f * hot), StrokeCap.Butt, alpha = ((if (dark) 0.62f else 0.95f) * strong + 0.38f * hot).coerceAtMost(1f))
        }
    }
}

/** How long, on the way of the pulse, an edge is drawn by itself. */
private const val HOT = 0.4f

/** The end of the way, with enough to spare for the last ones to turn over. */
private const val END = 1.3f

/**
 * The screen breaks into mirrors with every one of the [bumps], and they turn back again: along with the files while those
 * are on their way, or by themselves when nothing comes of it.
 */
@Composable
fun rememberMirrors(scene: Scene, bumps: Int, share: Float, feel: Feel, flipped: Boolean = false, heart: Float = 0.385f, files: Float = 0.8f): Mirrors {
    val dp = LocalDensity.current.density
    val mirrors = remember { Mirrors() }
    var seen by remember { mutableIntStateOf(0) }
    var seed by remember { mutableLongStateOf(0) }
    val live by rememberUpdatedState(share)
    val far = mirrors.far
    val warm = mirrors.warm

    val glassy = LocalGlassy.current

    LaunchedEffect(scene, bumps, glassy, mirrors.size == Size.Zero) {
        if (!glassy) {
            // Nothing to break, and nothing to catch up on once there is.
            seen = bumps
            mirrors.shards = null
            return@LaunchedEffect
        }
        if (mirrors.size == Size.Zero) return@LaunchedEffect
        if (bumps > seen) {
            seed = Random.nextLong()
            val size = mirrors.size
            val new = withContext(Dispatchers.Default) { Shards(size, dp, seed, flipped, heart, files) }
            far.snapTo(-0.01f)
            warm.snapTo(1f)
            mirrors.shards = new
            // Not any earlier, because this starts again when anything changes before that.
            seen = bumps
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
                delay(30)
                far.animateTo(END, tween(1_150, easing = CubicBezierEasing(0.25f, 0.55f, 0.35f, 1f)))
            }
        }
        if (mirrors.shards == null) return@LaunchedEffect
        when (scene) {
            // Waits for the swipe, with some of the light still in it.
            Scene.ARMED, Scene.PEER_ARMED, Scene.ASKED, Scene.GATHERING -> {
                launch { far.animateTo(END, tween(200)) }
                warm.animateTo(0.2f, tween(1_400))
            }
            Scene.SENDING, Scene.GETTING, Scene.SHARING -> snapshotFlow { live }.collectLatest { far.animateTo((1f - it) * END, tween(350, easing = LinearEasing)) }
            else -> {
                if (far.value > 1f) delay(350)
                launch { warm.animateTo(1f, tween(200)) }
                far.animateTo(-0.02f, tween((1_000 * far.value.coerceIn(0.2f, 1f)).toInt(), easing = CubicBezierEasing(0.5f, 0f, 0.6f, 1f)))
                mirrors.shards = null
            }
        }
    }
    // The same ones again, when a window gets another size in the meantime.
    LaunchedEffect(dp) {
        snapshotFlow { mirrors.size }.collectLatest { size ->
            if (size == Size.Zero || (mirrors.shards ?: return@collectLatest).size == size) return@collectLatest
            delay(60)
            val new = withContext(Dispatchers.Default) { Shards(size, dp, seed, flipped, heart, files) }
            if (mirrors.shards != null) mirrors.shards = new
        }
    }
    return mirrors
}

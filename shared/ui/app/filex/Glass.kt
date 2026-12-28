package app.filex

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** Soft light in the colours of the glow, for the glass to catch. */
private const val ROOM = """
uniform float2 room;
uniform float drift;
uniform float strength;
layout(color) uniform half4 back;
layout(color) uniform half4 c0;
layout(color) uniform half4 c1;
layout(color) uniform half4 c2;
layout(color) uniform half4 c3;

half3 behind(float2 p) {
    float unit = max(room.x, room.y * 0.55);
    float2 u = (p - room * 0.5) / unit;
    float2 e = room * 0.5 / unit;
    float t = drift * 6.28318;
    float2 a = u - float2(-e.x * 0.85 + 0.10 * sin(t), e.y * 0.80 + 0.06 * cos(t));
    float2 b = u - float2(e.x * 0.95 + 0.08 * cos(t), e.y * 0.52 + 0.10 * sin(t));
    float2 c = u - float2(e.x * 0.25 - 0.12 * sin(t), e.y * 1.08);
    float2 d = u - float2(-e.x * 1.00, -e.y * 0.05 + 0.12 * cos(t));
    half3 k = back.rgb;
    k = mix(k, c3.rgb, half(exp(-dot(d, d) * 7.0) * strength * 0.55));
    k = mix(k, c2.rgb, half(exp(-dot(b, b) * 6.0) * strength * 0.85));
    k = mix(k, c0.rgb, half(exp(-dot(a, a) * 5.0) * strength));
    k = mix(k, c1.rgb, half(exp(-dot(c, c) * 6.0) * strength * 0.7));
    return k;
}

// A little noise, so that soft light doesn't show steps.
half grain(float2 p) { return half((fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453) - 0.5) / 160.0); }
"""

private const val BACKGROUND = ROOM + """
half4 main(float2 p) { return half4(behind(p) + grain(p), 1.0); }
"""

/** One piece of glass. [behind] is what's under it at some place, in the glass's own pixels. */
private const val PIECE = """
uniform float2 size;
uniform float bow;
uniform float dp;
uniform float dark;
uniform float shade;
layout(color) uniform half4 tint;

// How far outside the edge a point is. The corners start gently, and not all at once like a circle's.
float outside(float2 p) {
    float2 q = abs(p - size * 0.5) - size * 0.5 + bow;
    float2 m = max(q, 0.0);
    return pow(pow(m.x, 2.4) + pow(m.y, 2.4), 1.0 / 2.4) + min(max(q.x, q.y), 0.0) - bow;
}

half4 glass(float2 p) {
    float d = outside(p);
    // A soft shadow, a bit lower than the glass.
    float s = max(outside(p - float2(0.0, 4.0 * dp)), 0.0) / (11.0 * dp);
    half under = half(shade * exp(-s * s * 2.0));
    if (d > 1.0) return half4(0.0, 0.0, 0.0, under);
    // The way to the nearest edge.
    float2 q = abs(p - size * 0.5) - size * 0.5 + bow;
    float2 n = q.x > 0.0 && q.y > 0.0 ? normalize(pow(q, float2(1.4))) : q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0);
    n *= sign(p - size * 0.5);
    // Flat in the middle and curved at the edge, so that's where it bends what's behind it.
    float curve = min(15.0 * dp, min(size.x, size.y) * 0.5);
    float h = clamp(1.0 + d / curve, 0.0, 1.0);
    float bend = (1.0 - sqrt(max(1.0 - h * h, 0.0))) * curve * 1.9;
    half3 k = half3(behindAt(p - n * bend * 0.92).r, behindAt(p - n * bend).g, behindAt(p - n * bend * 1.08).b);
    half grey = dot(k, half3(0.3, 0.59, 0.11));
    // The curved part gathers light.
    k = mix(half3(grey), k, half(1.35 + 0.5 * h * h));
    k += (k - half3(grey) * 0.5) * half(0.5 * h * h * h) * (1.0 - tint.a);
    k = mix(k, tint.rgb, tint.a);
    float fall = 1.0 - p.y / size.y;
    k += half(mix(0.02, 0.035, dark) * fall);
    // Light from the top left runs along the edge, and comes out again on the other side.
    float along = dot(n, normalize(float2(-0.55, -0.83)));
    float lit = along > 0.0 ? along * along : along * along * 0.55;
    float l = (d + 0.9 * dp) / (0.75 * dp);
    float line = exp(-l * l);
    k += half(line * (0.10 + 0.62 * lit) * mix(0.9, 0.75, dark));
    k += half(exp(d / (5.0 * dp)) * lit * mix(0.10, 0.12, dark));
    // On something light, it's the thin dark line around it that shows where it ends.
    k -= half((1.0 - dark) * exp(-d * d / (0.36 * dp * dp)) * 0.10);
    half cover = half(clamp(0.5 - d, 0.0, 1.0));
    k = clamp(k + grain(p), half3(0.0), half3(1.0));
    return half4(k * cover, cover + under * (1.0 - cover));
}
"""

/** Over the soft light, which it can work out by itself, so nothing has to be drawn twice. */
private const val OVER_LIGHT = ROOM + "uniform float2 at;\nhalf3 behindAt(float2 p) { return behind(p + at); }\n" + PIECE + """
half4 main(float2 p) { return glass(p); }
"""

/** Over anything else. That comes in blurred, with some to spare all around. */
private const val OVER_ALL = """
uniform shader content;
uniform float spare;
half grain(float2 p) { return half((fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453) - 0.5) / 160.0); }
half3 behindAt(float2 p) { return content.eval(p + spare).rgb; }
""" + PIECE + """
half4 main(float2 p) { return glass(p - spare); }
"""

/** What's behind all the glass on one screen. */
@Stable
class Behind internal constructor(internal val background: GlowPaint, internal val light: GlowPaint, internal val lens: Lens, internal val clock: Clock) {
    internal var colours by mutableStateOf(emptyList<Color>())
    internal var tone by mutableStateOf(Dark)
    internal var place: LayoutCoordinates? = null
    internal var room by mutableStateOf(Size.Zero)
    internal var drift: () -> Float = { 0f }

    /** What was drawn, when that's more than the soft light. */
    internal var picture: GraphicsLayer? by mutableStateOf(null)

    internal fun GlowPaint.settle() = apply {
        set("room", room.width, room.height)
        set("drift", drift())
        set("strength", if (tone.dark) 0.27f else 0.20f)
        colour("back", tone.back)
        colours.forEachIndexed { i, c -> colour("c$i", c) }
    }

    internal fun GlowPaint.piece(size: Size, round: Float, dp: Float, tint: Color) = apply {
        set("size", size.width, size.height)
        set("bow", minOf(round, size.minDimension / 2))
        set("dp", dp)
        set("dark", if (tone.dark) 1f else 0f)
        set("shade", if (tone.dark) 0.34f else 0.13f)
        colour("tint", tint)
    }
}

/** Null where everything is plain, or where glass would only see itself. */
val LocalBehind = staticCompositionLocalOf<Behind?> { null }

/** The colours of the glow, for the light behind the glass. */
val LocalLight = staticCompositionLocalOf { Look().colors }

/** Whether the person wants glass, and this device can draw it. */
val LocalGlassy = staticCompositionLocalOf { false }

@Composable
private fun rememberBehind(colours: List<Color>, drift: () -> Float): Behind {
    val tone = LocalTone.current
    val paint = List(4) { animateColorAsState(colours[it], tween(500), label = "light").value }
    val clock = LocalClock.current
    return remember { Behind(glowPaint(BACKGROUND), glowPaint(OVER_LIGHT), Lens(OVER_ALL), clock) }.also {
        if (it.colours != paint) it.colours = paint
        it.tone = tone
        it.drift = drift
    }
}

/**
 * A place with its own background. With glass on, that's soft light, and whatever is in [content] can be glass over it.
 * [under] is what's drawn behind the glass. Glass bends that too, unless it's [thrifty], which needs a lot less work. That's also
 * what breaks into [mirrors].
 */
@Composable
fun Room(
    colours: List<Color>, modifier: Modifier = Modifier, thrifty: Boolean = false, drift: () -> Float = { 0f },
    mirrors: Mirrors? = null, under: (@Composable BoxScope.() -> Unit)? = null, content: @Composable BoxScope.() -> Unit,
) {
    val tone = LocalTone.current
    if (!LocalGlassy.current) return Box(modifier.background(animateColorAsState(tone.back, label = "back").value)) {
        under?.invoke(this)
        content()
    }
    val behind = rememberBehind(colours, drift)
    val picture = rememberGraphicsLayer()
    val broken = rememberGraphicsLayer()
    val clock = LocalClock.current
    val light = LocalLight.current
    behind.picture = picture.takeIf { under != null && !thrifty }
    Box(modifier) {
        Box(
            // In a layer of its own, so that glass being drawn is never a reason to draw this again. The two would keep each other going.
            Modifier.matchParentSize().onGloballyPositioned { behind.place = it; behind.room = Size(it.size.width.toFloat(), it.size.height.toFloat()); mirrors?.size = behind.room }.graphicsLayer {}
                .then(if (behind.picture == null) Modifier else Modifier.drawWithContent {
                    if (!canGlow()) return@drawWithContent drawContent()
                    picture.record { this@drawWithContent.drawContent() }
                    // They sway a little for as long as anything moves.
                    val effect = mirrors?.effect(light, tone.dark, density) { sin(clock.turn(9_000) * 2 * PI.toFloat()) }
                    if (effect == null) {
                        drawLayer(picture)
                        // It would hold on to the last ones for good.
                        if (broken.renderEffect != null) { broken.renderEffect = null; broken.record {} }
                    } else {
                        broken.renderEffect = effect
                        broken.record { drawLayer(picture) }
                        drawLayer(broken)
                    }
                }),
        ) {
            // The light hardly ever changes, so it's kept as a picture where that's possible.
            Box(Modifier.matchParentSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawBehind { if (!canGlow()) drawRect(tone.back) else if (behind.room != Size.Zero) with(behind) { drawRect(background.settle().brush()) } })
            // Glass in here would be a part of what it looks at.
            if (under != null) CompositionLocalProvider(LocalBehind provides null) { under() }
        }
        // In a layer of its own, because it hardly ever changes while everything around it does.
        if (mirrors != null) Canvas(Modifier.matchParentSize().graphicsLayer {}) { mirrors.draw(this, light, tone.dark, behind.picture != null && canGlow()) }
        CompositionLocalProvider(LocalBehind provides behind) { content() }
    }
}

/** Covers everything, and takes the clicks so that nothing underneath gets them. */
@Composable
fun Cover(content: @Composable BoxScope.() -> Unit) =
    Room(LocalLight.current, Modifier.fillMaxSize().clickable(enabled = false) {}.stirs(LocalClock.current), content = content)

/** The light along the edge of something that isn't glass itself. */
fun rimLight(tone: Tone) = Brush.linearGradient(
    0f to Color.White.copy(alpha = if (tone.dark) 0.62f else 0.95f), 0.35f to Color.White.copy(alpha = 0.10f), 0.7f to Color.White.copy(alpha = 0.05f), 1f to Color.White.copy(alpha = 0.38f),
)

/** Glass where that's on, or else a plain [fill]. [tint] is how much of that colour is in the glass. */
@Composable
fun Modifier.surface(round: Dp, fill: Color, tint: Float = if (LocalTone.current.dark) 0.42f else 0.55f): Modifier {
    val behind = LocalBehind.current
    val shape = RoundedCornerShape(round)
    return if (behind == null) clip(shape).background(fill) else this then Glass(behind, round, fill, fill.copy(alpha = tint * fill.alpha)) then Modifier.clip(shape)
}

private data class Glass(val behind: Behind, val round: Dp, val fill: Color, val tint: Color) : ModifierNodeElement<GlassNode>() {
    override fun create() = GlassNode(this)
    override fun update(node: GlassNode) = node.change(this)
}

private class GlassNode(private var what: Glass) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    private var at = Offset.Zero
    private var layer: GraphicsLayer? = null
    /** What the lens was made for. It only has to be made again when that changes. */
    private var made: Any? = null

    private val behind get() = what.behind
    private val round get() = what.round
    private val tint get() = what.tint

    fun change(what: Glass) {
        this.what = what
        invalidateDraw()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val place = behind.place?.takeIf { it.isAttached } ?: return
        val now = place.localPositionOf(coordinates, Offset.Zero)
        if (now == at) return
        at = now
        invalidateDraw()
    }

    override fun onDetach() {
        layer?.let(requireGraphicsContext()::releaseGraphicsLayer)
        layer = null
        made = null
    }

    override fun ContentDrawScope.draw() {
        val picture = behind.picture
        // Without a graphics chip there's no glass.
        if (!canGlow()) drawRoundRect(what.fill, cornerRadius = CornerRadius(round.toPx())) else if (picture == null) light() else through(picture)
        drawContent()
    }

    private fun DrawScope.light() {
        if (behind.room == Size.Zero) return
        val spare = 26.dp.toPx()
        val brush = with(behind) { light.settle().piece(size, round.toPx(), density, tint).apply { set("at", at.x, at.y) }.brush() }
        drawRect(brush, Offset(-spare, -spare), Size(size.width + 2 * spare, size.height + 2 * spare))
    }

    private fun DrawScope.through(picture: GraphicsLayer) {
        // What's behind it can change with every tick, and only then.
        behind.clock.nanos
        val spare = 32.dp.toPx().roundToInt()
        val mine = layer ?: requireGraphicsContext().createGraphicsLayer().also { layer = it }
        val key = listOf(size, round, tint, density, behind.tone)
        if (made != key) {
            made = key
            mine.renderEffect = behind.lens.effect(7.dp.toPx()) { with(behind) { piece(size, round.toPx(), density, tint).set("spare", spare.toFloat()) } }
        }
        mine.record(this, layoutDirection, IntSize(size.width.roundToInt() + 2 * spare, size.height.roundToInt() + 2 * spare)) {
            translate(spare - at.x, spare - at.y) { drawLayer(picture) }
        }
        mine.topLeft = IntOffset(-spare, -spare)
        drawLayer(mine)
    }
}

package app.filex

import androidx.compose.animation.animateColorAsState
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.sin

/**
 * Light along the edge of the screen. `arc` is how far around a point is, from 0 in the middle of
 * the top edge, where the phones touch, to 1 in the middle of the bottom edge.
 */
private const val SHADER = """
uniform float2 size;
uniform float radius;
uniform float3 turn;   // How far the waves and the colours have come.
uniform float thick;
uniform float front;   // How far around the light reaches.
uniform float power;
uniform float head;    // Extra light where it is still travelling.
uniform float2 tail;   // How fast that fades ahead of it, and behind it.
uniform float burst;   // The flash at the point of contact.
uniform float dark;
layout(color) uniform half4 c0;
layout(color) uniform half4 c1;
layout(color) uniform half4 c2;
layout(color) uniform half4 c3;

float edge(float2 p) {
    float2 q = abs(p - size * 0.5) - (size * 0.5 - radius);
    return radius - length(max(q, 0.0)) - min(max(q.x, q.y), 0.0);
}

float arc(float2 p) {
    float half_ = size.x * 0.5;
    float x = abs(p.x - half_);
    float3 away = float3(p.y, half_ - x, size.y - p.y);  // From the top, the side and the bottom.
    // Mixes the three edges by how near they are, so there's no seam where they meet.
    away = exp((min(away.x, min(away.y, away.z)) - away) / (thick * 1.1));
    float3 along = float3(x, half_ + p.y, half_ + size.y + half_ - x);
    return dot(away, along) / (away.x + away.y + away.z) / (size.x + size.y);
}

half3 paint(float k) {
    k = fract(k) * 4.0;
    half3 a = k < 1.0 ? c0.rgb : k < 2.0 ? c1.rgb : k < 3.0 ? c2.rgb : c3.rgb;
    half3 b = k < 1.0 ? c1.rgb : k < 2.0 ? c2.rgb : k < 3.0 ? c3.rgb : c0.rgb;
    return mix(a, b, half(smoothstep(0.0, 1.0, fract(k))));
}

half4 main(float2 p) {
    float d = max(edge(p), 0.0);
    float s = arc(p);
    // Makes the two sides a little different, but not where they meet.
    float side = sign(p.x - size.x * 0.5) * sin(s * 3.14159) * 0.5;
    float wave = 1.0 + 0.20 * sin(s * 19.0 - turn.x + side * 2.0) + 0.14 * sin(s * 8.0 + turn.y - side);
    float t = thick * wave;
    float core = exp(-pow(d / (t * 0.34), 2.0));
    float halo = exp(-d / (t * 0.95));
    float lit = 1.0 - smoothstep(front - 0.05, front + 0.05, s);
    float tip = exp(-(s > front ? (s - front) * tail.x : (front - s) * tail.y)) * head;
    float a = (core * 0.85 + halo * 0.62) * lit * power + (core * 0.6 + halo * 0.9) * tip;
    float2 c = (p - float2(size.x * 0.5, 0.0)) / size.x;
    float flash = exp(-dot(c, c) * mix(26.0, 5.0, burst)) * burst * 0.95;
    float edges = a;
    a += flash;
    // A little noise, so that the fade doesn't show steps.
    a += (fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453) - 0.5) * 0.012 * min(a * 8.0, 1.0);
    a = clamp(a, 0.0, 1.0);
    half3 colour = paint(s * 0.85 - turn.z + side * 0.08);
    // The flash has its own colours, spreading out from the point of contact.
    colour = mix(colour, paint(length(c) * 0.45 - turn.z), half(flash / (flash + edges + 0.001)));
    colour = mix(colour, half3(1.0), half(core * mix(0.12, 0.45, dark) * min(power, 1.0) * lit + tip * core * 0.4));
    return half4(colour * half(a), half(a));
}
"""

private const val TURN = 6.2831855f

/** Runs a shader. Android and Windows each have their own way: see GlowPaint.kt in both apps. */
interface GlowPaint {
    fun set(name: String, vararg values: Float)
    fun colour(name: String, value: Color)
    fun brush(): ShaderBrush
    /** Numbers in a picture, that aren't to be changed as if they were colours. */
    fun picture(name: String, value: ImageBitmap)
}

/** [lift] is how far the swipe has come: the light gathers at the top as the files leave. */
@Composable
fun Glow(
    scene: Scene,
    bumps: Int,
    share: Float,
    colors: List<Color>,
    thickness: Float,
    radius: Float,
    dark: Boolean,
    modifier: Modifier = Modifier,
    base: Dp = 30.dp,
    /** A bump sends one pulse around, and leaves it to the cracks in the glass to follow. Otherwise it all lights up. */
    pulses: Boolean = false,
    lift: () -> Float = { 0f },
) {
    val shader = remember { glowPaint(SHADER) }
    val front = remember { Animatable(0f) }
    val power = remember { Animatable(0f) }
    val head = remember { Animatable(0f) }
    val burst = remember { Animatable(0f) }
    var seen by remember { mutableIntStateOf(0) }
    var pulsed by remember { mutableStateOf(false) }
    val paint = List(4) { animateColorAsState(colors[it], tween(500), label = "glow") }
    val live by rememberUpdatedState(share)

    val clock = LocalClock.current

    LaunchedEffect(scene, bumps) {
        if (bumps > seen) {
            seen = bumps
            pulsed = pulses
            if (pulses) coroutineScope {
                launch {
                    burst.snapTo(0.8f)
                    burst.animateTo(0f, tween(480))
                }
                power.snapTo(0f)
                head.snapTo(1.5f)
                front.snapTo(0f)
                launch { head.animateTo(1.1f, tween(950)) }
                front.animateTo(1.12f, tween(950, easing = CubicBezierEasing(0.25f, 0.55f, 0.35f, 1f)))
                head.snapTo(0f)
                front.snapTo(0f)
            } else coroutineScope {
                launch {
                    burst.snapTo(1f)
                    burst.animateTo(0f, tween(900))
                }
                launch {
                    head.snapTo(1f)
                    head.animateTo(0f, tween(300, delayMillis = 780))
                }
                launch { power.snapTo(1.25f) }
                front.snapTo(0f)
                front.animateTo(1.1f, tween(950, easing = CubicBezierEasing(0.25f, 0.55f, 0.35f, 1f)))
            }
        }
        val (reach, strength) = when (scene) {
            Scene.PERMISSION, Scene.PROBLEM -> 0f to 0f
            Scene.SEARCHING, Scene.PAIR_PC, Scene.MEET -> 0.10f to 0.35f
            Scene.CODE -> 0.16f to 0.6f
            Scene.IDLE, Scene.CHOSEN, Scene.TROUBLE -> 0.13f to 0.8f
            // Broken glass catches enough light by itself.
            Scene.ARMED -> (if (pulsed) 0.13f else 1.1f) to 0.8f
            Scene.PEER_ARMED, Scene.ASKED, Scene.GATHERING -> 0.30f to 0.9f
            Scene.SENDING, Scene.SHARING -> (1f - live) to 1f
            Scene.GETTING -> live to 1f
            Scene.SENT, Scene.GOT, Scene.SHARED -> 1.1f to 1.1f
        }
        if (scene == Scene.IDLE || scene == Scene.CHOSEN) pulsed = false
        coroutineScope {
            launch { power.animateTo(strength, tween(450)) }
            when (scene) {
                Scene.SENDING, Scene.GETTING, Scene.SHARING -> {
                    launch { head.animateTo(0.9f, tween(300)) }
                    snapshotFlow { live }.collectLatest {
                        front.animateTo((if (scene == Scene.GETTING) it else 1f - it) * 1.02f, tween(350, easing = LinearEasing))
                    }
                }
                Scene.SENT, Scene.GOT, Scene.SHARED -> {
                    launch { head.animateTo(0f, tween(300)) }
                    // One last flash all the way around, and then calm.
                    front.animateTo(1.1f, tween(350))
                    power.animateTo(0.28f, tween(1400))
                }
                else -> {
                    launch { head.animateTo(0f, tween(300)) }
                    front.animateTo(reach, tween(600))
                }
            }
        }
    }

    Canvas(modifier) {
        // Shaders like this one only work on the graphics chip. Anything else goes without the glow.
        if (!canGlow()) return@Canvas
        if (power.value < 0.01f && burst.value < 0.01f && head.value < 0.01f) return@Canvas
        val up = lift()
        val breath = if (front.value < 0.35f) 0.018f * sin(clock.turn(2_856) * TURN) else 0f
        val reach = (front.value + breath) * (1f - 0.8f * up)
        shader.set("size", size.width, size.height)
        shader.set("radius", radius)
        // Each goes around by itself, so it's just as exact after a day.
        shader.set("turn", clock.turn(2_027) * TURN, clock.turn(2_732) * TURN, clock.turn(14_286))
        shader.set("thick", base.toPx() * thickness * (1f + 0.55f * burst.value + 0.5f * up))
        shader.set("front", reach)
        shader.set("power", power.value + 0.5f * up)
        shader.set("head", head.value)
        // The pulse has a sharp front and a long tail.
        val pulse = pulsed && power.value < 0.01f
        shader.set("tail", if (pulse) 60f else 22f, if (pulse) 11f else 22f)
        shader.set("burst", burst.value)
        shader.set("dark", if (dark) 1f else 0f)
        paint.forEachIndexed { i, c -> shader.colour("c$i", c.value) }
        // When only the top is lit, there's no need to work out the rest of the screen.
        val lit = if (reach < 0.2f && burst.value < 0.01f && head.value < 0.01f) minOf(size.height, size.width) else size.height
        drawRect(shader.brush(), size = Size(size.width, lit))
    }
}

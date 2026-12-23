package app.filex

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/** [count] is how many files are inside, when it's a folder. */
data class Card(val name: String, val mime: String, val image: ImageBitmap?, val count: Int = 0)

val CardWidth = 196.dp
val CardHeight = 252.dp

/**
 * Chases [target] like something on a spring. Restarting an ordinary animation every time the finger
 * moves would never let it begin, so this one keeps its speed and simply aims at the newest place.
 */
@Composable
private fun follow(stiffness: Float, damping: Float, jump: Float, target: () -> Float): FloatState {
    val place = remember { mutableFloatStateOf(target()) }
    LaunchedEffect(Unit) {
        val drag = 2 * damping * sqrt(stiffness)
        var speed = 0f
        var aim = target()
        var last = 0L
        while (true) {
            if (abs(target() - place.floatValue) < 0.5f && abs(speed) < 2f) {
                place.floatValue = target()
                speed = 0f
                last = 0L
                snapshotFlow { target() }.first { it != place.floatValue }
            }
            withFrameNanos { now ->
                val to = target()
                // Nobody swipes this far in one frame: the pile was moved somewhere else.
                if (abs(to - aim) > jump) {
                    place.floatValue = to
                    speed = 0f
                }
                aim = to
                val dt = if (last == 0L) 0.008f else ((now - last) / 1e9f).coerceAtMost(0.034f)
                last = now
                var at = place.floatValue
                repeat(6) {
                    speed += ((to - at) * stiffness - speed * drag) * dt / 6
                    at += speed * dt / 6
                }
                place.floatValue = at
            }
        }
    }
    return place
}

/**
 * The files as a fan of cards. [middle] is where the pile should be, in pixels from the top; every
 * card follows it on its own spring, so the pile stretches when it's pulled and settles after.
 */
@Composable
fun BoxScope.Stack(
    cards: List<Card>,
    stats: String,
    colors: List<Color>,
    middle: () -> Float,
    scale: () -> Float,
    feel: Feel,
    /** A move bigger than this in one frame, in pixels, isn't a swipe, so the pile goes there at once. */
    jump: Float = 500f,
) {
    val tone = LocalTone.current
    val sway by rememberInfiniteTransition("sway").animateFloat(
        0f, 2 * PI.toFloat(), infiniteRepeatable(tween(4200, easing = LinearEasing)), "sway",
    )
    val centre = (cards.size - 1) / 2f
    // The first file goes on top, so draw it last.
    for (i in cards.indices.reversed()) key(i) {
        val card = cards[i]
        val y = follow(1500f - 210f * i, 0.72f, jump, middle)
        val shown = remember { Animatable(0f) }
        LaunchedEffect(Unit) {
            delay(45L * (cards.size - i))
            feel.tick(0.35f)
            shown.animateTo(1f, spring(0.58f, 380f))
        }
        // Fans out to both sides, with the first file straight in the middle.
        val place = if (i == 0) 0f else ((i + 1) / 2) * (if (i % 2 == 1) 1f else -1f)
        Box(
            Modifier.align(Alignment.TopCenter).size(CardWidth, CardHeight).graphicsLayer {
                val s = scale() * (0.55f + 0.45f * shown.value)
                translationY = y.floatValue - size.height / 2 + sin(sway + i) * 3.dp.toPx() * scale()
                translationX = place * 40.dp.toPx() * s
                rotationZ = place * 7.5f + sin(sway * 1f + i * 1.7f) * 0.9f
                scaleX = s * (1f - 0.035f * i)
                scaleY = s * (1f - 0.035f * i)
                alpha = (shown.value * 2f).coerceIn(0f, 1f) * (scale() * 5f).coerceIn(0f, 1f)
                shadowElevation = 14.dp.toPx() * scale()
                shape = RoundedCornerShape(26.dp)
                clip = true
            }.background(tone.card).border(1.dp, tone.ink.copy(alpha = 0.10f), RoundedCornerShape(26.dp)),
        ) { Face(card, colors[i % colors.size]) }
    }
    val y = follow(1300f, 0.72f, jump, middle)
    val pill = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(60L * cards.size + 120)
        pill.animateTo(1f, spring(0.5f, 420f))
    }
    Text(
        stats,
        Modifier.align(Alignment.TopCenter).graphicsLayer {
            translationY = y.floatValue + (CardHeight.toPx() * 0.36f) * scale() - size.height / 2
            val s = (0.75f + 0.25f * scale()) * pill.value
            scaleX = s
            scaleY = s
            alpha = (scale() * 5f).coerceIn(0f, 1f)
        }.clip(CircleShape).background(tone.ink).padding(horizontal = 20.dp, vertical = 11.dp),
        color = tone.back, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
    )
}

@Composable
private fun Face(card: Card, colour: Color) {
    val tone = LocalTone.current
    Crossfade(card.image, label = "face") { image ->
        if (image != null) {
            Box(Modifier.fillMaxSize()) {
                Image(image, card.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                if (card.mime.startsWith("video/")) Text(
                    "▶", Modifier.align(Alignment.Center).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f))
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    color = Color.White, fontSize = 22.sp,
                )
                // A cover doesn't show that it's a whole folder, so say so.
                if (card.count > 0) Column(
                    Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)))
                        .padding(start = 18.dp, end = 18.dp, top = 15.dp, bottom = 34.dp),
                ) {
                    Text(card.name, color = Color.White, fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(files(card.count), color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp)
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize().background(
                    Brush.linearGradient(listOf(lerp(tone.card, colour, 0.38f), lerp(tone.card, colour, 0.12f))),
                ).padding(18.dp),
                Arrangement.SpaceBetween,
            ) {
                Text(kind(card), color = tone.ink, fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp, maxLines = 1)
                Row(Modifier.padding(bottom = 54.dp)) {
                    Text(card.name, color = tone.ink, fontSize = 15.sp, lineHeight = 20.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private fun kind(card: Card): String {
    if (card.count > 0) return files(card.count)
    val end = card.name.substringAfterLast('.', "")
    return if (end.length in 1..5) end.uppercase() else when (card.mime.substringBefore('/')) {
        "image" -> "Photo"
        "video" -> "Video"
        "audio" -> "Music"
        else -> "File"
    }
}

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

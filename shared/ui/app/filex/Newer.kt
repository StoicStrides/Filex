package app.filex

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.core.News
import app.filex.core.Update

/** Black or white, whichever is easier to read on all of these. */
private fun inkOn(colors: List<Color>): Color {
    val light = colors.map { it.luminance() }
    return if (light.min() + 0.05f > (1.05f / (light.max() + 0.05f)) * 0.05f) Color(0xFF0D0B12) else Color.White
}

/** Only there while there's something newer to get. It has the colours of the glow, and they fill it up as the update comes in. */
@Composable
fun Newer(update: Update?, glow: List<Color>, feel: Feel, onUpdate: () -> Unit) {
    // What it said stays while it goes away.
    val last = remember { arrayOfNulls<Update>(1) }
    if (update != null) last[0] = update
    AnimatedVisibility(update != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        last[0]?.let { u ->
            val tone = LocalTone.current
            val getting = u.file == null && u.share != null
            val share by animateFloatAsState(if (getting) u.share!! else 1f, label = "share")
            val fill by animateFloatAsState(if (getting) 0.45f else 1f, label = "fill")
            val wander by rememberInfiniteTransition("update").animateFloat(0f, 1f, infiniteRepeatable(tween(7_000, easing = LinearEasing)), "wander")
            val touch = remember { MutableInteractionSource() }
            val pressed by touch.collectIsPressedAsState()
            val size by animateFloatAsState(if (pressed) 0.955f else 1f, spring(0.45f, 700f), label = "press")
            LaunchedEffect(pressed) { if (pressed) feel.press() }
            val ink = if (getting) tone.ink else remember(glow) { inkOn(glow) }
            Row(
                Modifier.fillMaxWidth().graphicsLayer { scaleX = size; scaleY = size }.clip(RoundedCornerShape(22.dp)).background(tone.card)
                    .drawBehind {
                        val w = this.size.width
                        val colors = Brush.horizontalGradient(glow + glow.first(), -w * wander, w - w * wander, TileMode.Repeated)
                        drawRect(colors, size = Size(w * share, this.size.height), alpha = fill)
                    }
                    .clickable(touch, null, enabled = !getting, role = Role.Button, onClick = onUpdate).heightIn(min = 64.dp).padding(horizontal = 16.dp),
                Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
            ) {
                if (!getting) Canvas(Modifier.size(20.dp)) {
                    val line = 2.6.dp.toPx()
                    val (x, y) = center
                    val tip = Offset(x, y + 3.dp.toPx())
                    drawLine(ink, Offset(x, line / 2), tip, line, StrokeCap.Round)
                    for (side in listOf(-1, 1)) drawLine(ink, tip + Offset(side * 5.dp.toPx(), -5.dp.toPx()), tip, line, StrokeCap.Round)
                    drawLine(ink, Offset(x - 7.dp.toPx(), this.size.height - line / 2), Offset(x + 7.dp.toPx(), this.size.height - line / 2), line, StrokeCap.Round)
                }
                Text(
                    if (getting) "Getting the update, ${(u.share!! * 100).toInt()}%" else if (u.file != null) "Install the update" else "Update Filex",
                    color = ink, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

/** What changed since the last version that was here. Only the button closes it, so that a stray tap can't. */
@Composable
fun NewsSheet(news: List<News>, version: String, feel: Feel, modifier: Modifier = Modifier, onDone: () -> Unit) {
    val tone = LocalTone.current
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).clickable(remember { MutableInteractionSource() }, null) {}.then(modifier).padding(18.dp),
        Alignment.Center,
    ) {
        Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().clip(RoundedCornerShape(30.dp)).background(tone.back).padding(22.dp), Arrangement.spacedBy(16.dp)) {
            Text("What’s new", Modifier.semantics { heading() }, color = tone.ink, fontSize = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                for (one in news) {
                    Text("Version $version.${one.build}", Modifier.semantics { heading() }, color = tone.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    for (line in one.lines) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("•", color = tone.soft, fontSize = 16.sp, lineHeight = 23.sp)
                        Text(line, Modifier.weight(1f), color = tone.soft, fontSize = 16.sp, lineHeight = 23.sp)
                    }
                }
            }
            Big("Dismiss", feel, onClick = onDone)
        }
    }
}

/** A download with every version of Filex in it was chosen, which is hardly ever meant for sending. */
@Composable
fun ForAll(feel: Feel, modifier: Modifier = Modifier, onAnswer: (Boolean) -> Unit) {
    val tone = LocalTone.current
    Column(
        Modifier.fillMaxSize().background(tone.back).clickable(enabled = false) {}.then(modifier).padding(30.dp),
        Arrangement.spacedBy(10.dp, Alignment.Bottom), Alignment.CenterHorizontally,
    ) {
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "Update your devices?", color = tone.ink, fontSize = 32.sp, lineHeight = 37.sp, fontWeight = FontWeight.Bold,
                letterSpacing = (-1).sp, textAlign = TextAlign.Center,
            )
            Text(
                "This one, and the ones it’s paired with.", Modifier.padding(top = 10.dp, bottom = 12.dp),
                color = tone.soft, fontSize = 16.sp, lineHeight = 23.sp, textAlign = TextAlign.Center,
            )
        }
        Column(Modifier.widthIn(max = 480.dp), Arrangement.spacedBy(10.dp)) {
            Big("Update", feel) { onAnswer(true) }
            Big("Send it as a file", feel, main = false) { onAnswer(false) }
        }
    }
}

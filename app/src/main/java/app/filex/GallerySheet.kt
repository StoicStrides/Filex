package app.filex

import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.collectLatest
import java.text.DateFormat
import java.util.Date

private typealias Chosen = SnapshotStateMap<Long, Unit>

private val ChosenSaver = Saver<Chosen, LongArray>({ it.keys.toLongArray() }, { ids -> mutableStateMapOf(*ids.map { it to Unit }.toTypedArray()) })

/** Photos and videos to pick from. A tap picks one, and holding and dragging picks everything on the way. */
@Composable
fun GallerySheet(g: Gallery, thumbs: Thumbs, feel: Feel, more: () -> Unit, close: () -> Unit, add: (List<Uri>) -> Unit) {
    val tone = LocalTone.current
    val chosen = rememberSaveable(saver = ChosenSaver) { mutableStateMapOf() }
    var album by rememberSaveable { mutableStateOf<String?>(null) }
    val shots = remember(g, album) { g.shots.orEmpty().let { all -> if (album == null) all else all.filter { it.album == album } } }
    val grid = rememberLazyGridState()
    LaunchedEffect(album) { if (grid.firstVisibleItemIndex > 0 && shots.isNotEmpty()) grid.scrollToItem(0) }
    LaunchedEffect(g) {
        // They may have been deleted in the meantime, or can't be seen any more.
        val there = (g.shots ?: return@LaunchedEffect).mapTo(HashSet(), Shot::id)
        (chosen.keys - there).forEach(chosen::remove)
        if (g.albums.none { it.second == album }) album = null
    }
    val sweep = remember { Sweep(grid, chosen, feel) }.also { it.shots = shots }
    LaunchedEffect(sweep) {
        // Goes on by itself while the finger is near the top or the bottom.
        snapshotFlow { sweep.speed != 0f }.collectLatest { on ->
            while (on) {
                withFrameNanos {}
                grid.scrollBy(sweep.speed)
                sweep.reach()
            }
        }
    }
    BackHandler(onBack = close)
    val density = LocalDensity.current
    var top by remember { mutableStateOf(0.dp) }
    val glassy = LocalGlassy.current
    Room(
        LocalLight.current,
        // Takes the taps, so that nothing underneath gets them.
        Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null, enabled = false) {}.stirs(LocalClock.current), thrifty = rememberThrifty(),
        under = {
            if (g.shots?.isEmpty() == true) Text("There are no photos here yet", Modifier.align(Alignment.Center), color = tone.soft, fontSize = 16.sp)
            // Not before it's known how much is over it, or the first photos would be under that.
            else if (top > 0.dp) LazyVerticalGrid(
                GridCells.Adaptive(104.dp), Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(horizontal = 12.dp).sweeps(sweep, top), grid,
                PaddingValues(top = top, bottom = 130.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(shots, Shot::id, contentType = { 0 }) { shot ->
                    val on by remember(shot.id) { derivedStateOf { shot.id in chosen } }
                    Tile(shot, on, thumbs) {
                        feel.press()
                        if (on) chosen.remove(shot.id) else chosen[shot.id] = Unit
                    }
                }
            }
        },
    ) {
        Column(
            Modifier.fillMaxWidth().onSizeChanged { top = with(density) { it.height.toDp() } }
                // The photos fade out under the title.
                .background(if (glassy) Brush.verticalGradient(0f to tone.back, 0.45f to tone.back.copy(alpha = 0.82f), 1f to tone.back.copy(alpha = 0f)) else SolidColor(tone.back))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)),
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 10.dp, bottom = 4.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                Text("Photos", Modifier.weight(1f), color = tone.ink, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp)
                if (g.some) Corner("Show more", feel, more)
                Corner("Cancel", feel, close)
            }
            if (g.albums.size > 1) Box(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                Pills<String?>(listOf("All" to null) + g.albums, album, feel, wraps = false) { album = it }
            } else Spacer(Modifier.height(8.dp))
        }
        val many by remember { derivedStateOf { chosen.size } }
        // Doesn't count down to nothing while it leaves.
        var last by remember { mutableStateOf(1) }
        if (many > 0) last = many
        AnimatedVisibility(
            many > 0, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 26.dp, vertical = 14.dp),
            enter = slideInVertically(spring(0.7f, 400f)) { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
        ) { Big("Add $last", feel) { add(g.shots.orEmpty().filter { it.id in chosen }.map(Shot::uri)) } }
    }
}

@Composable
private fun Tile(shot: Shot, on: Boolean, thumbs: Thumbs, onTap: () -> Unit) {
    val tone = LocalTone.current
    val t by animateFloatAsState(if (on) 1f else 0f, spring(0.6f, 600f), label = "picked")
    var side by remember { mutableStateOf(0) }
    var picture by remember(shot.id) { mutableStateOf(thumbs.now(shot)) }
    LaunchedEffect(shot.id, side) { if (picture == null && side > 0) picture = thumbs.get(shot, side.coerceAtMost(400)) }
    val about = remember(shot.id) { (if (shot.length == null) "Photo, " else "Video, ") + DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT).format(Date(shot.time)) }
    Box(
        Modifier.aspectRatio(1f).toggleable(on, remember { MutableInteractionSource() }, null, role = Role.Checkbox) { onTap() }
            .semantics { contentDescription = about }.onSizeChanged { side = it.width },
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = 1f - 0.16f * t
                scaleY = scaleX
                shape = RoundedCornerShape((6 + 14 * t.coerceIn(0f, 1f)).dp)
                clip = true
            }.background(tone.card),
        ) {
            picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            if (shot.length != null) Text(
                DateUtils.formatElapsedTime(shot.length / 1000),
                Modifier.align(Alignment.BottomEnd).padding(6.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape).padding(horizontal = 7.dp, vertical = 2.dp),
                color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium,
            )
        }
        if (t > 0.01f) Canvas(
            Modifier.align(Alignment.TopEnd).padding(3.dp).size(26.dp).graphicsLayer { alpha = t.coerceIn(0f, 1f); scaleX = 0.4f + 0.6f * t; scaleY = scaleX },
        ) {
            drawCircle(tone.back)
            drawCircle(tone.ink, size.minDimension / 2 - 2.dp.toPx())
            val a = Offset(size.width * 0.31f, size.height * 0.52f)
            val b = Offset(size.width * 0.44f, size.height * 0.65f)
            val c = Offset(size.width * 0.69f, size.height * 0.37f)
            drawLine(tone.back, a, b, 2.4.dp.toPx(), StrokeCap.Round)
            drawLine(tone.back, b, c, 2.4.dp.toPx(), StrokeCap.Round)
        }
    }
}

/** Picks everything between where the finger went down and where it is, or takes all of that back. */
private class Sweep(private val grid: LazyGridState, private val chosen: Chosen, private val feel: Feel) {
    var shots = emptyList<Shot>()
    /** How far the photos move with every frame. */
    var speed by mutableFloatStateOf(0f)
    private var from = -1
    private var to = -1
    private var picks = true
    private var before = emptySet<Long>()
    private var finger = Offset.Zero

    private fun nearest(at: Offset) = grid.layoutInfo.visibleItemsInfo.minByOrNull { i ->
        val dx = i.offset.x + i.size.width / 2f - at.x
        val dy = i.offset.y + i.size.height / 2f - at.y
        dx * dx + dy * dy
    }

    fun begin(at: Offset): Boolean {
        val i = nearest(at)?.takeIf { at.x - it.offset.x in 0f..it.size.width.toFloat() && at.y - it.offset.y in 0f..it.size.height.toFloat() } ?: return false
        val shot = shots.getOrNull(i.index) ?: return false
        before = chosen.keys.toSet()
        picks = shot.id !in before
        from = i.index
        to = -1
        finger = at
        feel.edge()
        reach()
        return true
    }

    fun move(at: Offset, edge: Float) {
        finger = at
        val high = grid.layoutInfo.viewportSize.height - grid.layoutInfo.beforeContentPadding
        speed = when {
            at.y < edge -> (at.y - edge) * 0.25f
            at.y > high - edge -> (at.y - high + edge) * 0.25f
            else -> 0f
        }
        reach()
    }

    fun reach() {
        val now = nearest(finger)?.index ?: return
        if (now == to || from < 0) return
        val was = if (to < 0) IntRange.EMPTY else minOf(from, to)..maxOf(from, to)
        val range = minOf(from, now)..maxOf(from, now)
        if (to >= 0) feel.tick(0.4f)
        to = now
        Snapshot.withMutableSnapshot {
            for (i in was) if (i !in range) shots.getOrNull(i)?.let { set(it.id, it.id in before) }
            for (i in range) if (i !in was) shots.getOrNull(i)?.let { set(it.id, picks) }
        }
    }

    private fun set(id: Long, on: Boolean) = if (on) chosen[id] = Unit else chosen.remove(id)

    fun end() {
        speed = 0f
        from = -1
    }
}

private fun Modifier.sweeps(sweep: Sweep, top: Dp) = pointerInput(sweep, top) {
    // The first photo starts below what's floating over them.
    fun Offset.inside() = this - Offset(0f, top.toPx())
    awaitEachGesture {
        // Looks before the photos and the scrolling do, and takes over once it's been held for long enough.
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val other = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (e.changes.size > 1 || e.changes.any { it.changedToUpIgnoreConsumed() || (it.position - down.position).getDistance() > viewConfiguration.touchSlop }) break
            }
        }
        if (other != null || !sweep.begin(down.position.inside())) return@awaitEachGesture
        try {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                e.changes.firstOrNull { it.id == down.id }?.let { sweep.move(it.position.inside(), 72.dp.toPx()) }
                e.changes.forEach { it.consume() }
                if (e.changes.none { it.pressed }) break
            }
        } finally {
            sweep.end()
        }
    }
}

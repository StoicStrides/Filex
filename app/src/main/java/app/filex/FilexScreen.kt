package app.filex

import androidx.compose.runtime.DisposableEffect
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.core.Kept
import app.filex.core.LinkState
import app.filex.core.OutFile
import app.filex.core.top
import app.filex.core.Twice
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class Actions(
    val allow: () -> Unit = {},
    val pickMedia: () -> Unit = {},
    /** Lets the person change which photos Filex sees. */
    val morePhotos: () -> Unit = {},
    val closeGallery: () -> Unit = {},
    val addShots: (List<Uri>) -> Unit = {},
    val thumbs: Thumbs = object : Thumbs {},
    val paste: () -> Unit = {},
    /** Puts what a text file says on the clipboard, unless that's too much. */
    val copyText: (Received) -> Boolean = { true },
    val pickFiles: () -> Unit = {},
    val pickFolder: () -> Unit = {},
    /** Moves what just arrived to a folder that the person picks next. */
    val move: () -> Unit = {},
    /** Saves the same kind of thing there from now on. */
    val alwaysThere: () -> Unit = {},
    val pickPlace: (Kind) -> Unit = {},
    /** The person's own folders, that others can pick from, and who those others are. */
    val addOwn: () -> Unit = {},
    val renameOwn: (String, String) -> Unit = { _, _ -> },
    val setOwnTwice: (String, Twice) -> Unit = { _, _ -> },
    val removeOwn: (String) -> Unit = {},
    val setMayPick: (String, Boolean) -> Unit = { _, _ -> },
    /** Sends some of the files to a folder on the computer, and goes on once that's done, or back to it. */
    val putIn: (List<OutFile>, String) -> Unit = { _, _ -> },
    val settle: (Boolean) -> Unit = {},
    /** Gives a device another name, or this one when there's no device. */
    val call: (String?, String) -> Unit = { _, _ -> },
    val get: GetActions = GetActions(),
    /** Shows a code that leads to a page with the chosen files, on the other network if it says so. */
    val hand: (Boolean) -> Unit = {},
    val unhand: () -> Unit = {},
    val setFront: (Front) -> Unit = {},
    val watch: WatchActions = WatchActions(),
    val setInto: (String) -> Unit = {},
    val forget: (String) -> Unit = {},
    val resetPlace: (Kind) -> Unit = {},
    val clearFiles: () -> Unit = {},
    /** Shows the files on both phones, ready to swipe, without a bump. */
    val arm: () -> Unit = {},
    /** The same for a computer or someone far away, by their number. */
    val armPc: (Int) -> Unit = {},
    /** Asks several phones nearby to come, or goes back to one at a time. */
    val gather: () -> Unit = {},
    val disperse: () -> Unit = {},
    /** Leaves one of them out or not, or sends it the files once the others have them. */
    val tap: (String) -> Unit = {},
    val shareAgain: () -> Unit = {},
    val setBackground: (Boolean) -> Unit = {},
    /** Says yes or no to files from far away. */
    val answer: (Boolean) -> Unit = {},
    /** Takes back what's waiting for someone, by their number. */
    val takeBack: (Int) -> Unit = {},
    val again: (Int) -> Unit = {},
    val setFar: (String, Boolean) -> Unit = { _, _ -> },
    val setFarMobile: (Boolean) -> Unit = {},
    val setFarAlways: (Boolean) -> Unit = {},
    val setNoAsk: (String, Boolean) -> Unit = { _, _ -> },
    val setStraight: (String, Boolean) -> Unit = { _, _ -> },
    val setTakesClips: (Boolean) -> Unit = {},
    val setSendsClips: (Boolean) -> Unit = {},
    val addClipTile: () -> Unit = {},
    val pairPc: () -> Unit = {},
    val stopPairingPc: () -> Unit = {},
    /** Pairs with someone far away. */
    val meet: () -> Unit = {},
    val enter: (String) -> Boolean = { true },
    val stopMeeting: () -> Unit = {},
    val copy: (String) -> Unit = {},
    val forgetPcs: () -> Unit = {},
    val disarm: () -> Unit = {},
    /** How far the middle of the pile is below the top of the screen, in dp. */
    val drag: (Float) -> Unit = {},
    val send: () -> Unit = {},
    val cancel: () -> Unit = {},
    val finish: () -> Unit = {},
    val answerCode: (Boolean) -> Unit = {},
    val pairNew: () -> Unit = {},
    val forgetAll: () -> Unit = {},
    val setThreshold: (Float) -> Unit = {},
    val setLook: (Look) -> Unit = {},
    val addTile: () -> Unit = {},
    val open: (Received) -> Unit = {},
    /** These two give what to say when that isn't possible. */
    val openRecent: (Kept) -> String? = { null },
    val showRecent: (Kept) -> String? = { null },
    val clearRecent: () -> Unit = {},
    /** Gets the newer version, or installs it. */
    val update: () -> Unit = {},
    val readNews: () -> Unit = {},
    /** Whether a download for every device is for updating them, or just a file. */
    val passOn: (Boolean) -> Unit = {},
    val setTwice: (Kind, Twice) -> Unit = { _, _ -> },
    /** Connects one device with others that this one is paired with, or stops that, and answers when another device asks. */
    val copyTo: (String, List<String>) -> Unit = { _, _ -> },
    val stopCopying: () -> Unit = {},
    val answerHello: (Boolean) -> Unit = {},
    val queue: QueueActions = QueueActions(),
    val feel: Feel = object : Feel {},
)

@Composable
fun FilexScreen(s: UiState, act: Actions, peerDrag: () -> Float = { 1000f }) {
    val dark = when (s.look.mode) {
        Mode.AUTO -> isSystemInDarkTheme()
        Mode.LIGHT -> false
        Mode.DARK -> true
    }
    val tone = if (dark) Dark else Light
    val scheme = if (dark) {
        darkColorScheme(primary = tone.ink, onPrimary = tone.back, surface = tone.back, onSurface = tone.ink)
    } else {
        lightColorScheme(primary = tone.ink, onPrimary = tone.back, surface = tone.back, onSurface = tone.ink)
    }
    val busy = s.scene == Scene.SENDING || s.scene == Scene.GETTING || s.scene == Scene.SHARING || s.scene == Scene.GATHERING || s.scene == Scene.PEER_ARMED
    val clock = rememberClock(busy, s, LocalWindowInfo.current.isWindowFocused)
    MaterialTheme(scheme) {
        CompositionLocalProvider(LocalTone provides tone, LocalClock provides clock, LocalGlassy provides s.look.glass, LocalLight provides s.look.colors, LocalBack provides { on, go -> BackHandler(on, go) }) {
            Box(Modifier.fillMaxSize().stirs(clock)) { Stage(s, act, peerDrag) }
        }
    }
}

@Composable
private fun Stage(s: UiState, act: Actions, peerDrag: () -> Float) {
    val tone = LocalTone.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val scene = s.scene
    var settings by rememberSaveable { mutableStateOf(false) }
    var recent by rememberSaveable { mutableStateOf(false) }
    var queue by rememberSaveable { mutableStateOf(false) }
    var getting by rememberSaveable { mutableStateOf(false) }
    // Everyone below each other, and the person whose devices have the circles.
    var everyone by rememberSaveable { mutableStateOf(false) }
    var inside by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(s.choosing) { if (!s.choosing) { everyone = false; inside = null } }
    val aim: (Target) -> Unit = { t ->
        when {
            t.person -> inside = t.peer
            t.id == Target.MORE -> everyone = true
            t.id == Target.SEVERAL -> act.gather()
            t.id == Target.CODE -> act.hand(false)
            t.id == Engine.PHONE -> act.arm()
            else -> act.armPc(t.id)
        }
    }
    val moving = scene == Scene.SENDING || scene == Scene.GETTING
    // Someone wants to choose another folder, and can still leave it as it is.
    var changing by rememberSaveable { mutableStateOf(false) }
    var stopping by rememberSaveable { mutableStateOf(false) }
    // Once it has really stopped, there's nothing to say about that.
    var stopped by remember { mutableStateOf(false) }
    LaunchedEffect(scene) {
        if (!moving) stopping = false
        if (stopped && !moving) {
            stopped = false
            if (scene == Scene.TROUBLE || scene == Scene.GOT) act.finish()
        }
    }
    val back: (() -> Unit)? = when (scene) {
        Scene.CHOSEN -> ({ if (inside != null) inside = null else act.clearFiles() })
        Scene.SEARCHING -> if (s.choosing) act.clearFiles else null
        Scene.ARMED -> ({ if (s.picks) { changing = false; act.settle(false) } else act.disarm() })
        Scene.SENDING, Scene.GETTING -> ({ stopping = true })
        Scene.SENT, Scene.GOT, Scene.TROUBLE -> act.finish.takeIf { s.moving == null }
        Scene.GATHERING, Scene.SHARED -> act.disperse
        Scene.MEET -> act.stopMeeting
        Scene.PAIR_PC -> act.stopPairingPc
        else -> null
    }
    LaunchedEffect(moving) { if (!moving) queue = false }
    val theirs = scene == Scene.PEER_ARMED || scene == Scene.ASKED || scene == Scene.GETTING || scene == Scene.GOT
    // The sender's colours flow into the phone that receives.
    val colors = if (theirs && s.peerGlow.size == 4) s.peerGlow.map { Color(it) } else s.look.colors
    val corner = LocalView.current.rootWindowInsets
        ?.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat() ?: 0f
    // The light moves on a bit whenever something else is on the screen.
    val drift = animateFloatAsState(scene.ordinal * 0.31f, spring(1f, 6f), label = "drift")

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val tall = maxHeight
        val high = constraints.maxHeight.toFloat()
        val fit = (maxHeight.value / 880f).coerceIn(0.6f, 1.1f)
        val targets = if (s.choosing) circles(s.targets, s.front, inside, several = true).shown else emptyList()
        // Lower down while there are names above it.
        val stops = s.stops
        val above = if (scene == Scene.GATHERING || scene == Scene.SHARING) s.friends.size else if (s.choosing) targets.size else if (scene == Scene.SENDING && stops.isNotEmpty()) stops.size else -1
        val rest = high * when {
            above < 0 -> 0.385f
            above <= 4 -> 0.47f
            above <= 8 -> 0.5f
            else -> 0.54f
        }
        val off = with(density) { -(CardHeight.toPx() * 0.72f * fit) }
        val y = remember { Animatable(rest) }
        val scale = remember { Animatable(0f) }
        var ringing by remember { mutableStateOf(0) }
        // What's left between the top line and the words, in dp.
        var room by remember { mutableFloatStateOf(1000f) }

        // Files that arrive come in from the top, so there the folders are below them.
        val into = if (scene == Scene.GETTING) 0.25f else rest / high
        LaunchedEffect(scene, s.cards.isEmpty(), rest, stops.isEmpty()) {
            val bouncy = spring<Float>(0.62f, 260f)
            when (scene) {
                Scene.ARMED -> {
                    if (scale.value < 0.1f) y.snapTo(rest)
                    // Let the glow get going first.
                    if (s.bumps > ringing) delay(280)
                    ringing = s.bumps
                    launch { scale.animateTo(fit, bouncy) }
                    y.animateTo(rest, bouncy)
                }
                Scene.PEER_ARMED -> {
                    scale.snapTo(fit)
                    y.snapTo(off)
                    // The phones are top to top, so what goes above their screen comes in under ours.
                    snapshotFlow { peerDrag() }.collect { y.snapTo(with(density) { (-it).dp.toPx() }.coerceIn(off, rest)) }
                }
                Scene.ASKED, Scene.GETTING -> {
                    if (scale.value < 0.1f || y.value < off) {
                        scale.snapTo(fit)
                        y.snapTo(off)
                    }
                    val split = scene == Scene.GETTING && stops.isNotEmpty()
                    launch { scale.animateTo(if (split) fit * 0.5f else fit, bouncy) }
                    y.animateTo(if (split) high * into else rest, spring(0.6f, 200f))
                }
                Scene.GOT -> {
                    launch { scale.animateTo(fit * 0.8f, bouncy) }
                    y.animateTo(high * 0.31f, bouncy)
                }
                Scene.GATHERING -> {
                    if (y.value < 0f) y.snapTo(rest)
                    launch { scale.animateTo(fit * 0.72f, bouncy) }
                    y.animateTo(rest, bouncy)
                }
                // It stays, because everyone's stream comes out of it.
                Scene.SHARING -> {
                    if (y.value < 0f) y.snapTo(rest)
                    launch { scale.animateTo(fit * 0.5f, bouncy) }
                    y.animateTo(rest, bouncy)
                }
                Scene.SENDING -> if (stops.isNotEmpty()) {
                    // It stays here too, and splits up into the folders.
                    if (y.value < 0f) y.snapTo(rest)
                    launch { scale.animateTo(fit * 0.5f, bouncy) }
                    y.animateTo(rest, bouncy)
                } else if (y.value > off) y.animateTo(off, tween(260, easing = CubicBezierEasing(0.5f, 0f, 0.9f, 0.6f)))
                Scene.SENT, Scene.SHARED, Scene.CODE, Scene.PERMISSION, Scene.PAIR_PC, Scene.MEET -> scale.animateTo(0f, tween(150))
                else -> if (s.cards.isEmpty()) {
                    scale.animateTo(0f, tween(150))
                } else {
                    if (y.value < 0f) {
                        // Comes back after something went wrong.
                        scale.snapTo(0.2f)
                        y.snapTo(rest)
                    }
                    launch { scale.animateTo(fit * 0.7f, bouncy) }
                    y.animateTo(rest, bouncy)
                }
            }
        }

        // The other phone follows the swipe while it happens.
        val ready = scene == Scene.ARMED || scene == Scene.GATHERING && s.chosen.isNotEmpty()
        LaunchedEffect(ready) {
            // The pile doesn't leave the screen when it's for several, but it still comes in on theirs.
            if (ready) snapshotFlow { y.value }.collect { act.drag(if (scene == Scene.ARMED) it / density.density else 181f - 240f * (rest - it) / (high * 0.17f)) }
        }

        val launchFiles: (Float) -> Unit = { speed ->
            scope.launch {
                act.feel.launch()
                if (scene == Scene.GATHERING || s.going.offered.isNotEmpty()) y.animateTo(rest - high * 0.2f, tween(130)) else y.animateTo(off, spring(1f, 420f, 4f), speed.coerceAtMost(-600f))
                act.send()
            }
        }
        var step by remember { mutableFloatStateOf(0f) }
        var past by remember { mutableStateOf(false) }
        val enough = high * 0.17f
        val drag = rememberDraggableState { dy ->
            val pull = if (dy > 0 && y.value >= rest) dy * 0.25f else dy
            val to = y.value + pull
            scope.launch { y.snapTo(to) }
            val up = rest - to
            if (kotlin.math.abs(up - step) > high * 0.022f) {
                step = up
                act.feel.tick((up / enough).coerceIn(0f, 1f))
            }
            if (up > enough != past) {
                past = up > enough
                if (past) act.feel.edge()
            }
        }
        Room(
            colors, Modifier.fillMaxSize().draggable(
                drag, Orientation.Vertical, enabled = ready,
                onDragStarted = { step = 0f; past = false },
                onDragStopped = { speed ->
                    if (rest - y.value > enough || speed < -high * 1.1f) {
                        launchFiles(speed)
                    } else {
                        y.animateTo(rest, spring(0.5f, 300f), speed)
                    }
                },
            ),
            thrifty = rememberThrifty(), drift = { drift.value }, mirrors = rememberMirrors(scene, s.bumps, s.share, act.feel), under = {
                Glow(
                    scene, s.bumps, s.share, colors, s.look.thickness, corner, tone.dark,
                    Modifier.fillMaxSize(),
                    pulses = LocalGlassy.current,
                    lift = {
                        when (scene) {
                            Scene.ARMED, Scene.GATHERING -> ((rest - y.value) / (rest - off)).coerceIn(0f, 1f)
                            else -> 0f
                        }
                    },
                )
                if (scene == Scene.SENDING && stops.isEmpty() || scene == Scene.GETTING) {
                    Stream(scene == Scene.SENDING, colors, Modifier.fillMaxWidth().height(tall * if (stops.isEmpty()) 0.56f else 0.25f))
                }
                // Nobody nearby and no computer, so this phone keeps looking.
                val alone = s.phoneName == null && s.computers.isEmpty()
                // Smaller, and further up, when there's a lot to say below it.
                val small by animateFloatAsState(if (scene == Scene.MEET) minOf(fit, (room - 40f) / 330f) else fit, spring(0.8f, 260f), label = "small")
                val higher by animateFloatAsState(if (scene == Scene.MEET) minOf(0f, 90f + room / 2 - tall.value * 0.385f) else 0f, spring(0.8f, 260f), label = "higher")
                val art = Modifier.align(Alignment.TopCenter).offset(y = tall * 0.385f - 165.dp).size(300.dp, 330.dp)
                when {
                    scene == Scene.SENT -> Tick(colors, art)
                    scene == Scene.SHARED && s.friends.none { it.progress != null && !it.done } -> Tick(colors, art.offset(y = 44.dp))
                    s.cards.isEmpty() && scene in listOf(Scene.SEARCHING, Scene.IDLE, Scene.PERMISSION, Scene.PEER_ARMED, Scene.PAIR_PC, Scene.MEET) ->
                        if (small > 0.25f) Hero(scene == Scene.IDLE && !alone || scene == Scene.PEER_ARMED, if (scene == Scene.PAIR_PC || scene == Scene.IDLE && s.phoneName == null && !alone) Duo.COMPUTER else Duo.PHONES, colors, art.graphicsLayer { scaleX = small; scaleY = small; translationY = higher * density.density })
                }
                if (scene == Scene.GATHERING || scene == Scene.SHARING || scene == Scene.SHARED) Friends(s.friends, colors, act.feel, scene == Scene.GATHERING, rest / high, act.tap)
                IntoFolders(scene == Scene.SENDING || scene == Scene.GETTING, stops, colors, into, if (scene == Scene.SENDING) 0.185f else 0.49f)
                if (s.choosing) Targets(targets, colors, act.feel, aim)
                if (s.cards.isNotEmpty() && scene != Scene.SENT && scene != Scene.SHARED && scene != Scene.CODE && scene != Scene.PAIR_PC && scene != Scene.MEET) key(s.cardsKey) {
                    Stack(s.cards, s.stats, colors, { y.value }, { scale.value }, act.feel)
                }
            },
        ) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    if (back != null) Corner("Back", act.feel, back)
                    Text(
                        linkLine(s), Modifier.weight(1f), color = tone.ink, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        lineHeight = 18.sp, fontWeight = FontWeight.Medium,
                    )
                    if (s.recent.isNotEmpty() && s.files.isEmpty() && (scene == Scene.IDLE || scene == Scene.SEARCHING)) Corner("Recent", act.feel) { recent = true }
                    if (s.allowed) Corner("Settings", act.feel) { settings = true }
                }
                Spacer(Modifier.weight(1f).onSizeChanged { room = it.height / density.density })
                Words(s, scene)
                if (scene == Scene.GOT) Arrived(s, act)
                if (scene == Scene.IDLE || scene == Scene.SEARCHING && s.queue.isNotEmpty() || scene == Scene.CHOSEN) Waiting(s, act)
                Spacer(Modifier.height(22.dp))
                Controls(s, scene, act, { changing = true; act.settle(false) }, { queue = true }, { if (s.gets.size == 1) act.get.open(s.gets[0].first) else getting = true }) { launchFiles(-high) }
                Spacer(Modifier.height(14.dp))
            }
        }
    }
    BackHandler(back != null) { back?.invoke() }
    val over = Modifier.safeDrawingPadding()
    fun slideIn() = slideInVertically { it / 4 } + fadeIn()
    fun slideOut() = slideOutVertically { it / 4 } + fadeOut()
    BackHandler(everyone) { everyone = false }
    AnimatedVisibility(everyone && s.choosing, enter = slideIn(), exit = slideOut()) {
        Everyone(s.targets, s.front, act.feel, over, { everyone = false; act.gather() }, { everyone = false; act.hand(false) }, { everyone = false }) { id -> everyone = false; if (id == Engine.PHONE) act.arm() else act.armPc(id) }
    }
    // The device is picked first, unless there's only one.
    LaunchedEffect(s.browse != null) { if (s.browse != null) getting = false }
    val looks = s.browse != null || getting && s.gets.isNotEmpty()
    BackHandler(looks) { if (s.browse == null) getting = false else act.get.back() }
    AnimatedVisibility(looks && scene != Scene.CODE && scene != Scene.ASKED, enter = slideIn(), exit = slideOut()) { GetSheet(s.browse, s.gets, act.feel, act.get, over) { getting = false; act.get.close() } }
    val hand = remember { mutableStateOf(s.hand) }.also { if (s.hand != null) it.value = s.hand }.value
    BackHandler(s.hand != null, act.unhand)
    AnimatedVisibility(s.hand != null, enter = slideIn(), exit = slideOut()) {
        val view = LocalView.current
        DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
        hand?.let { CodeSheet(it, null, act.feel, over, { act.hand(hand.url != null) }, act.unhand) }
    }
    if (settings) Settings(s, act) { settings = false }
    if (s.asksFolder) Where(s, act) { if (changing) act.settle(true) else act.disarm() }
    AnimatedVisibility(stopping && moving, enter = slideIn(), exit = slideOut()) {
        Stopping(scene == Scene.SENDING, act.feel, over, { stopping = false }) { stopping = false; stopped = true; act.cancel() }
    }
    val queues = queue && moving || s.next != null
    BackHandler(queues) { if (s.next != null) act.queue.clear() else queue = false }
    AnimatedVisibility(queues, enter = slideInVertically { it / 4 } + fadeIn(), exit = slideOutVertically { it / 4 } + fadeOut()) {
        QueueSheet(s.queue, s.next, s.nextGoing, s.targets, { s.near(it) != null }, act.feel, act.queue, Modifier.safeDrawingPadding(), { queue = false }) {
            Kinds(s, act, main = true)
        }
    }
    val gallery = remember(s.gallery) { s.gallery ?: Gallery(null) }
    // Someone may be waiting for an answer.
    AnimatedVisibility(
        s.gallery != null && scene != Scene.ASKED && scene != Scene.CODE,
        enter = slideInVertically { it / 4 } + fadeIn(), exit = slideOutVertically { it / 4 } + fadeOut(),
    ) { GallerySheet(gallery, act.thumbs, act.feel, act.morePhotos, act.closeGallery, act.addShots) }
    if (s.forAll != null) {
        BackHandler { act.passOn(false) }
        ForAll(act.feel, Modifier.safeDrawingPadding(), act.passOn)
    }
    val hello = remember(s.hello != null) { s.hello }
    // Not on top of anything that's going on.
    AnimatedVisibility(s.hello != null && (scene == Scene.IDLE || scene == Scene.SEARCHING || scene == Scene.CHOSEN), enter = slideInVertically { it / 4 } + fadeIn(), exit = slideOutVertically { it / 4 } + fadeOut()) {
        (s.hello ?: hello)?.let { HelloSheet(it, act.feel, Modifier.safeDrawingPadding(), act.answerHello) }
    }
    val news = remember { s.news }
    val shown = s.news.isNotEmpty() && s.home
    BackHandler(shown, act.readNews)
    AnimatedVisibility(shown, enter = fadeIn(), exit = fadeOut()) { NewsSheet(news, "0.6", act.feel, Modifier.safeDrawingPadding(), act.readNews) }
    if (recent) Recents(s, act) { recent = false }
}

/** Who is connected. While choosing, the names above the files say so already. */
private fun linkLine(s: UiState): String {
    if (s.choosing) return "Filex"
    val phone = (s.link as? LinkState.Ready)?.let { it.name + if (it.fast) "" else if (it.joining) " (connecting Wi-Fi)" else " (Bluetooth, slow)" }
    return (listOfNotNull(phone) + s.computers.map { it.name } + s.away.filter { it.link is LinkState.Ready }.map { it.name }).filter(String::isNotEmpty).list().ifEmpty { "Filex" }
}

@Composable
private fun Words(s: UiState, scene: Scene) {
    val tone = LocalTone.current
    if (scene == Scene.SENDING || scene == Scene.GETTING || scene == Scene.SHARING) {
        val share by animateFloatAsState(s.share, tween(350, easing = LinearEasing), label = "share")
        Text(
            "${(share * 100).toInt()}%", color = tone.ink, fontSize = 92.sp, lineHeight = 92.sp, fontWeight = FontWeight.Bold,
            style = TextStyle(fontFeatureSettings = "tnum", letterSpacing = (-4).sp),
        )
        Text(s.words().second, color = tone.ink, fontSize = 17.sp, lineHeight = 25.sp, textAlign = TextAlign.Center)
        return
    }
    AnimatedContent(
        s.words(), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        transitionSpec = {
            (slideInVertically(spring(0.75f, 300f)) { it / 3 } + fadeIn(tween(220)) + scaleIn(initialScale = 0.96f)) togetherWith
                (slideOutVertically(tween(160)) { -it / 5 } + fadeOut(tween(120)))
        },
        contentAlignment = Alignment.BottomCenter, label = "words",
    ) { (title, detail) ->
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                title, color = tone.ink, fontSize = if (scene == Scene.CODE) 72.sp else 34.sp,
                lineHeight = if (scene == Scene.CODE) 76.sp else 39.sp, fontWeight = FontWeight.Bold,
                letterSpacing = (-1).sp, textAlign = TextAlign.Center,
            )
            Text(
                detail, Modifier.padding(top = 10.dp), color = tone.soft, fontSize = 17.sp, lineHeight = 24.sp,
                textAlign = TextAlign.Center,
            )
            s.notice?.let {
                Text(
                    it, Modifier.padding(top = 10.dp), color = tone.ink, fontSize = 15.sp, lineHeight = 21.sp,
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun Arrived(s: UiState, act: Actions) {
    val tone = LocalTone.current
    var shown by remember { mutableStateOf<Any?>(null) }
    val rows = remember(s.received) { s.received.groupBy { if (it.dir.isEmpty()) it else top(it.dir) } }
    @Composable
    fun line(text: String, action: String, inside: Boolean = false, copies: Received? = null, onClick: () -> Unit) = Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = action) { act.feel.press(); onClick() }
            .padding(start = if (inside) 34.dp else 18.dp, end = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f).padding(vertical = 14.dp), color = tone.ink, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        if (copies != null) CopyText(act.feel, 16.sp) { act.copyText(copies) }
        Text(action, Modifier.padding(start = 14.dp), color = tone.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
    Column(
        Modifier.padding(top = 18.dp).fillMaxWidth().heightIn(max = 168.dp).surface(22.dp, tone.card).verticalScroll(rememberScrollState()).padding(vertical = 4.dp),
    ) {
        rows.entries.take(100).forEach { (key, inside) ->
            if (key is Received) {
                line(key.name, if (key.isApp) "Install" else "Open", copies = key.takeIf { it.isText }) { act.open(key) }
            } else {
                line("$key, ${files(inside.size)}", if (shown == key) "Hide" else "Show") { shown = if (shown == key) null else key }
                if (shown == key) inside.take(100).forEach { f -> line(f.name, if (f.isApp) "Install" else "Open", inside = true, copies = f.takeIf { it.isText }) { act.open(f) } }
            }
        }
    }
}

/** What will go to someone far away as soon as it can. */
@Composable
private fun Waiting(s: UiState, act: Actions) {
    val tone = LocalTone.current
    val rows = s.people.filter { it.waiting > 0 }
    if (s.queue.isNotEmpty()) Column(Modifier.padding(top = 18.dp).heightIn(max = 150.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
        QueueRows(s.queue, { s.near(it) != null }, moving = false, act.feel, act.queue)
    }
    if (rows.isEmpty()) return
    Column(
        Modifier.padding(top = 18.dp).fillMaxWidth().heightIn(max = 150.dp).surface(22.dp, tone.card).verticalScroll(rememberScrollState()).padding(vertical = 4.dp),
    ) {
        for (p in rows) Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                Text("${files(p.waiting)} for ${p.name}", color = tone.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(p.waitingWords(s.standing(p)), color = tone.soft, fontSize = 14.sp)
            }
            if (p.stuck != null) Quiet("Try again", act.feel) { act.again(p.id) }
            Quiet("Cancel", act.feel) { act.takeBack(p.id) }
        }
    }
}

@Composable
private fun Controls(s: UiState, scene: Scene, act: Actions, change: () -> Unit, queue: () -> Unit, gets: () -> Unit, launchFiles: () -> Unit) {
    val feel = act.feel
    // Goes back to how it was once something has been added.
    var adding by rememberSaveable(s.files.size) { mutableStateOf(false) }
    BackHandler(adding && s.choosing) { adding = false }
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
        Newer(s.update.takeIf { s.home }, s.look.colors, feel, act.update)
        when (scene) {
            Scene.PERMISSION -> Big("Allow", feel, onClick = act.allow)
            Scene.CODE -> {
                val waiting = s.code?.waiting == true
                if (!waiting) Big("Yes, it's the same", feel) { act.answerCode(true) }
                Big(if (waiting) "Cancel" else "No", feel, main = false) { act.answerCode(false) }
            }
            Scene.ARMED -> {
                if (s.picks) Quiet("Goes to ${s.going.words(s.files)}", feel, change)
                SwipeHint(feel, launchFiles)
            }
            Scene.MEET -> s.meet?.let { MeetPanel(it, s.tor, s.trouble, feel, act.copy, act.enter, act.meet, act.stopMeeting) }
            Scene.PAIR_PC -> Big("Cancel", feel, main = false, onClick = act.stopPairingPc)
            Scene.PEER_ARMED -> Spacer(Modifier.height(58.dp))
            Scene.ASKED -> {
                Big("Accept", feel) { act.answer(true) }
                Big("No thanks", feel, main = false) { act.answer(false) }
            }
            Scene.GATHERING -> {
                if (s.chosen.isNotEmpty()) SwipeHint(feel, launchFiles)
                Quiet("Not now", feel, act.disperse)
            }
            Scene.SHARED -> {
                if (s.friends.any { it.progress != null && it.open }) Big("Try again", feel, onClick = act.shareAgain)
                Big("Done", feel, main = s.friends.none { it.progress != null && it.open }, onClick = act.disperse)
            }
            Scene.SENDING, Scene.GETTING, Scene.SHARING -> {
                if (scene != Scene.SHARING) QueueButton(s.queue, feel, queue)
                Big("Cancel", feel, main = false, onClick = act.cancel)
            }
            Scene.GOT -> if (s.moving != null) Spacer(Modifier.height(58.dp)) else {
                val m = s.moved
                if (m == null) {
                    if (s.received.isNotEmpty()) Big("Move to another folder", feel, main = false, onClick = act.move)
                } else if (m.kind != null && !m.always) {
                    Big("Always save ${m.kind.noun} there", feel, main = false, onClick = act.alwaysThere)
                }
                Big("Done", feel, onClick = act.finish)
            }
            Scene.SENT -> Big("Done", feel, onClick = act.finish)
            Scene.TROUBLE if s.retry != null -> {
                Big("Try again", feel) { act.again(s.retry!!.id) }
                Big("Not now", feel, main = false, onClick = act.finish)
            }
            else -> AnimatedContent(s.files.isEmpty() || adding, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) }, label = "add") { kinds ->
                if (kinds) Kinds(s, act, main = s.files.isEmpty(), gets.takeIf { s.files.isEmpty() && s.gets.isNotEmpty() })
                else Big("Add more", feel, main = false) { adding = true }
            }
        }
    }
}

/** What there is to choose from. */
@Composable
private fun Kinds(s: UiState, act: Actions, main: Boolean, gets: (() -> Unit)? = null) = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) { Big("Photos", act.feel, main = main, onClick = act.pickMedia) }
        Box(Modifier.weight(1f)) { Big("Files", act.feel, main = false, onClick = act.pickFiles) }
        Box(Modifier.weight(1f)) { Big("Folder", act.feel, main = false, onClick = act.pickFolder) }
    }
    if (s.pastes || gets != null) Row {
        if (s.pastes) Quiet("Paste", act.feel, act.paste)
        if (gets != null) Quiet("Get files", act.feel, gets)
    }
}

@Composable
private fun SwipeHint(feel: Feel, launchFiles: () -> Unit) {
    val tone = LocalTone.current
    val t by rememberLoop(1_500)
    Column(
        Modifier.clip(RoundedCornerShape(24.dp)).clickable(role = Role.Button) { feel.press(); launchFiles() }
            .padding(horizontal = 26.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(Modifier.size(44.dp, 54.dp)) {
            for (i in 0..2) {
                val p = (t + i / 3f) % 1f
                val top = size.height * (0.75f - 0.72f * p)
                val ink = tone.ink.copy(alpha = kotlin.math.sin(p * Math.PI).toFloat())
                val w = 13.dp.toPx()
                val tip = Offset(center.x, top)
                drawLine(ink, tip, tip + Offset(-w, w * 0.75f), 4.dp.toPx(), StrokeCap.Round)
                drawLine(ink, tip, tip + Offset(w, w * 0.75f), 4.dp.toPx(), StrokeCap.Round)
            }
        }
        Text("Swipe up to send", Modifier.padding(top = 4.dp), color = tone.ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    }
}

package app.filex.desktop

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerButton
import app.filex.IntoUsually
import app.filex.Watching
import app.filex.WatchPage
import app.filex.WatchList
import app.filex.WatchActions
import app.filex.Stopping
import app.filex.WaysBack
import app.filex.OnBack
import app.filex.LocalBack
import app.filex.Forget
import app.filex.NameAndOwner
import app.filex.DeviceList
import app.filex.howMany
import app.filex.FrontSettings
import app.filex.SharedFolders
import app.filex.circles
import app.filex.CodeSheet
import app.filex.GetSheet
import app.filex.Everyone
import app.filex.Target
import app.filex.Front
import app.filex.GetActions
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.short
import app.filex.Page
import app.filex.Pages
import app.filex.Rows
import app.filex.Goto
import app.filex.Note
import app.filex.Toggle
import app.filex.Named
import app.filex.FarPerson
import app.filex.Person
import androidx.compose.foundation.layout.PaddingValues
import app.filex.Big
import app.filex.surface
import app.filex.stirs
import app.filex.rememberClock
import app.filex.Room
import app.filex.LocalLight
import app.filex.LocalGlassy
import app.filex.LocalClock
import app.filex.Cover
import app.filex.AlreadyThere
import app.filex.Corner
import app.filex.rememberMirrors
import app.filex.CopyText
import app.filex.CardHeight
import app.filex.Choice
import app.filex.Dark
import app.filex.Duo
import app.filex.Feel
import app.filex.Glow
import app.filex.Heading
import app.filex.Hero
import app.filex.Light
import app.filex.LocalTone
import app.filex.Look
import app.filex.LookSettings
import app.filex.MeetPanel
import app.filex.Pills
import app.filex.FolderChoice
import app.filex.IntoFolders
import app.filex.CopyConnections
import app.filex.ForAll
import app.filex.HelloSheet
import app.filex.NameField
import app.filex.Newer
import app.filex.NewsSheet
import app.filex.USUAL
import app.filex.Mode
import app.filex.QueueActions
import app.filex.QueueButton
import app.filex.QueueRows
import app.filex.QueueSheet
import app.filex.Quiet
import app.filex.RecentList
import app.filex.Scene
import app.filex.Stack
import app.filex.Stream
import app.filex.Targets
import app.filex.Tick
import app.filex.core.Kept
import app.filex.core.OutFile
import app.filex.core.LinkState
import app.filex.core.Spot
import app.filex.core.Twice
import app.filex.files
import app.filex.list
import app.filex.words
import java.io.File
import kotlinx.coroutines.launch

class DeskActions(
    val choose: () -> Unit = {},
    val chooseFolder: () -> Unit = {},
    val clear: () -> Unit = {},
    /** How far the middle of the pile is above the bottom of the window, in dp. */
    val drag: (Float) -> Unit = {},
    val send: () -> Unit = {},
    val cancel: () -> Unit = {},
    val finish: () -> Unit = {},
    val answerCode: (Boolean) -> Unit = {},
    val tryAddress: (String) -> Boolean = { true },
    val pairNew: () -> Unit = {},
    val pairPc: () -> Unit = {},
    val stopPairing: () -> Unit = {},
    /** Whether files from a device are saved without asking. */
    val setNoAsk: (String, Boolean) -> Unit = { _, _ -> },
    val setStraight: (String, Boolean) -> Unit = { _, _ -> },
    /** Pairs with someone far away. */
    val meet: () -> Unit = {},
    val enter: (String) -> Boolean = { true },
    val stopMeeting: () -> Unit = {},
    val copy: (String) -> Unit = {},
    /** Picks who the files are for, or nobody yet. */
    val aim: (Int?) -> Unit = {},
    val answer: (Boolean) -> Unit = {},
    val takeBack: (Int) -> Unit = {},
    val again: (Int) -> Unit = {},
    val keepGoing: () -> Unit = {},
    val paste: () -> Unit = {},
    /** Puts what a text file says on the clipboard, unless that's too much. */
    val copyText: (File) -> Boolean = { true },
    val quit: () -> Unit = {},
    val setGetsClips: (String, Boolean) -> Unit = { _, _ -> },
    val setFar: (peer: String, on: Boolean) -> Unit = { _, _ -> },
    val forgetAll: () -> Unit = {},
    val setLook: (Look) -> Unit = {},
    val pickFolder: () -> Unit = {},
    val get: GetActions = GetActions(),
    /** Shows a code that leads to a page with the chosen files, on the other network if it says so. */
    val hand: (Boolean) -> Unit = {},
    val unhand: () -> Unit = {},
    val setFront: (Front) -> Unit = {},
    val forget: (String) -> Unit = {},
    val addPlace: () -> Unit = {},
    val renamePlace: (id: String, name: String) -> Unit = { _, _ -> },
    val removePlace: (id: String) -> Unit = {},
    val setMayPick: (String, Boolean) -> Unit = { _, _ -> },
    /** Sends some of the files to a folder on the other computer, and goes on once that's done, or back to it. */
    val putIn: (List<OutFile>, String) -> Unit = { _, _ -> },
    val settle: (Boolean) -> Unit = {},
    /** Gives a device another name, or this one when there's no device. */
    val call: (String?, String) -> Unit = { _, _ -> },
    /** Moves what has arrived to a place, or to a folder that it asks for. */
    val move: (Place?) -> Unit = {},
    val setStaysOpen: (Boolean) -> Unit = {},
    val setSharesClips: (Boolean, Boolean) -> Unit = { _, _ -> },
    val setStartsWithWindows: (Boolean) -> Unit = {},
    /** Whether Filex is on the right-click menu of Windows, and who's there. */
    val setMenu: (Boolean) -> Unit = {},
    val setOnMenu: (String, Boolean) -> Unit = { _, _ -> },
    val open: (File) -> Unit = {},
    val showFolder: () -> Unit = {},
    /** These two give what to say when that isn't possible. */
    val openRecent: (Kept) -> String? = { null },
    val showRecent: (Kept) -> String? = { null },
    val clearRecent: () -> Unit = {},
    /** Gets the newer version, or installs it. */
    val update: () -> Unit = {},
    val readNews: () -> Unit = {},
    /** Whether a download for every device is for updating them, or just a file. */
    val passOn: (Boolean) -> Unit = {},
    val setTwice: (String, Twice) -> Unit = { _, _ -> },
    /** Connects one device with others that this one is paired with, or stops that, and answers when another device asks. */
    val copyTo: (String, List<String>) -> Unit = { _, _ -> },
    val stopCopying: () -> Unit = {},
    val answerHello: (Boolean) -> Unit = {},
    val queue: QueueActions = QueueActions(),
    val watch: WatchActions = WatchActions(),
    val setInto: (String) -> Unit = {},
    val setSides: (Sides) -> Unit = {},
    /** These go to that device, which doesn't have to be picked first. */
    val dropOn: (peer: String, files: List<File>) -> Unit = { _, _ -> },
    val sendFiles: (peer: String) -> Unit = {},
    val sendFolder: (peer: String) -> Unit = {},
)

/** Computers have nothing to shake. */
private val Still = object : Feel {}

/**
 * The phone lies in front of the screen, so here everything happens at the bottom edge: files from
 * the phone come up through it, and files for the phone leave through it. With another [visit], it starts at home again.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun DeskScreen(s: DeskState, act: DeskActions, over: Boolean = false, version: String = "", glass: Boolean = true, visit: Int = 0, ways: WaysBack = remember { WaysBack() }, peerDrag: () -> Float = { 1000f }) {
    val dark = when (s.look.mode) {
        Mode.AUTO -> isSystemInDarkTheme()
        Mode.LIGHT -> false
        Mode.DARK -> true
    }
    val tone = if (dark) Dark else Light
    val scheme = if (dark) darkColorScheme(primary = tone.ink, surface = tone.back) else lightColorScheme(primary = tone.ink, surface = tone.back)
    var settings by remember(visit) { mutableStateOf(false) }
    /** Where Settings opens, when that's from somewhere else than its own button. */
    var settingsAt by remember(visit) { mutableStateOf<String?>(null) }
    // Someone wants a code, but first there have to be files.
    var code by remember(visit) { mutableStateOf(false) }
    LaunchedEffect(code, s.files.isNotEmpty()) {
        if (!code) return@LaunchedEffect
        if (s.files.isEmpty()) kotlinx.coroutines.delay(5_000) else act.hand(false)
        code = false
    }
    var recent by remember(visit) { mutableStateOf(false) }
    var queue by remember(visit) { mutableStateOf(false) }
    var getting by remember(visit) { mutableStateOf(false) }
    // Everyone below each other, and the person whose devices have the circles.
    var everyone by remember(visit) { mutableStateOf(false) }
    var inside by remember(visit) { mutableStateOf<String?>(null) }
    LaunchedEffect(s.scene == Scene.CHOSEN) { if (s.scene != Scene.CHOSEN) { everyone = false; inside = null } }
    LaunchedEffect(s.browse != null) { if (s.browse != null) getting = false }
    val aim: (Target) -> Unit = { t ->
        when {
            t.person -> inside = t.peer
            t.id == Target.MORE -> everyone = true
            t.id == Target.CODE -> act.hand(false)
            else -> act.aim(t.id)
        }
    }
    val moving = s.scene == Scene.SENDING || s.scene == Scene.GETTING
    // Someone wants to choose another folder, and can still leave it as it is.
    var changing by remember(visit) { mutableStateOf(false) }
    var stopping by remember(visit) { mutableStateOf(false) }
    // Once it has really stopped, there's nothing to say about that.
    var stopped by remember { mutableStateOf(false) }
    LaunchedEffect(s.scene) {
        if (!moving) stopping = false
        if (stopped && !moving) {
            stopped = false
            if (s.scene == Scene.TROUBLE || s.scene == Scene.GOT) act.finish()
        }
    }
    val back: (() -> Unit)? = when (s.scene) {
        Scene.CHOSEN -> ({ if (inside != null) inside = null else act.clear() })
        Scene.ARMED -> ({ if (s.picks) { changing = false; act.settle(false) } else act.aim(null) })
        Scene.SENDING, Scene.GETTING -> ({ stopping = true })
        Scene.SENT, Scene.GOT, Scene.TROUBLE -> act.finish.takeIf { s.movingTo == null }
        Scene.MEET -> act.stopMeeting
        Scene.PAIR_PC -> act.stopPairing
        else -> null
    }
    LaunchedEffect(moving) { if (!moving) queue = false }
    MaterialTheme(scheme) {
        val clock = rememberClock(moving || s.scene == Scene.PEER_ARMED, s, LocalWindowInfo.current.isWindowFocused)
        CompositionLocalProvider(LocalTone provides tone, LocalClock provides clock, LocalGlassy provides (glass && s.look.glass), LocalLight provides s.look.colors, LocalBack provides { on, go -> ways.Handler(on, go) }) { Box(
            // Many mice have a button for this.
            Modifier.fillMaxSize().stirs(clock).onPointerEvent(PointerEventType.Press) { if (it.button == PointerButton.Back) ways.go() },
        ) {
            OnBack(back != null) { back?.invoke() }
            SideEffect {
                val front = settings || recent || queue || getting || everyone || stopping || s.browse != null || s.hand != null || s.asksFolder || s.next != null || s.quitting || s.hello != null || s.forAll != null || s.news.isNotEmpty()
                ways.idle = !front
                ways.settings = if (front) null else ({ settingsAt = null; settings = true })
                // Never for something that the person has to read first.
                ways.on = if (front) null else when (s.scene) {
                    Scene.IDLE -> act.choose
                    Scene.ARMED -> ({ (ways.send ?: act.send)() })
                    Scene.SENT, Scene.GOT -> act.finish
                    else -> null
                }
            }
            Place(s, act, ways, over, peerDrag, back, { changing = true; act.settle(false) }, inside, aim, { if (s.gets.size == 1) act.get.open(s.gets[0].first) else getting = true }, { recent = true }, { queue = true }, { if (s.files.isEmpty()) { code = true; act.choose() } else act.hand(false) }) { settingsAt = it; settings = true }
            fun slideIn() = slideInVertically { it / 4 } + fadeIn()
            fun slideOut() = slideOutVertically { it / 4 } + fadeOut()
            key(visit) {
                AnimatedVisibility(everyone && s.scene == Scene.CHOSEN, enter = slideIn(), exit = slideOut()) {
                    Everyone(s.targets, s.front, Still, several = null, code = { everyone = false; act.hand(false) }, close = { everyone = false }) { id -> everyone = false; act.aim(id) }
                }
                AnimatedVisibility((s.browse != null || getting && s.gets.isNotEmpty()) && s.scene != Scene.CODE && s.scene != Scene.ASKED, enter = slideIn(), exit = slideOut()) {
                    GetSheet(s.browse, s.gets, Still, act.get) { getting = false; act.get.close() }
                }
            }
            val hand = remember { mutableStateOf(s.hand) }.also { if (s.hand != null) it.value = s.hand }.value
            AnimatedVisibility(s.hand != null, enter = slideIn(), exit = slideOut()) { hand?.let { CodeSheet(it, "If Windows asks, allow Filex.", Still, other = { act.hand(it.url != null) }, close = act.unhand) } }
            // Afresh, so that nothing is still on its way out when the window opens again.
            key(visit) { AnimatedVisibility(recent && s.recent.isNotEmpty(), enter = slideInVertically { it / 4 } + fadeIn(), exit = slideOutVertically { it / 4 } + fadeOut()) {
                DeskRecent(s, act) { recent = false }
            } }
            key(visit) { AnimatedVisibility(settings, enter = slideInVertically { it / 4 } + fadeIn(), exit = slideOutVertically { it / 4 } + fadeOut()) {
                DeskSettings(s, act, version, settingsAt) { settings = false }
            } }
            AnimatedVisibility(s.asksFolder, enter = slideInVertically { it / 4 } + fadeIn(), exit = slideOutVertically { it / 4 } + fadeOut()) {
                Where(s, act) { if (changing) act.settle(true) else act.aim(null) }
            }
            key(visit) { AnimatedVisibility(queue && moving || s.next != null, enter = slideInVertically { it / 4 } + fadeIn(), exit = slideOutVertically { it / 4 } + fadeOut()) {
                QueueSheet(s.queue, s.next, s.nextGoing, s.targets, s::there, Still, act.queue, close = { queue = false }) {
                    Big("Choose files", Still, onClick = act.choose)
                    Big("Choose a folder", Still, main = false, onClick = act.chooseFolder)
                    Quiet("Paste", Still, act.paste)
                }
            } }
            AnimatedVisibility(stopping && moving && !s.quitting, enter = slideInVertically { it / 4 } + fadeIn(), exit = slideOutVertically { it / 4 } + fadeOut()) {
                Stopping(s.scene == Scene.SENDING, Still, keep = { stopping = false }) { stopping = false; stopped = true; act.cancel() }
            }
            AnimatedVisibility(s.quitting, enter = slideInVertically { it / 4 } + fadeIn(), exit = slideOutVertically { it / 4 } + fadeOut()) {
                Quitting(s, act)
            }
            val hello = remember(s.hello != null) { s.hello }
            // Not on top of anything that's going on.
            AnimatedVisibility(s.hello != null && (s.scene == Scene.IDLE || s.scene == Scene.SEARCHING || s.scene == Scene.CHOSEN), enter = slideInVertically { it / 4 } + fadeIn(), exit = slideOutVertically { it / 4 } + fadeOut()) { (s.hello ?: hello)?.let { HelloSheet(it, Still, onAnswer = act.answerHello) } }
            AnimatedVisibility(s.forAll != null, enter = slideInVertically { it / 4 } + fadeIn(), exit = slideOutVertically { it / 4 } + fadeOut()) { ForAll(Still, onAnswer = act.passOn) }
            val news = remember { s.news }
            AnimatedVisibility(s.news.isNotEmpty() && (s.scene == Scene.IDLE || s.scene == Scene.SEARCHING), enter = fadeIn(), exit = fadeOut()) { NewsSheet(news, "0.5", Still, onDone = act.readNews) }
        } }
    }
}

@Composable
private fun Place(s: DeskState, act: DeskActions, ways: WaysBack, over: Boolean, peerDrag: () -> Float, back: (() -> Unit)?, change: () -> Unit, inside: String?, aim: (Target) -> Unit, gets: () -> Unit, recent: () -> Unit, queue: () -> Unit, code: () -> Unit, settings: (page: String?) -> Unit) {
    val tone = LocalTone.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val scene = s.scene
    val glow = s.theirGlow
    val colors = if (s.theirs && glow.size == 4) glow.map { Color(it) } else s.look.colors
    // The light moves on a bit whenever something else is on the screen.
    val drift = animateFloatAsState(scene.ordinal * 0.31f, spring(1f, 6f))

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val tall = maxHeight
        val high = constraints.maxHeight.toFloat()
        val (left, right) = s.sides(maxWidth)
        val middle = Modifier.padding(start = left, end = right).fillMaxSize()
        val fit = (maxHeight.value / 880f).coerceIn(0.5f, 1.1f)
        val names = if (scene == Scene.CHOSEN) circles(s.targets, s.front, inside, several = false).shown else emptyList()
        val stops = s.stops
        // Lower down while there are names or folders above it.
        val above = maxOf(names.size, stops.size)
        val rest = high * if (above == 0) 0.37f else if (above <= 4) 0.47f else 0.5f
        val off = high + with(density) { CardHeight.toPx() * 0.72f * fit }
        val y = remember { Animatable(rest) }
        val scale = remember { Animatable(0f) }

        LaunchedEffect(scene, s.cards.isEmpty(), rest, stops.isEmpty()) {
            val bouncy = spring<Float>(0.62f, 260f)
            when (scene) {
                Scene.ARMED -> {
                    if (scale.value < 0.1f || y.value > high) y.snapTo(rest)
                    launch { scale.animateTo(fit, bouncy) }
                    y.animateTo(rest, bouncy)
                }
                Scene.PEER_ARMED -> {
                    scale.snapTo(fit)
                    y.snapTo(off)
                    // What goes above the top of the phone comes in over the bottom of this window.
                    snapshotFlow { peerDrag() }.collect { y.snapTo((high + with(density) { it.dp.toPx() }).coerceIn(rest, off)) }
                }
                Scene.GETTING, Scene.ASKED -> {
                    if (scale.value < 0.1f || y.value > off) {
                        scale.snapTo(fit)
                        y.snapTo(off)
                    }
                    launch { scale.animateTo(if (stops.isEmpty()) fit else fit * 0.5f, bouncy) }
                    y.animateTo(rest, spring(0.6f, 200f))
                }
                Scene.GOT -> {
                    launch { scale.animateTo(fit * 0.78f, bouncy) }
                    y.animateTo(high * 0.29f, bouncy)
                }
                Scene.SENDING -> if (stops.isNotEmpty()) {
                    // It stays here too, and splits up into the folders.
                    if (y.value > high) y.snapTo(rest)
                    launch { scale.animateTo(fit * 0.5f, bouncy) }
                    y.animateTo(rest, bouncy)
                } else if (y.value < off) y.animateTo(off, tween(280))
                Scene.SENT, Scene.CODE, Scene.PROBLEM, Scene.PAIR_PC, Scene.MEET -> scale.animateTo(0f, tween(150))
                else -> if (s.cards.isEmpty()) {
                    scale.animateTo(0f, tween(150))
                } else {
                    if (y.value > high) {
                        scale.snapTo(0.2f)
                        y.snapTo(rest)
                    }
                    launch { scale.animateTo(fit * 0.72f, bouncy) }
                    y.animateTo(rest, bouncy)
                }
            }
        }
        // The phone follows the pile while it's being pulled down.
        LaunchedEffect(scene == Scene.ARMED, high) {
            if (scene == Scene.ARMED) snapshotFlow { y.value }.collect { act.drag((high - it) / density.density) }
        }
        // What's left between the top line and the words, in dp.
        var room by remember { mutableStateOf(1000f) }
        val launchFiles: (Float) -> Unit = { speed ->
            scope.launch {
                if (s.going.offered.isEmpty()) y.animateTo(off, spring(1f, 380f, 4f), speed.coerceAtLeast(500f)) else y.animateTo(rest + high * 0.06f, tween(130))
                act.send()
            }
        }

        Room(colors, Modifier.fillMaxSize(), drift = { drift.value }, mirrors = rememberMirrors(scene, s.flashes, s.progress?.share ?: 0f, Still, flipped = true, heart = 0.31f, files = 0.4f), under = {
            Glow(
                if (over) Scene.ARMED else scene, s.flashes, s.progress?.share ?: 0f, colors, s.look.thickness, 0f, tone.dark,
                // Drawn for a phone that touches at the top, so turn it over.
                Modifier.fillMaxSize().graphicsLayer { scaleY = -1f },
                pulses = LocalGlassy.current,
                lift = { if (scene == Scene.ARMED) ((y.value - rest) / (off - rest)).coerceIn(0f, 1f) else 0f },
            )
            Box(middle) {
            if (scene == Scene.SENDING && stops.isEmpty() || scene == Scene.GETTING) {
                Stream(
                    scene == Scene.SENDING, colors,
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(tall * if (stops.isEmpty()) 0.75f else 0.5f).graphicsLayer { scaleY = -1f; alpha = 0.7f },
                )
            }
            IntoFolders(scene == Scene.SENDING || scene == Scene.GETTING, stops, colors, rest / high, 0.185f)
            val art = Modifier.align(Alignment.TopCenter).offset(y = tall * 0.37f - 165.dp).size(300.dp, 330.dp)
            // Smaller, and further up, when there's a lot to say below it.
            val small by animateFloatAsState(minOf(fit, (room - 24f) / 330f), spring(0.8f, 260f))
            val higher by animateFloatAsState(minOf(0f, 60f + room / 2 - tall.value * 0.37f).takeIf { small < fit - 0.01f || 60f + room - tall.value * 0.37f < 165f * fit } ?: 0f, spring(0.8f, 260f))
            when {
                scene == Scene.SENT -> Tick(colors, art)
                s.cards.isEmpty() && scene in listOf(Scene.SEARCHING, Scene.IDLE, Scene.PEER_ARMED, Scene.PAIR_PC, Scene.MEET) ->
                    if (small > 0.25f) Hero(
                        scene != Scene.SEARCHING && scene != Scene.PAIR_PC && scene != Scene.MEET, if (scene == Scene.PAIR_PC || scene == Scene.MEET) Duo.COMPUTERS else Duo.COMPUTER, colors,
                        art.graphicsLayer { scaleX = small; scaleY = small; translationY = higher * density.density },
                    )
            }
            if (names.isNotEmpty()) Targets(names, colors, Still, aim)
            if (s.cards.isNotEmpty() && scene != Scene.SENT && scene != Scene.CODE && scene != Scene.MEET) key(s.theirs) {
                Stack(s.cards, s.stats, colors, { y.value }, { scale.value }, Still, jump = high * 0.3f)
            }
            }
        }) {
            SideEffect { ways.send = { launchFiles(500f) } }
            if (left > 0.dp) DevicesSide(s, act, { ways.idle }, code, settings, Modifier.align(Alignment.CenterStart))
            if (right > 0.dp) RecentSide(s, act, recent, settings, Modifier.align(Alignment.CenterEnd))
            Box(middle) {
            Column(Modifier.align(Alignment.Center).fillMaxSize().padding(horizontal = 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    if (back != null) Corner("Back", Still, back)
                    Text(if (scene == Scene.CHOSEN || left > 0.dp || s.names.isEmpty()) "Filex" else s.names.list(), Modifier.weight(1f), color = tone.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (right == 0.dp && s.recent.isNotEmpty() && s.files.isEmpty() && (scene == Scene.IDLE || scene == Scene.SEARCHING)) Corner("Recent", Still, recent)
                    if (left == 0.dp) Corner("Settings", Still) { settings(null) }
                }
                Spacer(Modifier.weight(1f).onSizeChanged { room = it.height / density.density })
                Words(s, scene, left > 0.dp)
                if (scene == Scene.GOT) Arrived(s, act)
                Spacer(Modifier.height(22.dp))
                Controls(s, scene, act, change, gets, queue) { launchFiles(500f) }
                Spacer(Modifier.height(28.dp))
            }
            // Only while there's something to pull: anything here gets the clicks instead of what's underneath.
            if (scene == Scene.ARMED) Box(
                Modifier.padding(top = 72.dp).fillMaxWidth().height(tall * 0.62f - 72.dp).draggable(
                    rememberDraggableState { dy ->
                        val pull = if (dy < 0 && y.value <= rest) dy * 0.25f else dy
                        val to = y.value + pull
                        scope.launch { y.snapTo(to) }
                    },
                    Orientation.Vertical,
                    onDragStopped = { speed ->
                        if (y.value - rest > high * 0.17f || speed > high * 1.1f) launchFiles(speed) else y.animateTo(rest, spring(0.5f, 300f), speed)
                    },
                ),
            )
            }
        }
    }
}

@Composable
private fun Words(s: DeskState, scene: Scene, beside: Boolean) {
    val tone = LocalTone.current
    if (scene == Scene.SENDING || scene == Scene.GETTING) {
        val share by animateFloatAsState(s.progress?.share ?: 0f, tween(350, easing = LinearEasing))
        Text(
            "${(share * 100).toInt()}%", color = tone.ink, fontSize = 84.sp, lineHeight = 86.sp, fontWeight = FontWeight.Bold,
            style = TextStyle(fontFeatureSettings = "tnum", letterSpacing = (-4).sp),
        )
        Text(s.words().second, color = tone.ink, fontSize = 16.sp, lineHeight = 24.sp, textAlign = TextAlign.Center)
        return
    }
    AnimatedContent(
        s.words().let { if (beside && scene == Scene.IDLE) it.first to "Or straight onto a device." else it }, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        transitionSpec = { (slideInVertically(spring(0.75f, 300f)) { it / 3 } + fadeIn(tween(220))) togetherWith fadeOut(tween(120)) },
        contentAlignment = Alignment.BottomCenter,
    ) { (title, detail) ->
        Column(Modifier.widthIn(max = 480.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                title, color = tone.ink, fontSize = if (scene == Scene.CODE) 68.sp else 32.sp, lineHeight = if (scene == Scene.CODE) 72.sp else 37.sp,
                fontWeight = FontWeight.Bold, letterSpacing = (-1).sp, textAlign = TextAlign.Center,
            )
            Text(detail, Modifier.padding(top = 10.dp), color = tone.soft, fontSize = 16.sp, lineHeight = 23.sp, textAlign = TextAlign.Center)
            (s.notice ?: (s.link as? LinkState.Problem)?.text)?.let {
                Text(it, Modifier.padding(top = 10.dp), color = tone.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun Arrived(s: DeskState, act: DeskActions) {
    val tone = LocalTone.current
    Column(
        Modifier.padding(top = 18.dp).widthIn(max = 480.dp).fillMaxWidth().heightIn(max = 160.dp).surface(22.dp, tone.card).verticalScroll(rememberScrollState()).padding(vertical = 4.dp),
    ) {
        s.received.groupBy { it.folder ?: it.file }.forEach { (f, inside) ->
            Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Open") { act.open(f) }.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (inside[0].folder != null) "${f.name}, ${files(inside.size)}" else f.name, Modifier.weight(1f).padding(vertical = 13.dp), color = tone.ink, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                // What it says may be all that matters.
                if (inside[0].folder == null && f.extension.equals("txt", ignoreCase = true)) CopyText(Still, 15.sp) { act.copyText(f) }
                Text("Open", Modifier.padding(start = 14.dp), color = tone.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun Controls(s: DeskState, scene: Scene, act: DeskActions, change: () -> Unit, gets: () -> Unit, queue: () -> Unit, launchFiles: () -> Unit) {
    var moving by remember(s.received.size) { mutableStateOf(false) }
    val home = scene == Scene.IDLE || scene == Scene.SEARCHING
    Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
        Newer(s.update.takeIf { home }, s.look.colors, Still, act.update)
        when (scene) {
            Scene.CODE -> {
                val waiting = s.code?.waiting == true
                if (!waiting) Big("Yes, it's the same", Still) { act.answerCode(true) }
                Big(if (waiting) "Cancel" else "No", Still, main = false) { act.answerCode(false) }
            }
            Scene.ARMED -> {
                if (s.picks) Quiet("Goes to ${s.going.words(s.files)}", Still, change)
                Big("Send", Still, onClick = launchFiles)
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Quiet("Clear", Still, act.clear)
                    Quiet("Add files", Still, act.choose)
                    Quiet("Add folder", Still, act.chooseFolder)
                }
            }
            Scene.ASKED -> {
                Big("Accept", Still) { act.answer(true) }
                Big("No thanks", Still, main = false) { act.answer(false) }
            }
            Scene.MEET -> s.meet?.let { MeetPanel(it, s.tor, s.trouble, Still, act.copy, act.enter, act.meet, act.stopMeeting) }
            Scene.PAIR_PC -> Big("Not now", Still, main = false, onClick = act.stopPairing)
            Scene.PEER_ARMED, Scene.PROBLEM -> Spacer(Modifier.height(48.dp))
            Scene.SENDING, Scene.GETTING -> {
                QueueButton(s.queue, Still, queue)
                Big("Cancel", Still, main = false, onClick = act.cancel)
            }
            Scene.SENT -> Big("Done", Still, onClick = act.finish)
            Scene.GOT -> if (s.movingTo != null) Spacer(Modifier.height(58.dp)) else if (moving) {
                Pills<Place?>(s.places.map { it.spot.name to it } + ("Another folder" to null), Place(Spot("", ""), s.folder), Still, wraps = true) { moving = false; act.move(it) }
                OnBack { moving = false }
                Quiet("Back", Still) { moving = false }
            } else {
                Big("Show in folder", Still, onClick = act.showFolder)
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
                    if (s.received.isNotEmpty()) Quiet("Move", Still) { if (s.places.isEmpty()) act.move(null) else moving = true }
                    Quiet("Done", Still, act.finish)
                }
            }
            Scene.TROUBLE -> if (s.retry != null) {
                Big("Try again", Still) { act.again(s.retry!!.id) }
                Big("Not now", Still, main = false, onClick = act.finish)
            } else Big(if (s.files.isEmpty()) "OK" else "Back to your files", Still, onClick = act.finish)
            Scene.CHOSEN -> Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
                Quiet("Add files", Still, act.choose)
                Quiet("Add folder", Still, act.chooseFolder)
            }
            Scene.SEARCHING -> Address(act)
            else -> {
                Waiting(s, act)
                QueueRows(s.queue, s::there, moving = false, Still, act.queue)
                Big("Choose files", Still, onClick = act.choose)
                Big("Choose a folder", Still, main = false, onClick = act.chooseFolder)
                Row {
                    Quiet("Paste", Still, act.paste)
                    if (s.gets.isNotEmpty()) Quiet("Get files", Still, gets)
                }
            }
        }
    }
}

/** Asks before files on their way are cut off. */
@Composable
private fun Quitting(s: DeskState, act: DeskActions) {
    val tone = LocalTone.current
    Cover { Column(
        Modifier.fillMaxSize().padding(30.dp),
        Arrangement.spacedBy(10.dp, Alignment.Bottom), Alignment.CenterHorizontally,
    ) {
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "Files are on their way", color = tone.ink, fontSize = 32.sp, lineHeight = 37.sp, fontWeight = FontWeight.Bold,
                letterSpacing = (-1).sp, textAlign = TextAlign.Center,
            )
            Text(
                if (s.via < 0) "The rest goes when Filex is open again." else "Quitting stops them.", Modifier.padding(top = 10.dp, bottom = 12.dp),
                color = tone.soft, fontSize = 16.sp, lineHeight = 23.sp, textAlign = TextAlign.Center,
            )
        }
        Column(Modifier.widthIn(max = 480.dp), Arrangement.spacedBy(10.dp)) {
            Big("Keep going", Still, onClick = act.keepGoing)
            Big("Quit anyway", Still, main = false, onClick = act.quit)
        }
    } }
}

/** Files that will go to someone far away, once they're there and say yes. */
@Composable
private fun Waiting(s: DeskState, act: DeskActions) {
    val tone = LocalTone.current
    val waiting = s.people.filter { it.waiting > 0 }
    if (waiting.isNotEmpty()) Column(Modifier.heightIn(max = 170.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
        for (p in waiting) Row(
            Modifier.fillMaxWidth().surface(22.dp, tone.card).padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("${files(p.waiting)} for ${p.name}", color = tone.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(p.waitingWords(s.standing(p)), color = tone.soft, fontSize = 13.sp)
            }
            if (p.stuck != null) Quiet("Try again", Still) { act.again(p.id) }
            Quiet("Cancel", Still) { act.takeBack(p.id) }
        }
    }
}

/** For home networks that keep devices from calling out to each other. */
@Composable
private fun Address(act: DeskActions) {
    val tone = LocalTone.current
    var open by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var said by remember { mutableStateOf("Filex on your phone shows a number like 192.168.1.20 while it's pairing.") }
    if (!open) return Quiet("Phone not showing up?", Still) { open = true }
    fun go() {
        said = if (act.tryAddress(text)) "Trying that now. Keep Filex open on the phone." else "That isn't a number for a phone at home. It looks like 192.168.1.20."
    }
    Text(said, color = tone.soft, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center)
    BasicTextField(
        text, { text = it.filter { c -> c.isDigit() || c == '.' }.take(15) },
        Modifier.fillMaxWidth().surface(18.dp, tone.card).border(1.dp, tone.soft.copy(alpha = 0.4f), RoundedCornerShape(18.dp))
            .padding(horizontal = 18.dp, vertical = 16.dp).semantics { contentDescription = "The number on your phone" },
        singleLine = true, textStyle = TextStyle(color = tone.ink, fontSize = 18.sp, textAlign = TextAlign.Center), cursorBrush = SolidColor(tone.ink),
    )
    Big("Connect", Still) { go() }
}

@Composable
private fun FolderRow(title: String, path: String, change: () -> Unit) {
    val tone = LocalTone.current
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Pick a folder", role = Role.Button, onClick = change).padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = tone.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(path, color = tone.soft, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        }
        Text("Change", Modifier.padding(start = 14.dp), color = tone.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** One of the person's own folders. Its name can be typed over. */
@Composable
private fun PlaceRow(p: Place, act: DeskActions) {
    val tone = LocalTone.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp)) {
        NameField(p.spot.name, "Name of this folder") { act.renamePlace(p.spot.id, it) }
        Text(p.folder.path, color = tone.soft, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
    }
}

/** Which folder on the other computer the files go to. */
@Composable
private fun Where(s: DeskState, act: DeskActions, back: () -> Unit) = Cover { BoxWithConstraints(
    Modifier.fillMaxSize().padding(30.dp), Alignment.Center,
) {
    val most = (maxHeight - 240.dp).coerceIn(120.dp, 420.dp)
    Box(Modifier.widthIn(max = 480.dp)) { FolderChoice("Where on ${s.aim?.name ?: "the other one"}?", s.files, s.going, Still, act.putIn, { act.settle(true) }, most, back) }
} }

/** What arrived lately. */
@Composable
fun DeskRecent(s: DeskState, act: DeskActions, close: () -> Unit) {
    OnBack(go = close)
    val tone = LocalTone.current
    Cover { Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 30.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 480.dp), Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("Recent", color = tone.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Corner("Done", Still, close)
            }
            RecentList(s.recent, Still, act.openRecent, act.showRecent)
            Box(Modifier.fillMaxWidth().padding(bottom = 24.dp), Alignment.Center) { Quiet("Clear this list", Still) { act.clearRecent(); close() } }
        }
    } }
}

@Composable
fun DeskSettings(s: DeskState, act: DeskActions, version: String, start: String? = null, close: () -> Unit) {
    OnBack(go = close)
    var page by remember { mutableStateOf(start) }
    val person = page?.takeIf { it.startsWith(Page.DEVICE) }?.let { p -> s.people.firstOrNull { Page.DEVICE + it.peer == p } }
    // Whoever it was about has been forgotten.
    LaunchedEffect(page, person == null) { if (person == null && page?.startsWith(Page.DEVICE) == true) page = if (s.people.isEmpty()) null else Page.DEVICES }
    /** The list that everything opens from. [now] is the page that's beside it, if there is one. */
    @Composable
    fun list(now: String?) {
                    Rows {
                        if (s.people.isEmpty()) Goto("Pair a device", null, Still, open = now == Page.PAIRING) { page = Page.PAIRING }
                        else Goto("Devices", s.people.howMany { s.reach(it) != AWAY }, Still, open = now == Page.DEVICES) { page = Page.DEVICES }
                        Goto("Saving files", s.folder.name.ifEmpty { s.folder.path }, Still, open = now == Page.SAVING) { page = Page.SAVING }
                        if (s.people.isNotEmpty()) Goto("Shared folders", if (s.shared.isEmpty()) "None" else "${s.shared.size}", Still, open = now == Page.SHARED) { page = Page.SHARED }
                        if (s.people.isNotEmpty()) Goto("Watched folders", if (s.watches.isEmpty()) "None" else "${s.watches.size}", Still, open = now == Page.WATCHES) { page = Page.WATCHES }
                        Goto("Copy and paste", if (!s.sharesClips) "Nothing" else if (s.sharesAll) "Everything" else "Text", Still, open = now == Page.COPYING) { page = Page.COPYING }
                        Goto("This PC", s.myName.ifEmpty { null }, Still, open = now == Page.HERE) { page = Page.HERE }
                        Goto("Look", s.look.glow, Still, open = now == Page.LOOK) { page = Page.LOOK }
                        Goto("Layout", null, Still, open = now == Page.LAYOUT) { page = Page.LAYOUT }
                    }
                    Text(
                        "Filex $version. ${if (s.people.any { it.on }) "No tracking." else "No internet, no tracking."}", Modifier.fillMaxWidth().padding(top = 6.dp), color = LocalTone.current.soft,
                        fontSize = 13.sp, textAlign = TextAlign.Center,
                    )
    }
    val first = if (s.people.isEmpty()) Page.PAIRING else Page.DEVICES
    Cover { BoxWithConstraints(Modifier.fillMaxSize()) {
        val beside = s.sides.settings && maxWidth >= 860.dp
        Row(Modifier.align(Alignment.TopCenter).widthIn(max = 920.dp).fillMaxSize()) {
        val at = if (beside) page ?: first else page
        if (beside) Column(Modifier.width(330.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(start = 30.dp, top = 16.dp, bottom = 24.dp), Arrangement.spacedBy(16.dp)) {
            Text("Settings", color = LocalTone.current.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            list(if (s.people.isEmpty() && at == Page.PAIRING) at else generateSequence(at) { Page.before(it) }.last())
        }
        Pages(at, { it.title(s) }, PaddingValues(horizontal = 30.dp), Still, Modifier.weight(1f), beside && (Page.before(at) == null || s.people.isEmpty() && at == Page.PAIRING), back = { page = Page.before(at).takeIf { it != Page.DEVICES || s.people.isNotEmpty() } }, done = close) { at ->
            when (at) {
                null -> list(null)
                Page.SAVING -> {
                    Rows {
                        for (p in s.places) Goto(p.spot.name, p.twice.short, Still, p.folder.path) { page = Page.FOLDER + p.spot.id }
                        Goto(USUAL, s.twice.short, Still, s.folder.path) { page = Page.FOLDER }
                    }
                    Big("Add a folder", Still, main = false, onClick = act.addPlace)
                    Note("When you send something here from another device, it asks which of these it goes to. Who can do that is on each device's page.")
                    IntoUsually(listOf(Spot("", USUAL)) + s.places.map { it.spot }, s.into, Still, act.setInto)
                }
                Page.FOLDER -> {
                    Rows { FolderRow(USUAL, s.folder.path, act.pickFolder) }
                    Heading("When a file is already there")
                    AlreadyThere(s.twice, Still) { act.setTwice("", it) }
                }
                Page.DEVICES -> DeviceList(s.people, s.front, Still, s::reach) { page = it }
                Page.WATCHES -> WatchList(s.watching, Still, act.watch) { page = it }
                Page.SHARED -> SharedFolders(s.shared, s.people, Still, act.get)
                Page.FRONT -> FrontSettings(s.people, s.front, Still, act.setFront)
                Page.COPYING -> {
                    Heading("Send what you copy here")
                    Choice(listOf("Nothing" to 0, "Text" to 1, "Everything" to 2), if (!s.sharesClips) 0 else if (s.sharesAll) 2 else 1, Still) { act.setSharesClips(it > 0, it == 2) }
                    Note(
                        "Only to what's connected on this network. Another PC needs the same setting. Everything means pictures too, and files up to 100 MB. " +
                            "Filex skips what password managers mark as private, but not all of them do that.",
                    )
                }
                Page.HERE -> {
                    Rows { Named(s.myName, "What your other devices call it", "Name of this device") { act.call(null, it) } }
                    s.startsWithWindows?.let {
                        Heading("When Windows starts")
                        Choice(listOf("Do nothing" to false, "Start Filex" to true), it, Still, act.setStartsWithWindows)
                        if (it) Note("It waits by the clock, and doesn't open a window.")
                    }
                    Heading("When you close the window")
                    Choice(listOf("Keep running" to true, "Quit" to false), s.staysOpen, Still, act.setStaysOpen)
                    Note("Others can only reach this computer while Filex is running.")
                    s.menu?.let { on ->
                        Heading("Right-click menu")
                        Choice(listOf("Off" to false, "On" to true), on, Still, act.setMenu)
                        Note(s.menuNote ?: if (on) "Right-click files or folders to send them. Who's on it is on each device's page." else "Send files from their right-click menu. Windows asks if that's alright.")
                    }
                }
                Page.LAYOUT -> {
                    Heading("In a wide window")
                    Rows {
                        Toggle("Devices on the left", null, s.sides.devices) { act.setSides(s.sides.copy(devices = it)) }
                        Toggle("Recent on the right", "And watched folders", s.sides.recent) { act.setSides(s.sides.copy(recent = it)) }
                        Toggle("Settings side by side", null, s.sides.settings) { act.setSides(s.sides.copy(settings = it)) }
                    }
                    Note("They hide by themselves when the window is too narrow for them.")
                    Heading("Keys")
                    Note("Enter sends or goes on. Esc goes back. Ctrl+O chooses files, and Ctrl+Shift+O a folder. Ctrl+V pastes. Ctrl+, opens Settings.")
                }
                Page.LOOK -> LookSettings(s.look, Still, haptics = false, act.setLook)
                Page.PAIRING -> {
                    Big("Pair a phone", Still, main = false) { act.pairNew(); close() }
                    Big("Pair another PC", Still, main = false) { act.pairPc(); close() }
                    if (s.farPossible) Big("Pair far away", Still, main = false) { act.meet(); close() }
                    if (s.people.size > 1) CopyConnections(s.people, s.copying, Still, act.copyTo, act.stopCopying)
                    if (s.people.isNotEmpty()) Box(Modifier.fillMaxWidth(), Alignment.Center) { Quiet("Forget all paired devices", Still) { act.forgetAll(); close() } }
                }
                else -> {
                    s.people.firstOrNull { Page.DEVICE + it.peer == at }?.let { p -> AboutDevice(p, s, act) }
                    s.watches.firstOrNull { Page.WATCH + it.id == at }?.let { w -> WatchPage(w, w.folder, s.watching, Still, act.watch) { page = Page.WATCHES } }
                    s.places.firstOrNull { Page.FOLDER + it.spot.id == at }?.let { p ->
                        Rows { key(p.spot.id) { PlaceRow(p, act) } }
                        Heading("When a file is already there")
                        AlreadyThere(p.twice, Still) { act.setTwice(p.spot.id, it) }
                        Box(Modifier.fillMaxWidth(), Alignment.Center) { Quiet("Remove from this list", Still) { page = Page.SAVING; act.removePlace(p.spot.id) } }
                    }
                }
            }
        }
        }
    } }
}

private const val AWAY = "Not connected"
private fun DeskState.reach(p: Person) = if (there(p.peer)) "Connected" else if (p.link is LinkState.Ready) "Far away" else AWAY

private fun String?.title(s: DeskState) = when (this) {
    null -> "Settings"
    Page.SAVING -> "Saving files"
    Page.COPYING -> "Copy and paste"
    Page.DEVICES -> "Devices"
    Page.SHARED -> "Shared folders"
    Page.WATCHES -> "Watched folders"
    Page.FRONT -> "Send screen"
    Page.HERE -> "This PC"
    Page.LOOK -> "Look"
    Page.LAYOUT -> "Layout"
    Page.PAIRING -> "Pairing"
    Page.FOLDER -> USUAL
    else -> s.people.firstOrNull { Page.DEVICE + it.peer == this }?.name ?: s.places.firstOrNull { Page.FOLDER + it.spot.id == this }?.spot?.name ?: s.watches.firstOrNull { Page.WATCH + it.id == this }?.name.orEmpty()
}

internal val DeskState.watching get() = Watching(watches, watched, people, ::there, spots)

/** Everything that can be different for each device. */
@Composable
private fun AboutDevice(p: Person, s: DeskState, act: DeskActions) {
    NameAndOwner(p, s.front, Still, { act.call(p.peer, it) }, act.setFront)
    Rows {
        Toggle("Don't ask", "Saves quietly. Only for your own devices", p.noAsk) { act.setNoAsk(p.peer, it) }
        if (s.places.isNotEmpty()) Toggle("Can pick a folder", null, p.mayPick) { act.setMayPick(p.peer, it) }
        if (s.sharesClips) Toggle("Gets what you copy", null, p.getsClips) { act.setGetsClips(p.peer, it) }
        if (s.menu == true) Toggle("On the right-click menu", null, p.onMenu) { act.setOnMenu(p.peer, it) }
    }
    if (s.farPossible) {
        FarPerson(p, s.standing(p), Still, act.setFar, null, act.setStraight)
        if (!p.on) Note("Far away sends over the internet, encrypted, through Tor. Turn it on for each other, on both devices. The same goes for Direct. If Windows asks, allow Filex.")
    }
    Forget(p.name, Still) { act.forget(p.peer) }
}

package app.filex

import app.filex.core.Twice
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.core.BumpDetector
import kotlinx.coroutines.launch

/** The light goes all the way down, and what's in the sheet keeps clear of the bar there by itself. */
@OptIn(ExperimentalMaterial3Api::class)
private val SheetEdges: @Composable () -> WindowInsets = { BottomSheetDefaults.windowInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal) }

/** A sheet is a window of its own, so its glass needs light of its own. */
@Composable
private fun SheetRoom(content: @Composable () -> Unit) = Room(LocalLight.current, Modifier.fillMaxWidth().stirs(LocalClock.current)) { content() }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Settings(s: UiState, act: Actions, close: () -> Unit) {
    val tone = LocalTone.current
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = tone.back, contentWindowInsets = SheetEdges) {
        SheetRoom { SettingsContent(s, act, close = close) }
    }
}

/** Which folder on the computer the files go to. Swiping it away goes with what it says. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Where(s: UiState, act: Actions) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet({ act.settle(true) }, sheetState = sheet, containerColor = LocalTone.current.back, contentWindowInsets = SheetEdges) {
        SheetRoom { WhereContent(s, act) { scope.launch { sheet.hide() }.invokeOnCompletion { act.settle(true) } } }
    }
}

@Composable
fun WhereContent(s: UiState, act: Actions, done: () -> Unit = { act.settle(true) }) = Box(Modifier.padding(horizontal = 24.dp).padding(bottom = 18.dp).navigationBarsPadding()) {
    FolderChoice(s.other, s.files, s.going, act.feel, act.putIn, done, most = (LocalConfiguration.current.screenHeightDp * 0.5f).dp)
}

/** What arrived lately. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Recents(s: UiState, act: Actions, close: () -> Unit) {
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = LocalTone.current.back, contentWindowInsets = SheetEdges) { SheetRoom { RecentsContent(s, act, close) } }
}

@Composable
fun RecentsContent(s: UiState, act: Actions, close: () -> Unit = {}) = Column(
    Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding(), Arrangement.spacedBy(12.dp),
) {
    Heading("Recent")
    RecentList(s.recent, act.feel, act.openRecent, act.showRecent)
    Box(Modifier.fillMaxWidth().padding(bottom = 18.dp), Alignment.Center) { Quiet("Clear this list", act.feel) { act.clearRecent(); close() } }
}

@Composable
fun SettingsContent(s: UiState, act: Actions, start: String? = null, close: () -> Unit = {}) {
    val feel = act.feel
    var page by rememberSaveable { mutableStateOf(start) }
    val gone = page?.startsWith(Page.DEVICE) == true && s.people.none { Page.DEVICE + it.peer == page }
    // Whoever it was about has been forgotten.
    LaunchedEffect(gone) { if (gone) page = null }
    BackHandler(page != null) { page = Page.before(page) }
    // Always as tall, so that the sheet doesn't jump from page to page.
    Pages(page, { it.title(s) }, PaddingValues(horizontal = 24.dp), feel, Modifier.fillMaxHeight(0.92f).navigationBarsPadding().imePadding(), back = { page = Page.before(page) }, done = close) { at ->
        when (at) {
            null -> {
                Rows {
                    for (p in s.people) Goto(p.name, if (p.on) "Far away" else null, feel) { page = Page.DEVICE + p.peer }
                    Goto(if (s.people.isEmpty()) "Pair a device" else "Pair another device", null, feel) { page = Page.PAIRING }
                }
                Rows {
                    Goto("Saving files", null, feel) { page = Page.SAVING }
                    if (s.people.any { it.on }) Goto("Far away", if (s.farMobile) "Mobile data too" else "Wi-Fi only", feel) { page = Page.FAR }
                    if (s.hasPc) Goto("Computers", if (s.background) "Stay connected" else null, feel) { page = Page.COMPUTERS }
                    Goto("This phone", s.myName.ifEmpty { null }, feel) { page = Page.HERE }
                    Goto("Look and feel", s.look.glow, feel) { page = Page.LOOK }
                }
                Text(
                    "Filex ${s.version}. ${if (s.people.any { it.on }) "No tracking." else "No internet, no tracking."}", Modifier.fillMaxWidth().padding(top = 6.dp),
                    color = LocalTone.current.soft, fontSize = 13.sp, textAlign = TextAlign.Center,
                )
            }
            Page.SAVING -> {
                Rows { for (kind in Kind.entries) Goto(kind.title, s.twice(kind).short, feel, s.places[kind] ?: kind.usual) { page = Page.FOLDER + kind } }
                Note("An album keeps its own folder, and goes with your music.")
            }
            Page.FAR -> {
                Heading("Which network")
                Choice(listOf("Wi-Fi only" to false, "Mobile data too" to true), s.farMobile, feel, act.setFarMobile)
                Heading("When others can reach you")
                Choice(listOf("While Filex is open" to false, "Always" to true), s.farAlways, feel, act.setFarAlways)
                Note("Who can do that is on each device's page.")
            }
            Page.COMPUTERS -> {
                Heading("When Filex is closed")
                Choice(listOf("Disconnect" to false, "Stay connected" to true), s.background, feel, act.setBackground)
                Note("Staying connected lets your computers send files and copied text at any time. Android shows a notification while it does.")
                Heading("Copied on this phone")
                Choice(listOf("Send with the tile" to false, "Also when Filex opens" to true), s.sendsClips, feel, act.setSendsClips)
                Note("Android only lets Filex see what you copy while it's on the screen. For text there's also Send to PC, in the menu where Copy is.")
                Big("Add the Send clipboard tile", feel, main = false, onClick = act.addClipTile)
                Heading("Copied on a computer")
                Choice(listOf("Ignore" to false, "Copy it here too" to true), s.takesClips, feel, act.setTakesClips)
                Note("This has to be on in Filex on the computer as well. Text and pictures can be pasted here. Files are saved.")
            }
            Page.HERE -> {
                Rows { Named(s.myName, "What your other devices call it", "Name of this device") { act.call(null, it) } }
                Heading("How hard to bump")
                Choice(listOf("Gentle" to BumpDetector.GENTLE, "Normal" to BumpDetector.NORMAL, "Firm" to BumpDetector.FIRM), s.threshold, feel, act.setThreshold)
                Note("Set this on both phones. Pick Gentle if bumps get missed.")
                Big("Add to Quick Settings", feel, main = false, onClick = act.addTile)
            }
            Page.LOOK -> LookSettings(s.look, feel, haptics = true, act.setLook)
            Page.PAIRING -> {
                Big("Pair another phone", feel, main = false) { act.pairNew(); close() }
                Big(if (s.hasPc) "Pair another computer" else "Pair a computer", feel, main = false) { act.pairPc(); close() }
                Big("Pair far away", feel, main = false) { act.meet(); close() }
                if (s.people.size > 1) CopyConnections(s.people, s.copying, feel, act.copyTo, act.stopCopying)
                Box(Modifier.fillMaxWidth(), Alignment.Center) { Quiet("Forget all paired phones", feel) { act.forgetAll(); close() } }
                if (s.hasPc) Box(Modifier.fillMaxWidth(), Alignment.Center) { Quiet("Forget all computers", feel) { act.forgetPcs(); close() } }
            }
            else -> s.people.firstOrNull { Page.DEVICE + it.peer == at }.let { p ->
                if (p == null) {
                    val kind = Kind.entries.firstOrNull { Page.FOLDER + it == at } ?: return@let
                    Rows { PlaceFor(kind, s, act) }
                    Heading("When a file is already there")
                    AlreadyThere(s.twice(kind), feel) { act.setTwice(kind, it) }
                    return@let
                }
                Rows { key(p.peer) { Named(p.name, if (p.computer) "Computer" else "Phone", "Name of ${p.name}") { act.call(p.peer, it) } } }
                FarPerson(p, s.standing(p), feel, act.setFar, act.setNoAsk, act.setStraight)
                Note("Send over the internet, encrypted, through Tor. Turn it on for each other, on both devices. The same goes for Direct.")
            }
        }
    }
}

private fun String?.title(s: UiState) = when (this) {
    null -> "Settings"
    Page.SAVING -> "Saving files"
    Page.FAR -> "Far away"
    Page.COMPUTERS -> "Computers"
    Page.HERE -> "This phone"
    Page.LOOK -> "Look and feel"
    Page.PAIRING -> "Pairing"
    else -> s.people.firstOrNull { Page.DEVICE + it.peer == this }?.name ?: Kind.entries.firstOrNull { Page.FOLDER + it == this }?.title.orEmpty()
}

private fun UiState.twice(kind: Kind) = twice[kind] ?: Twice.BOTH

@Composable
private fun PlaceFor(kind: Kind, s: UiState, act: Actions) {
    val tone = LocalTone.current
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Pick a folder", role = Role.Button) { act.feel.press(); act.pickPlace(kind) }.padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Folder", color = tone.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(s.places[kind] ?: kind.usual, color = tone.soft, fontSize = 14.sp)
        }
        if (kind in s.places) Quiet("Reset", act.feel) { act.resetPlace(kind) }
        else Text("Change", color = tone.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

package app.filex

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.core.BumpDetector
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Settings(s: UiState, act: Actions, close: () -> Unit) {
    val tone = LocalTone.current
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = tone.back) {
        SettingsContent(s, act, close)
    }
}

/** Which folder on the computer the files go to. Swiping it away goes with what it says. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Where(s: UiState, act: Actions) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet({ act.settle(true) }, sheetState = sheet, containerColor = LocalTone.current.back) {
        WhereContent(s, act) { scope.launch { sheet.hide() }.invokeOnCompletion { act.settle(true) } }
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
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = LocalTone.current.back) { RecentsContent(s, act, close) }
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
fun SettingsContent(s: UiState, act: Actions, close: () -> Unit = {}) {
    val tone = LocalTone.current
    val look = s.look
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding().imePadding(),
        Arrangement.spacedBy(12.dp),
    ) {
        Heading("Where to save")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(tone.card).padding(vertical = 4.dp)) {
            for (kind in Kind.entries) Row(
                Modifier.fillMaxWidth().clickable(onClickLabel = "Pick a folder", role = Role.Button) { act.feel.press(); act.pickPlace(kind) }
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(kind.title, color = tone.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    Text(s.places[kind] ?: kind.usual, color = tone.soft, fontSize = 14.sp)
                }
                if (kind in s.places) Quiet("Reset", act.feel) { act.resetPlace(kind) }
                else Text("Change", color = tone.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Text("An album keeps its own folder, and goes with your music.", color = tone.soft, fontSize = 14.sp, lineHeight = 20.sp)
        Heading("When a file is already there")
        Choice(listOf("Keep both" to false, "Skip it" to true), s.skips, act.feel, act.setSkips)
        Text("It only skips a file that's exactly the same.", color = tone.soft, fontSize = 14.sp, lineHeight = 20.sp)
        Heading("Far away")
        if (s.people.isNotEmpty()) {
            FarPeople(s.people, s::standing, act.feel, act.setFar, act.setNoAsk, act.setStraight)
            Text("Send over the internet, encrypted, through Tor. Turn each other on, on both devices. The same goes for Direct.", color = tone.soft, fontSize = 14.sp, lineHeight = 20.sp)
            if (s.people.any { it.on }) {
                Choice(listOf("Wi-Fi only" to false, "Mobile data too" to true), s.farMobile, act.feel, act.setFarMobile)
                Choice(listOf("While Filex is open" to false, "Always" to true), s.farAlways, act.feel, act.setFarAlways)
            }
        }
        Big("Pair far away", act.feel, main = false) { act.meet(); close() }
        Heading("Names")
        Names(s.myName, s.people, computer = false, act.call)
        Text("Tap a name to change it.", color = tone.soft, fontSize = 14.sp, lineHeight = 20.sp)
        Heading("How hard to bump")
        Choice(
            listOf("Gentle" to BumpDetector.GENTLE, "Normal" to BumpDetector.NORMAL, "Firm" to BumpDetector.FIRM),
            s.threshold, act.feel, act.setThreshold,
        )
        Text("Set this on both phones. Pick Gentle if bumps get missed.", color = tone.soft, fontSize = 14.sp, lineHeight = 20.sp)
        Spacer(Modifier.height(6.dp))
        if (s.hasPc) {
            Heading("When Filex is closed")
            Choice(listOf("Disconnect" to false, "Stay connected" to true), s.background, act.feel, act.setBackground)
            Text(
                "Staying connected lets your computers send files and copied text at any time. Android shows a notification while it does.",
                color = tone.soft, fontSize = 14.sp, lineHeight = 20.sp,
            )
            Heading("Copied on this phone")
            Choice(listOf("Send with the tile" to false, "Also when Filex opens" to true), s.sendsClips, act.feel, act.setSendsClips)
            Text(
                "Android only lets Filex see what you copy while it's on the screen. For text there's also Send to PC, in the menu where Copy is.",
                color = tone.soft, fontSize = 14.sp, lineHeight = 20.sp,
            )
            Big("Add the Send clipboard tile", act.feel, main = false, onClick = act.addClipTile)
            Heading("Copied on a computer")
            Choice(listOf("Ignore" to false, "Copy it here too" to true), s.takesClips, act.feel, act.setTakesClips)
            Text(
                "This has to be on in Filex on the computer as well. Text and pictures can be pasted here. Files are saved.",
                color = tone.soft, fontSize = 14.sp, lineHeight = 20.sp,
            )
        }
        Big(if (s.hasPc) "Pair another computer" else "Pair a computer", act.feel, main = false) { act.pairPc(); close() }
        Big("Add to Quick Settings", act.feel, main = false, onClick = act.addTile)
        Big("Pair another phone", act.feel, main = false) { act.pairNew(); close() }
        if (s.people.size > 1) CopyConnections(s.people, s.copying, act.feel, act.copyTo, act.stopCopying)
        Box(Modifier.fillMaxWidth(), Alignment.Center) { Quiet("Forget all paired phones", act.feel) { act.forgetAll(); close() } }
        if (s.hasPc) Box(Modifier.fillMaxWidth(), Alignment.Center) { Quiet("Forget all computers", act.feel) { act.forgetPcs(); close() } }
        LookSettings(look, act.feel, haptics = true, act.setLook)
        Text(
            "Filex ${s.version}. ${if (s.people.any { it.on }) "No tracking." else "No internet, no tracking."}", Modifier.fillMaxWidth().padding(bottom = 18.dp),
            color = tone.soft, fontSize = 13.sp, textAlign = TextAlign.Center,
        )
    }
}

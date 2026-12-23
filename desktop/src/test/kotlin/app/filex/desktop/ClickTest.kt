package app.filex.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import app.filex.core.LinkState
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Progress
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Clicks everything with a mouse, at the place where it's drawn, so that nothing can lie on top of it unnoticed. */
@OptIn(ExperimentalTestApi::class)
class ClickTest {
    @get:Rule val rule = createComposeRule()
    private val done = ArrayList<String>()
    private var state by mutableStateOf(DeskState())
    private val ready = LinkState.Ready("Find X9 Ultra", true)
    private val file = OutFile(File("a.txt"), "a.txt", "text/plain", 4_000)
    private val act = DeskActions(
        choose = { done += "choose" }, chooseFolder = { done += "folder in" }, clear = { done += "clear" }, send = { done += "send" }, cancel = { done += "cancel" },
        finish = { done += "finish" }, answerCode = { done += "code $it" }, tryAddress = { done += "address"; true }, pairNew = { done += "pair" },
        forgetAll = { done += "forget" }, setLook = { done += it.glow }, pickFolder = { done += "folder" }, setStaysOpen = { done += "stays $it" },
        setSharesClips = { done += "clips $it" }, setStartsWithWindows = { done += "starts $it" }, open = { done += "open ${it.name}" },
        showFolder = { done += "show" },
    )

    /** Moves the mouse to where [text] is on the screen and clicks whatever is there. */
    private fun click(text: String) {
        rule.waitForIdle()
        val at = rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.center
        rule.onRoot().performMouseInput {
            moveTo(at)
            press()
            advanceEventTime(60)
            release()
        }
        rule.waitForIdle()
    }

    private fun expect(what: String, vararg clicks: String) {
        done.clear()
        clicks.forEach(::click)
        assertEquals(listOf(what), done)
    }

    @Test fun `every button does its job, in every state`() {
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test") } }
        val everywhere = listOf(
            DeskState(link = LinkState.Searching, pairing = true),
            DeskState(link = ready),
            DeskState(link = ready, files = listOf(file)),
            DeskState(link = LinkState.Searching, files = listOf(file)),
            DeskState(link = ready, files = listOf(file), progress = Progress(true, 1, 4_000)),
        )
        for (s in everywhere) {
            state = s
            click("Settings")
            rule.onNodeWithText("Save files in").assertExists()
            click("Done")
            rule.onNodeWithText("Save files in").assertDoesNotExist()
        }
        state = DeskState(link = ready)
        expect("choose", "Choose files")
        expect("folder in", "Choose a folder")
        state = DeskState(link = ready, files = listOf(file))
        expect("send", "Send")
        expect("clear", "Clear")
        expect("choose", "Add files")
        expect("folder in", "Add folder")
        state = DeskState(link = ready, files = listOf(file), progress = Progress(true, 1, 4_000))
        expect("cancel", "Cancel")
        state = DeskState(link = ready, progress = Progress(true, 1, 4_000, 1, outcome = Outcome.DONE))
        expect("finish", "Done")
        state = DeskState(link = ready, received = listOf(Arrival(File("b.txt"))), progress = Progress(false, 1, 4_000, 1, outcome = Outcome.DONE))
        expect("open b.txt", "Open")
        expect("show", "Show in folder")
        expect("finish", "Done")
        state = DeskState(link = LinkState.Code("123456", false))
        expect("code true", "Yes, same code")
        expect("code false", "No")
        state = DeskState(link = LinkState.Searching)
        expect("address", "Phone not showing up?", "Connect")
    }

    @Test fun `every setting can be changed`() {
        state = DeskState(link = ready, startsWithWindows = false)
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test") } }
        click("Settings")
        for ((text, what) in listOf(
            "Ocean" to "Ocean", "Change folder" to "folder", "Send it to my phone" to "clips true", "Start Filex" to "starts true",
            "Quit" to "stays false",
        )) {
            rule.onNodeWithText(text).performScrollTo()
            expect(what, text)
        }
        rule.onNodeWithText("Pair another phone").performScrollTo()
        expect("pair", "Pair another phone")
    }
}

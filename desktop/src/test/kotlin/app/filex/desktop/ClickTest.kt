package app.filex.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.filex.Guest
import app.filex.Person
import app.filex.core.Ask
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
        pairPc = { done += "pair pc" }, stopPairing = { done += "stop pairing" }, forget = { done += "forget $it" }, setFront = { state = state.copy(front = it) }, hand = { done += "hand $it" }, unhand = { done += "unhand" },
        get = app.filex.GetActions(
            put = { some, spot -> done += "${some.map { it.name }} to $spot" }, open = { done += "open $it" }, into = { done += "into ${it.name}" }, enter = { done += "enter $it" }, back = { done += "get back" }, pick = { done += "pick $it" }, get = { done += "get" },
            close = { done += "get close"; state = state.copy(browse = null) }, share = { done += "share" }, unshare = { done += "unshare $it" }, setMayGet = { who, may -> done += "may $who $may" },
        ), meet = { done += "meet" }, enter = { done += "enter $it"; false }, stopMeeting = { done += "stop meeting" }, copy = { done += "copy $it" }, aim = { done += "aim $it" }, answer = { done += "answer $it" },
        takeBack = { done += "back $it" }, again = { done += "again $it" }, keepGoing = { done += "keep going" }, paste = { done += "paste" }, copyText = { done += "copy ${it.name}"; true }, quit = { done += "quit" }, setGetsClips = { who, on -> done += "copies $who $on" }, setFar = { who, on -> done += "far $who $on" }, setNoAsk = { who, on -> done += "no ask $who $on" },
        forgetAll = { done += "forget" }, setLook = { done += if (it.glow == state.look.glow) "glass ${it.glass}" else it.glow }, pickFolder = { done += "folder" }, setStaysOpen = { done += "stays $it" },
        setSharesClips = { on, all -> done += "clips $on $all" }, setStraight = { who, on -> done += "straight $who $on" }, update = { done += "update" }, readNews = { done += "news" }, passOn = { done += "pass on $it" }, setTwice = { folder, what -> done += "twice $folder $what" }, copyTo = { to, who -> done += "copy $to $who" }, stopCopying = { done += "stop copying" }, answerHello = { done += "hello $it" },
        queue = app.filex.QueueActions(unpick = { done += "unpick" }, pick = { done += "pick ${it.id}" }, clear = { done += "clear next" }, take = { done += "take $it" }, again = { done += "again $it" }), setStartsWithWindows = { done += "starts $it" }, open = { done += "open ${it.name}" },
        showFolder = { done += "show" }, addPlace = { done += "add place" },
        watch = app.filex.WatchActions({ done += "watch" }, { done += "set ${it.peer} ${it.spot} ${it.far} ${it.on}" }, { done += "unwatch $it" }, { done += "all of $it" }), setInto = { done += "usually $it" },
        renamePlace = { id, name -> done += "rename $id $name" }, removePlace = { done += "remove $it" }, setMayPick = { who, on -> done += "picks $who $on" }, setMenu = { done += "menu $it" }, setOnMenu = { who, on -> done += "on menu $who $on" },
        putIn = { some, spot -> done += "${some.size} into $spot" }, settle = { done += "settled $it" }, call = { who, name -> done += "call $who $name" }, move = { done += "move ${it?.spot?.name}" },
        openRecent = { done += "open ${it.name}"; app.filex.GONE.takeIf { _ -> it.name == "gone.pdf" } }, showRecent = { done += "show ${it.name}"; null }, clearRecent = { done += "clear recent" },
    )

    /** What can be clicked, if the same words are in more than one place. */
    private fun node(text: String) = rule.onAllNodesWithText(text).let { all ->
        val n = all.fetchSemanticsNodes().map { it.config }
        if (n.size < 2) rule.onNodeWithText(text) else all[n.indexOfLast { SemanticsActions.OnClick in it && SemanticsProperties.EditableText !in it }]
    }

    /** Moves the mouse to where [text] is on the screen and clicks whatever is there. */
    private fun click(text: String) {
        rule.waitForIdle()
        val at = node(text).fetchSemanticsNode().boundsInRoot.center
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
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test", glass = false) } }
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
            rule.onNodeWithText("Pair a device").assertExists()
            click("Done")
            rule.onNodeWithText("Pair a device").assertDoesNotExist()
        }
        state = DeskState(link = ready)
        expect("choose", "Choose files")
        expect("folder in", "Choose a folder")
        expect("paste", "Paste")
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
        expect("copy b.txt", "Copy")
        rule.onNodeWithText("Copied").assertExists()
        expect("show", "Show in folder")
        expect("move null", "Move")
        expect("finish", "Done")
        state = DeskState(link = LinkState.Code("123456", false))
        expect("code true", "Yes, it's the same")
        expect("code false", "No")
        state = DeskState(link = LinkState.Searching)
        expect("address", "Phone not showing up?", "Connect")
    }

    @Test fun `every file that arrived can be opened, however many there are`() {
        var size by mutableStateOf(DpSize(480.dp, 760.dp))
        rule.setContent { Box(Modifier.requiredSize(size)) { DeskScreen(state, act, version = "test", glass = false) } }
        for (s in listOf(DpSize(400.dp, 560.dp), DpSize(480.dp, 760.dp), DpSize(1000.dp, 700.dp))) for (n in listOf(1, 3, 8)) {
            size = s
            state = DeskState(link = ready, received = List(n) { Arrival(File("$it.msi")) }, progress = Progress(false, n, 4_000, n, outcome = Outcome.DONE))
            for (i in 0 until minOf(n, 3)) expect("open $i.msi", "$i.msi")
        }
    }

    @Test fun `what arrived lately is one click away, and out of the way`() {
        val now = System.currentTimeMillis()
        val album = List(3) { app.filex.core.Kept("/$it", "$it.flac", dir = "Holocene") }
        val recent = listOf(
            app.filex.core.Recent("Oppo", now, listOf(app.filex.core.Kept("/s", "Setup.msi"))), app.filex.core.Recent("Liv", now - 1, album),
            app.filex.core.Recent("Nick", now - 2, listOf(app.filex.core.Kept("/g", "gone.pdf"))),
        )
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test", glass = false) } }
        state = DeskState(link = ready)
        rule.onNodeWithText("Recent").assertDoesNotExist()
        state = DeskState(link = ready, recent = recent)
        click("Recent")
        expect("open Setup.msi", "Setup.msi")
        done.clear()
        rule.onAllNodesWithText("Folder")[1].performClick()
        assertEquals(listOf("show 0.flac"), done)
        rule.onNodeWithText("1.flac").assertDoesNotExist()
        expect("open 1.flac", "Holocene, 3 files", "1.flac")
        rule.onNodeWithText("It isn't there any more").assertDoesNotExist()
        expect("open gone.pdf", "gone.pdf")
        rule.onNodeWithText("It isn't there any more").assertExists()
        expect("clear recent", "Clear this list")
        state = DeskState(link = ready, recent = recent, files = listOf(file))
        rule.onNodeWithText("Recent").assertDoesNotExist()
    }

    @Test fun `every setting can be changed`() {
        state = DeskState(link = ready, startsWithWindows = false)
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test", glass = false) } }
        click("Settings")
        for ((page, all) in listOf(
            "Look" to listOf("Ocean" to "Ocean"), "Saving files" to listOf("Add a folder" to "add place"),
            "Copy and paste" to listOf("Text" to "clips true false", "Everything" to "clips true true"), "This PC" to listOf("Start Filex" to "starts true", "Quit" to "stays false"),
        )) {
            click(page)
            for ((text, what) in all) {
                node(text).performScrollTo()
                expect(what, text)
            }
            click("Back")
        }
        click("Pair a device")
        // Long distance is only there when this computer can do it.
        rule.onNodeWithText("Pair far away").assertDoesNotExist()
        rule.onNodeWithText("Copy connections").assertDoesNotExist()
        expect("pair", "Pair a phone")
        click("Settings")
        click("Pair a device")
        expect("pair pc", "Pair another PC")
        click("Settings")
        // Everything about one device is on its own page, and only what makes sense.
        state = state.copy(people = listOf(Person("nick", "Nick")))
        click("Devices")
        click("Nick")
        for (text in listOf("Far away", "Can pick a folder", "Gets what you copy", "On the right-click menu")) rule.onNodeWithText(text).assertDoesNotExist()
        expect("no ask nick true", "Don't ask")
        state = state.copy(farPossible = true)
        expect("far nick true", "Far away")
        rule.onNodeWithText("Direct").assertDoesNotExist()
        state = state.copy(people = listOf(Person("nick", "Nick", -1)))
        expect("straight nick true", "Direct")
        state = state.copy(sharesClips = true, menu = true)
        expect("copies nick false", "Gets what you copy")
        expect("on menu nick false", "On the right-click menu")
        // Forgotten while its page is open.
        state = state.copy(people = emptyList())
        rule.waitForIdle()
        rule.onNodeWithText("Pair a device").assertExists()
        // Only where Windows has that menu.
        state = DeskState(link = ready)
        click("This PC")
        rule.onNodeWithText("Right-click menu").assertDoesNotExist()
        state = state.copy(menu = false)
        node("On").performScrollTo()
        expect("menu true", "On")
        state = state.copy(menuNote = "Windows didn't allow it.")
        rule.onNodeWithText("Windows didn't allow it.").assertExists()
        state = state.copy(menu = true, menuNote = null)
        node("Off").performScrollTo()
        expect("menu false", "Off")
    }

    @Test fun `closing the window leads back home from everywhere`() {
        var visit by mutableStateOf(0)
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test", glass = false, visit = visit) } }
        state = DeskState(link = ready, recent = listOf(app.filex.core.Recent("Oppo", System.currentTimeMillis(), listOf(app.filex.core.Kept("/s", "Setup.msi")))))
        for (page in listOf("Settings", "Recent")) {
            click(page)
            rule.onNodeWithText("Done").assertExists()
            // Gone at once: not even on its way out.
            rule.mainClock.autoAdvance = false
            visit++
            repeat(3) { rule.mainClock.advanceTimeByFrame() }
            rule.onNodeWithText("Done").assertDoesNotExist()
            rule.mainClock.autoAdvance = true
            expect("choose", "Choose files")
        }
    }

    @Test fun `a newer version, what's new and the download for everything`() {
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test", glass = false) } }
        state = DeskState(link = ready)
        for (nothing in listOf("Update Filex", "Install the update", "What’s new")) rule.onNodeWithText(nothing).assertDoesNotExist()
        for (link in listOf(ready, LinkState.Searching)) {
            state = DeskState(link = link, update = app.filex.core.Update(60))
            expect("update", "Update Filex")
            state = state.copy(update = app.filex.core.Update(60, 0.456f))
            rule.onNodeWithText("Getting the update, 45%").assertExists()
            state = state.copy(update = app.filex.core.Update(60, 1f, File("x")))
            expect("update", "Install the update")
        }
        // Out of the way as soon as there's something else to do.
        state = state.copy(files = listOf(file))
        rule.waitForIdle()
        rule.onNodeWithText("Install the update").assertDoesNotExist()
        state = DeskState(link = ready, forAll = File("Filex-all.zip"))
        expect("pass on true", "Update")
        expect("pass on false", "Send it as a file")
    }

    @Test fun `what's new waits for its button`() {
        state = DeskState(link = ready, news = listOf(app.filex.core.News(56, listOf("One thing", "Another")), app.filex.core.News(55, List(60) { "Line $it" })))
        rule.setContent { Box(Modifier.requiredSize(480.dp, 560.dp)) { DeskScreen(state, act, version = "test", glass = false) } }
        rule.onNodeWithText("Version 0.5.56").assertExists()
        done.clear()
        rule.onRoot().performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(4f, 4f)); press(); release() }
        rule.onRoot().performMouseInput { moveTo(center); press(); release() }
        rule.waitForIdle()
        assertEquals("nothing underneath gets the click", emptyList<String>(), done)
        expect("news", "Dismiss")
        state = state.copy(files = listOf(file), progress = Progress(true, 1, 4_000))
        rule.waitForIdle()
        rule.onNodeWithText("Dismiss").assertDoesNotExist()
    }

    @Test fun `something else can be picked while files are on their way`() {
        val desk = Device(1, ready, "laptop", computer = true)
        state = DeskState(link = ready, devices = listOf(desk), files = listOf(file), progress = Progress(true, 1, 4_000))
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test", glass = false) } }
        expect("choose", "Send something else", "Choose files")
        click("Back")
        state = state.copy(next = app.filex.Next(listOf(file, file)))
        rule.waitForIdle()
        rule.onNodeWithText("Who's it for?").assertExists()
        rule.onNodeWithText("2 files to send next.").assertExists()
        expect("pick 1", ready.name)
        expect("clear next", "Cancel")
        state = state.copy(next = null, queue = listOf(app.filex.Queued(4, "laptop", "Laptop", listOf(file)), app.filex.Queued(5, "phone", "Oppo", listOf(file), why = "Couldn't be read")))
        rule.waitForIdle()
        done.clear()
        click("Queue (2)")
        rule.onNodeWithText("Waiting its turn").assertExists()
        rule.onNodeWithText("Couldn't be read").assertExists()
        expect("again 5", "Try again")
        rule.onAllNodesWithText("Cancel")[1].performClick()
        assertEquals("take 4", done.last())
        // They stay in sight when nothing is moving any more.
        state = state.copy(files = emptyList(), progress = null)
        rule.waitForIdle()
        rule.onNodeWithText("Getting ready").assertExists()
        state = state.copy(devices = emptyList())
        rule.waitForIdle()
        rule.onNodeWithText("When it's here").assertExists()
    }

    @Test fun `connections are copied to one device, and anyone can say no to that`() {
        val people = listOf(Person("desk", "Desktop", computer = true), Person("liv", "Liv"), Person("nick", "Nick"))
        state = DeskState(link = ready, people = people.take(1))
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test", glass = false) } }
        click("Settings")
        click("Saving files")
        click("Usual folder")
        rule.onNodeWithText("Skip it").performScrollTo()
        expect("twice  SKIP", "Skip it")
        expect("twice  REPLACE", "Replace it")
        expect("folder", "Change")
        state = state.copy(twice = app.filex.core.Twice.REPLACE)
        rule.waitForIdle()
        rule.onNodeWithText("The new one takes its place, and the old one is gone.").assertExists()
        // Back to the list of folders first, which says what each of them does.
        click("Back")
        rule.onNodeWithText("Replace").assertExists()
        click("Back")
        state = state.copy(people = people)
        rule.waitForIdle()
        click("Devices")
        click("Pair another device")
        rule.waitForIdle()
        rule.onNodeWithText("Copy connections").performScrollTo()
        click("Copy connections")
        rule.onNodeWithText("Which device gets them?").assertExists()
        node("Desktop").performScrollTo()
        click("Desktop")
        rule.onNodeWithText("Connect Desktop with").assertExists()
        node("Nick").performScrollTo()
        click("Nick")
        rule.onNodeWithText("Copy").performScrollTo()
        expect("copy desk [liv]", "Copy")
        rule.onNodeWithText("Copy connections").assertExists()
        state = state.copy(copying = listOf(app.filex.core.Copying("Desktop", "Liv"), app.filex.core.Copying("Desktop", "Nick")))
        rule.waitForIdle()
        rule.onNodeWithText("Desktop gets Liv and Nick, once they've all said yes.").assertExists()
        rule.onNodeWithText("Stop").performScrollTo()
        expect("stop copying", "Stop")
        click("Done")
        state = DeskState(link = ready, hello = app.filex.core.Hello("Oppo", listOf("Liv", "Nick"), far = false))
        rule.waitForIdle()
        rule.onNodeWithText("Connect with Liv and Nick?").assertExists()
        expect("hello true", "Connect")
        expect("hello false", "No thanks")
    }

    @Test fun `places are added, named, picked and used`() {
        val places = listOf(Place(app.filex.core.Spot("1", "Memories"), File("m")), Place(app.filex.core.Spot("2", "Uni"), File("u")))
        state = DeskState(link = ready, places = places, people = listOf(Person("liv", "Liv")))
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test", glass = false) } }
        click("Settings")
        click("Devices")
        click("Liv")
        expect("picks liv true", "Can pick a folder")
        click("Back")
        click("Back")
        click("Saving files")
        done.clear()
        // Each has a page of its own.
        // It's also below, as one that others' files can go into.
        rule.onAllNodesWithText("Uni")[0].performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Name of this folder").performScrollTo().performTextReplacement("Uni work")
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals("only once the typing has stopped, and only that one", listOf("rename 2 Uni work"), done)
        state = state.copy(places = listOf(places[0], Place(app.filex.core.Spot("2", "Uni work"), File("u"))))
        rule.waitForIdle()
        expect("twice 2 REPLACE", "Replace it")
        click("Back")
        rule.onAllNodesWithText("Memories")[0].performClick(); rule.waitForIdle()
        done.clear()
        click("Remove from this list")
        assertEquals(listOf("remove 1"), done)
        rule.onNodeWithText("Add a folder").assertExists()
        click("Done")
        // What has arrived goes to one of them, or somewhere else.
        state = DeskState(link = ready, places = places, received = listOf(Arrival(File("b.txt"))), progress = Progress(false, 1, 4_000, 1, outcome = Outcome.DONE))
        expect("move Memories", "Move", "Memories")
        expect("move null", "Move", "Another folder")
        click("Move")
        click("Back")
        rule.onNodeWithText("Show in folder").assertExists()
        state = state.copy(movingTo = "Memories")
        rule.onNodeWithText("Moving").assertExists()
        rule.onNodeWithText("Move").assertDoesNotExist()
    }

    @Test fun `picking a computer asks for a folder, for everything or split up`() {
        fun f(name: String, mime: String) = OutFile(File(name), name, mime, 4_000)
        val spots = listOf(app.filex.core.Spot("", "Filex"), app.filex.core.Spot("1", "Memories"), app.filex.core.Spot("2", "Uni"))
        val desktop = DeskState(link = ready, people = listOf(Person("d", "Desktop", -1, computer = true)), files = listOf(f("a.jpg", "image/jpeg"), f("b.jpg", "image/jpeg"), f("c.dng", ""), f("e.pdf", "")), to = -1, spots = mapOf("d" to spots))
        state = desktop
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test", glass = false) } }
        rule.waitForIdle()
        rule.onNodeWithText("Where on Desktop?").assertExists()
        done.clear()
        click("Memories")
        assertEquals("one click for all of it", listOf("4 into 1", "settled true"), done)
        // By kind, then by format, and then one by one.
        click("Split them up")
        done.clear()
        click("e.pdf"); click("Uni")
        click("Photos, 3"); click("Split by format")
        click("JPG, 2"); click("Uni")
        click("JPG, 2"); click("One by one")
        click("b.jpg"); click("Memories")
        assertEquals(listOf("1 into 2", "2 into 2", "1 into 1"), done)
        expect("settled true", "Done")
        // Afterwards it says where, and a click asks again.
        state = desktop.copy(put = mapOf(File("e.pdf") to "2"), settled = true)
        rule.mainClock.advanceTimeBy(1_000)
        expect("settled false", "Goes to 2 folders")
        // It starts with what was picked the last time, and asks nothing where there's nothing to choose.
        state = desktop.copy(went = mapOf("d" to mapOf("ALL" to "2")))
        rule.waitForIdle()
        rule.onNodeWithText("Last time").assertExists()
        state = desktop.copy(spots = mapOf("d" to spots.take(1)))
        rule.mainClock.advanceTimeBy(1_000)
        expect("send", "Send")
    }

    @Test fun `every device can have another name`() {
        state = DeskState(link = ready, myName = "DESKTOP-4F2K", people = listOf(Person("liv", "Galaxy S25 FE")))
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test", glass = false) } }
        click("Settings")
        done.clear()
        fun type(who: String, name: String) {
            rule.onNodeWithContentDescription("Name of $who").performScrollTo().performTextReplacement(name)
            rule.mainClock.advanceTimeBy(1_000)
            rule.waitForIdle()
        }
        click("This PC")
        done.clear()
        type("this device", "Desktop")
        assertEquals(listOf("call null Desktop"), done)
        click("Back")
        click("Devices")
        click("Galaxy S25 FE")
        state = state.copy(myName = "Desktop")
        done.clear()
        type("Galaxy S25 FE", "")
        assertEquals("not while it's being typed", emptyList<String>(), done)
        click("Back")
        assertEquals("left empty, it's called what it calls itself", listOf("call liv "), done)
    }

    @Test fun `pairing with someone far away`() {
        state = DeskState(farPossible = true)
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test", glass = false) } }
        click("Settings")
        click("Pair a device")
        rule.onNodeWithText("Pair far away").performScrollTo()
        expect("meet", "Pair far away")
        state = DeskState(farPossible = true, meet = app.filex.Meet("7K2M-9XQP-4TRD-H8WN"))
        expect("copy 7K2M-9XQP-4TRD-H8WN", "Copy")
        rule.onNodeWithText("Copied").assertExists()
        rule.onNodeWithText("Connect").assertDoesNotExist()
        rule.onNodeWithContentDescription("Their code").performTextInput("something")
        expect("enter something", "Connect")
        rule.onNodeWithText("That isn't the whole code from their screen.").assertExists()
        expect("stop meeting", "Cancel")
        state = DeskState(farPossible = true, meet = app.filex.Meet("7K2M-9XQP-4TRD-H8WN", link = LinkState.Code("482913", false)))
        rule.onNodeWithText("482 913").assertExists()
        expect("code true", "Yes, it's the same")
        expect("code false", "No")
        state = DeskState(farPossible = true, meet = app.filex.Meet("7K2M-9XQP-4TRD-H8WN", over = true))
        expect("meet", "New code")
    }

    @Test fun `someone far away is asked, asks, and can be taken back`() {
        val nick = Person("nick", "Nick", -1, LinkState.Ready("Nick", true))
        val laptop = Device(2, LinkState.Ready("Laptop", true), "laptop", computer = true)
        state = DeskState(link = laptop.link, devices = listOf(laptop), people = listOf(nick), files = listOf(file))
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test", glass = false) } }
        expect("aim -1", "Nick")
        expect("aim 2", "Laptop")
        state = state.copy(to = -1)
        rule.onNodeWithText("They're asked first.").assertExists()
        expect("send", "Send")
        expect("aim null", "Back")
        state = DeskState(link = laptop.link, devices = listOf(laptop), people = listOf(nick.copy(waiting = 3, asked = true)))
        rule.onNodeWithText("Waiting for a yes").assertExists()
        expect("back -1", "Cancel")
        state = DeskState(people = listOf(nick), guests = mapOf(-1 to Guest(Ask(2, 9_000_000))))
        rule.onNodeWithText("From Nick").assertExists()
        expect("answer true", "Accept")
        expect("answer false", "No thanks")
        state = DeskState(pairingPc = true)
        expect("stop pairing", "Not now")
    }

    @Test fun `what didn't make it goes again, and quitting is asked about`() {
        val left = Progress(true, 3, 9_000_000, 2, 1, 9_000_000, Outcome.DONE)
        val nick = Person("nick", "Nick", -1, LinkState.Ready("Nick", true), waiting = 1, stuck = left)
        state = DeskState(people = listOf(nick), via = -1, progress = left)
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test", glass = false) } }
        rule.onNodeWithText("Try again and only that one goes.").assertExists()
        expect("again -1", "Try again")
        expect("finish", "Not now")
        state = state.copy(progress = null)
        rule.onNodeWithText("Didn't get there").assertExists()
        expect("again -1", "Try again")
        expect("back -1", "Cancel")
        state = DeskState(people = listOf(nick), via = -1, progress = left.copy(outcome = Outcome.RUNNING), quitting = true)
        rule.onNodeWithText("The rest goes when Filex is open again.").assertExists()
        expect("keep going", "Keep going")
        expect("quit", "Quit anyway")
        state = state.copy(quitting = false)
        expect("cancel", "Cancel")
    }

    @Test fun `glass is as easy to click, and can be turned off`() {
        state = DeskState(link = ready)
        rule.setContent { Box(Modifier.requiredSize(320.dp, 520.dp)) { DeskScreen(state, act, version = "test") } }
        expect("choose", "Choose files")
        click("Settings")
        click("Look")
        rule.onNodeWithText("Solid").performScrollTo()
        expect("glass false", "Solid")
        click("Glass")
        assertEquals("glass true", done.last())
        click("Done")
        state = DeskState(link = ready, files = listOf(file), flashes = 1)
        expect("send", "Send")
    }

    private fun see() = rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test", glass = false) } }
    private val crowd = listOf("Phone", "Laptop", "Nick's S23", "Nick's tablet", "Liv", "Poppy", "Tabitha").mapIndexed { i, n -> Person("p$i", n, -1 - i, LinkState.Ready(n, true)) }

    /** In a window that's really drawn, because the circles grow, and the clock above doesn't let them do that here. */
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun `a circle for a person leads to their devices and back`() {
        val aimed = ArrayList<Int?>()
        val people = DeskState(link = LinkState.Searching, people = crowd, files = listOf(file), front = app.filex.Front().own("p2", "Nick").own("p3", "Nick").let { it.pin(it.key("p2"), true) })
        fun <T> on(f: () -> T): T { var r: T? = null; javax.swing.SwingUtilities.invokeAndWait { r = f() }; @Suppress("UNCHECKED_CAST") return r as T }
        val scene = on {
            androidx.compose.ui.ImageComposeScene(480, 760, androidx.compose.ui.unit.Density(1f), coroutineContext = kotlinx.coroutines.Dispatchers.Main) {
                DeskScreen(people, DeskActions(aim = { aimed += it }), glass = false)
            }
        }
        var time = 0L
        fun run(ms: Int) = repeat(ms / 20) { time += 20_000_000; on { scene.render(time) }; Thread.sleep(3) }
        fun tap(x: Float, y: Float) {
            for (what in listOf(androidx.compose.ui.input.pointer.PointerEventType.Move, androidx.compose.ui.input.pointer.PointerEventType.Press, androidx.compose.ui.input.pointer.PointerEventType.Release)) {
                on { scene.sendPointerEvent(what, androidx.compose.ui.geometry.Offset(x, y)) }
                run(60)
            }
            run(900)
        }
        run(1_500)
        tap(90f, 110f)
        assertEquals("only opens", emptyList<Int?>(), aimed)
        tap(315f, 145f)
        assertEquals("the tablet", listOf<Int?>(-4), aimed)
        // The button at the top.
        tap(62f, 36f)
        tap(240f, 110f)
        assertEquals("and back, where the next one is the phone", listOf<Int?>(-4, -1), aimed)
        on { scene.close() }
    }

    @Test fun `people share a circle, everyone else is one click away, and the code is there`() {
        state = DeskState(link = LinkState.Searching, people = crowd, files = listOf(file), front = app.filex.Front().own("p2", "Nick").own("p3", "Nick").let { it.pin(it.key("p2"), true) })
        see()
        rule.onNodeWithText("Tabitha").assertDoesNotExist()
        rule.onNodeWithText("Nick's S23").assertDoesNotExist()
        expect("aim -1", "Phone")
        click("Everyone else")
        node("Tabitha").performScrollTo()
        expect("aim -7", "Tabitha")
        expect("hand false", "QR code")
        state = state.copy(hand = app.filex.Handing("http://192.168.1.2:5000/0123456789abcdef0123456789abcdef", 1, others = true))
        rule.waitForIdle()
        rule.onNodeWithText("Scan to get 1 file").assertExists()
        expect("hand true", "Use my other network")
        expect("unhand", "Done")
        // With only one around, there's still a way to the code.
        state = DeskState(link = LinkState.Searching, people = crowd.take(1), files = listOf(file))
        expect("aim null", "Back")
        state = state.copy(open = true)
        rule.waitForIdle()
        expect("hand false", "QR code")
    }

    @Test fun `who has a circle and whose a device is can be changed, and one device forgotten`() {
        state = DeskState(link = LinkState.Searching, people = crowd)
        see()
        click("Settings")
        click("Devices")
        click("Send screen")
        for (n in listOf("Phone", "Laptop", "Liv", "Poppy", "Tabitha")) { node(n).performScrollTo(); click(n) }
        assertEquals("only four", listOf("p0", "p1", "p4", "p5"), state.front.pins)
        node("QR code").performScrollTo()
        click("QR code")
        assertEquals(false, state.front.code)
        click("Back")
        node("Poppy").performScrollTo()
        click("Poppy")
        click("Me")
        assertEquals(mapOf("p5" to "Me"), state.front.owners)
        rule.onNodeWithContentDescription("Whose Poppy is").performScrollTo().performTextReplacement("Nick")
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals("Nick", state.front.owners["p5"])
        node("Forget this device").performScrollTo()
        click("Forget this device")
        done.clear()
        node("Keep it").performScrollTo()
        click("Keep it")
        assertEquals("not before it's sure", emptyList<String>(), done)
        click("Forget this device")
        node("Forget Poppy").performScrollTo()
        expect("forget p5", "Forget Poppy")
        state = state.copy(people = crowd.filter { it.peer != "p5" })
        rule.waitForIdle()
        rule.onNodeWithText("Pair another device").assertExists()
    }

    @Test fun `folders are shared with those who may, and files picked from theirs`() {
        val music = app.filex.core.Shared("m", "Music")
        state = DeskState(link = ready, people = crowd.take(2))
        see()
        rule.onNodeWithText("Get files").assertDoesNotExist()
        click("Settings")
        click("Shared folders")
        rule.onNodeWithText("Who can get files from here").assertDoesNotExist()
        expect("share", "Share a folder")
        state = state.copy(shared = listOf(music to "E:/FLACs"))
        rule.waitForIdle()
        expect("may p0 true", "Phone")
        expect("unshare m", "Remove")
        click("Done")
        state = state.copy(offers = mapOf("p0" to listOf(music)))
        rule.waitForIdle()
        expect("open p0", "Get files")
        state = state.copy(offers = mapOf("p0" to listOf(music), "p1" to listOf(music)))
        rule.waitForIdle()
        click("Get files")
        expect("open p1", "Laptop")
        val b = app.filex.core.Browse("p1", "Laptop", listOf(music), music, listOf("Bibio"))
        state = state.copy(browse = b)
        rule.waitForIdle()
        rule.onNodeWithText("Looking").assertExists()
        state = state.copy(browse = b.copy(entries = listOf(app.filex.core.Entry("Disc", folder = true), app.filex.core.Entry("a.flac", 4_000, 1_000), app.filex.core.Entry("b.flac", 4_000, 2_000))))
        rule.waitForIdle()
        expect("enter Disc", "Disc")
        expect("pick a.flac", "a.flac")
        rule.onNodeWithContentDescription("Pick Disc").performClick()
        assertEquals("pick Disc", done.last())
        click("Newest first")
        rule.onNodeWithText("Sort by name").assertExists()
        expect("get back", "Back")
        state = state.copy(browse = state.browse!!.copy(picked = setOf("Disc", "a.flac")))
        rule.waitForIdle()
        expect("get", "Get 2")
        state = state.copy(browse = b.copy(entries = emptyList(), problem = "It didn't answer"))
        rule.waitForIdle()
        rule.onNodeWithText("It didn't answer").assertExists()
        state = state.copy(browse = b.copy(entries = listOf(app.filex.core.Entry("a.flac", 4_000)), picked = setOf("a.flac")))
        rule.waitForIdle()
        rule.onNodeWithText("Goes to", substring = true).assertDoesNotExist()
        state = state.copy(browse = state.browse!!.copy(spots = listOf(app.filex.core.Spot("", "Downloads"), app.filex.core.Spot("t", "Trip")), into = "t"))
        rule.waitForIdle()
        click("Goes to Trip")
        rule.onNodeWithText("Into which folder?").assertExists()
        expect("[a.flac] to ", "Downloads")
        rule.onNodeWithText("Get 1").assertExists()
        expect("get close", "Cancel")
        rule.onNodeWithText("Choose files").assertExists()
    }

    @Test fun `there's a way back from every step`() {
        val laptop = Device(1, ready, "laptop", computer = true)
        val phone = Device(2, LinkState.Ready("Oppo", true), "oppo")
        val ways = app.filex.WaysBack()
        val spots = mapOf("laptop" to listOf(app.filex.core.Spot("", "Downloads"), app.filex.core.Spot("t", "Trip")))
        val start = DeskState(link = ready, devices = listOf(laptop, phone), files = listOf(file), spots = spots)
        state = start
        rule.setContent { Box(Modifier.requiredSize(480.dp, 760.dp)) { DeskScreen(state, act, version = "test", glass = false, ways = ways) } }
        fun esc(what: String?) { done.clear(); rule.runOnUiThread { ways.go() }; rule.waitForIdle(); assertEquals(listOfNotNull(what), done) }
        // Who it's for.
        expect("clear", "Back")
        esc("clear")
        // Which folder. That used to be the one without a way out.
        state = start.copy(to = 1, toPeer = "laptop")
        rule.waitForIdle()
        rule.onNodeWithText("Where on ${ready.name}?").assertExists()
        expect("aim null", "Back")
        esc("aim null")
        // Ready to send. That's after the folder, and then it's that one's turn.
        state = state.copy(settled = true)
        rule.waitForIdle()
        expect("settled false", "Back")
        state = state.copy(settled = false)
        rule.waitForIdle()
        expect("aim null", "Back")
        // Only having another look at the folder leaves it as it was.
        state = state.copy(settled = true, put = mapOf(file.ref to "t"))
        rule.waitForIdle()
        expect("settled false", "Goes to Trip")
        state = state.copy(settled = false)
        rule.waitForIdle()
        expect("settled true", "Back")
        // Nothing stops without a question.
        state = state.copy(settled = true, via = 1, progress = Progress(true, 1, 4_000))
        rule.waitForIdle()
        done.clear()
        click("Back")
        rule.onNodeWithText("Stop sending?").assertExists()
        click("Keep going")
        rule.onNodeWithText("Stop sending?").assertDoesNotExist()
        esc(null)
        rule.onNodeWithText("Stop sending?").assertExists()
        expect("cancel", "Stop and go back")
        done.clear()
        state = state.copy(progress = Progress(true, 1, 4_000, outcome = Outcome.CANCELLED))
        rule.waitForIdle()
        assertEquals("it doesn't say what the person knows", listOf("finish"), done)
        for (s in listOf(Progress(true, 1, 4_000, 1, outcome = Outcome.DONE), Progress(true, 1, 4_000, 0, 1, outcome = Outcome.DONE), Progress(false, 1, 4_000, 1, outcome = Outcome.DONE))) {
            state = start.copy(progress = s)
            rule.waitForIdle()
            expect("finish", "Back")
        }
        // Settings, one page at a time, and then nothing more.
        state = DeskState(link = ready)
        rule.waitForIdle()
        click("Settings"); click("Look")
        esc(null)
        rule.onNodeWithText("This PC").assertExists()
        esc(null)
        rule.onNodeWithText("This PC").assertDoesNotExist()
        rule.runOnUiThread { assertEquals(false, ways.go()) }
        // What goes next has the same steps.
        state = start.copy(progress = Progress(true, 1, 4_000), next = app.filex.Next(listOf(file), start.targets[0]))
        rule.waitForIdle()
        esc("unpick")
        state = state.copy(next = app.filex.Next(listOf(file)))
        rule.waitForIdle()
        esc("clear next")
    }

    @Test fun `folders can be watched`() {
        val w = app.filex.core.Watch("w", "FLACs", "E:/FLACs")
        state = DeskState(link = ready, devices = listOf(Device(1, ready, "p0")), people = crowd.take(2), spots = mapOf("p0" to listOf(app.filex.core.Spot("", "Downloads"), app.filex.core.Spot("m", "Music"))), places = listOf(Place(app.filex.core.Spot("t", "Trip"), File("Trip"))))
        see()
        click("Settings")
        click("Watched folders")
        expect("watch", "Watch a folder")
        // It opens by itself, because it isn't clear yet where it goes.
        state = state.copy(watches = listOf(w))
        rule.waitForIdle()
        rule.onNodeWithText("Choose where it goes").assertExists()
        rule.onNodeWithText("Copy what's there now").assertDoesNotExist()
        expect("set p0  false true", "Phone")
        state = state.copy(watches = listOf(w.copy(peer = "p0")), watched = mapOf("w" to app.filex.core.Watched(waiting = 3)))
        rule.waitForIdle()
        rule.onNodeWithText("3 waiting").assertExists()
        expect("set p0 m false true", "Music")
        expect("set p0  true true", "Far away too")
        expect("set p0  false false", "3 waiting")
        done.clear()
        node("Copy what's there now").performScrollTo(); click("Copy what's there now")
        assertEquals("not at once", emptyList<String>(), done)
        node("Copy everything").performScrollTo()
        expect("all of w", "Copy everything")
        state = state.copy(watches = listOf(w.copy(peer = "p0", spot = "gone")))
        rule.waitForIdle()
        rule.onNodeWithText("Its folder on Phone is gone").assertExists()
        node("Stop watching").performScrollTo()
        expect("unwatch w", "Stop watching")
        click("Back")
        click("Saving files")
        rule.onNodeWithText("Files you get from others go into").assertExists()
        click("Trip")
        assertEquals("usually t", done.last())
    }
}

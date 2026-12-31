package app.filex

import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import app.filex.core.Ask
import app.filex.core.FOLDER
import app.filex.core.Kept
import app.filex.core.LinkState
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Part
import app.filex.core.Progress
import app.filex.core.Recent
import app.filex.core.Spot
import app.filex.core.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

val ready = LinkState.Ready("Galaxy S25 FE", fast = true)
val picked = listOf("IMG_2026.jpg" to "image/jpeg", "Holocene.flac" to "audio/flac", "Christmas menu.pdf" to "application/pdf")
    .map { (n, m) -> OutFile(n, n, m, 4_000_000) }
val stage = Stage(3, 12_000_000, picked.map { Stage.Item(it.name, it.mime) }, Glows.getValue("Ocean").map { it.value.shr(32).toInt() })
private val running = Progress(true, 3, 12_000_000, 1, 0, 5_000_000)

val desks = listOf(Computer(1, LinkState.Ready("Desktop", true)), Computer(2, LinkState.Ready("Laptop", true)))

val album = List(12) { OutFile("song$it", "$it.flac", "audio/flac", 34_000_000, "Holocene", true) }
val trip = List(48) { OutFile("trip$it", "IMG_$it.jpg", "image/jpeg", 6_000_000, "Lake District") }
private val arrived = album.map { Received(Uri.EMPTY, it.name, it.mime, it.dir, "Music/Filex", Kind.MUSIC) }
private val albumDone = Progress(false, 12, 412_000_000, 12, 0, 412_000_000, Outcome.DONE)

val family = listOf(Person("dad", "Dad", -2), Person("liv", "Galaxy S25 FE"), Person("mum", "Mum", -1, LinkState.Ready("Mum", true)))

private val crew = listOf("Liv", "Nick", "Sam").mapIndexed { i, n -> Friend(n, n, i + 1, LinkState.Ready(n, true)) }
private val toDesktop = UiState(
    pcs = listOf(desks[0].copy(peer = "d")), hasPc = true, files = picked, armed = true, via = desks[0].id,
    spots = mapOf("d" to listOf(Spot("", "Filex"), Spot("1", "Memories"), Spot("2", "Uni work"))), put = picked.associate { it.ref to "1" },
)
val states = mapOf(
    "01-permission" to UiState(allowed = false),
    "02-pairing" to UiState(link = LinkState.Searching, pairing = true),
    "03-code" to UiState(link = LinkState.Code("482193", false), pairing = true),
    "04-idle" to UiState(link = ready),
    "05-chosen" to UiState(link = ready, files = picked),
    "30-gathering" to UiState(files = picked, gathering = true, friends = crew),
    "31-sharing" to UiState(files = picked, gathering = true, friends = crew.map { it.copy(progress = running) }, speed = 60_000_000),
    "32-shared" to UiState(files = picked, gathering = true, friends = crew.map { it.copy(progress = running.copy(outcome = Outcome.DONE)) }),
    "06-armed" to UiState(link = ready, files = picked, armed = true),
    "07-peer" to UiState(link = ready, peer = stage),
    "08-sending" to UiState(link = ready, files = picked, progress = running, speed = 31_000_000),
    "09-getting" to UiState(link = ready, peer = stage, progress = running.copy(sending = false), speed = 31_000_000),
    "10-sent" to UiState(link = ready, progress = running.copy(outcome = Outcome.DONE, doneFiles = 3)),
    "11-got" to UiState(
        link = ready, peer = stage, received = picked.map { Received(Uri.EMPTY, it.name, it.mime) },
        progress = running.copy(sending = false, outcome = Outcome.DONE, doneFiles = 3, doneBytes = 12_000_000),
    ),
    "12-lost" to UiState(link = ready, files = picked, progress = running.copy(outcome = Outcome.LOST)),
    "14-pair-computer" to UiState(link = ready, pairingPc = true, address = "192.168.1.23"),
    "15-computers" to UiState(pcs = desks, hasPc = true),
    "16-everyone" to UiState(link = ready, pcs = desks, hasPc = true, files = picked),
    "13-full" to UiState(link = ready, files = picked, progress = running.copy(outcome = Outcome.NO_ROOM, needed = 3_200_000_000)),
    "17-folders" to UiState(link = ready, files = album + trip),
    "18-album" to UiState(link = ready, files = album, armed = true),
    "19-album-coming" to UiState(link = ready, peer = Stage(12, 412_000_000, listOf(Stage.Item("Holocene", FOLDER, 12)), stage.glow)),
    "20-album-here" to UiState(link = ready, peer = Stage(12, 412_000_000, listOf(Stage.Item("Holocene", FOLDER, 12)), stage.glow), received = arrived, progress = albumDone),
    "21-album-moved" to UiState(link = ready, received = arrived, moved = Moved(Uri.EMPTY, "Music/Albums", Kind.MUSIC), progress = albumDone),
    "23-far-chosen" to UiState(link = LinkState.Searching, files = album, people = family),
    "24-far-waiting" to UiState(link = ready, nearby = "liv", people = family.map { if (it.peer == "mum") it.copy(waiting = 12) else it }),
    "25-far-asked" to UiState(link = LinkState.Searching, people = family, guests = mapOf(-1 to Guest(Ask(3, 12_300_000), stage))),
    "26-far-got-rest" to UiState(
        link = LinkState.Searching, people = family, via = -1, peer = Stage(12, 412_000_000, listOf(Stage.Item("Holocene", FOLDER, 12)), stage.glow),
        received = arrived, progress = albumDone.copy(count = 4, doneFiles = 4, again = true),
    ),
    "27-far-stuck" to UiState(
        link = LinkState.Searching, people = family.map { if (it.peer == "mum") it.copy(waiting = 1, stuck = running.copy(outcome = Outcome.DONE, failedFiles = 1)) else it }, via = -1,
        progress = running.copy(outcome = Outcome.DONE, doneFiles = 2, failedFiles = 1),
    ),
    "28-far-later" to UiState(
        link = ready, nearby = "liv", trouble = Trouble.CLOCK, tor = 40,
        people = family.map { if (it.peer == "mum") it.copy(waiting = 1, stuck = running.copy(outcome = Outcome.NO_ROOM)) else if (it.peer == "dad") it.copy(waiting = 2) else it },
    ),
    "29-places" to toDesktop,
    "31-into-folders" to toDesktop.copy(armed = false, settled = true, speed = 41_000_000, progress = Progress(true, 3, 30_000_000, 2, doneBytes = 24_000_000, parts = listOf(Part("1", "image", 2, 20_000_000, 2, 20_000_000), Part("", "", 1, 10_000_000, 0, 4_000_000)), now = 1)),
    "32-from-folders" to UiState(
        pcs = listOf(desks[0]), hasPc = true, via = desks[0].id, peer = stage, places = mapOf(Kind.MUSIC to "Music/Albums"), speed = 41_000_000,
        progress = Progress(false, 5, 50_000_000, 4, doneBytes = 38_000_000, parts = listOf(Part("", "audio", 3, 30_000_000, 3, 30_000_000), Part("", "image", 2, 20_000_000, 1, 8_000_000)), now = 1),
    ),
    "30-recent" to UiState(link = ready, pcs = listOf(desks[0]), hasPc = true, recent = listOf(
        Recent("Desktop", 1_000, listOf(Kept("content://a", "Filex-0.6.60.apk"))), Recent("Liv", 500, List(3) { Kept("content://$it", "$it.flac", "audio/flac", "Holocene", "Music/Filex") }),
    )),
    "22-connecting-wifi" to UiState(link = LinkState.Ready("Galaxy S25 FE", fast = false, joining = true), files = picked, progress = running.copy(doneFiles = 0, doneBytes = 0)),
)

/** Draws every state of the screen into app/build/screens, and checks the main gestures. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class ScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun `every state draws`() {
        var state by mutableStateOf(UiState())
        rule.setContent { FilexScreen(state, Actions()) }
        val out = File("build/screens").apply { mkdirs() }
        for (mode in listOf(Mode.LIGHT, Mode.DARK)) for ((name, s) in states) {
            state = s.copy(look = Look(mode = mode))
            rule.waitForIdle()
            val view = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            rule.runOnUiThread { view.draw(Canvas(bitmap)) }
            File(out, "$name-${mode.name.lowercase()}.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun `every page of the settings draws`() {
        var look by mutableStateOf(Look())
        var page by mutableStateOf<String?>(null)
        val s = UiState(people = family, hasPc = true, myName = "Oppo", version = "0.6")
        rule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(LocalTone provides if (look.mode == Mode.DARK) Dark else Light, LocalClock provides rememberClock(false), LocalGlassy provides true, LocalLight provides look.colors) {
                Room(look.colors, androidx.compose.ui.Modifier) { androidx.compose.runtime.key(page) { SettingsContent(s.copy(look = look), Actions(), page) } }
            }
        }
        val out = File("build/screens").apply { mkdirs() }
        for (mode in listOf(Mode.LIGHT, Mode.DARK)) for ((n, p) in listOf(null, Page.DEVICES, Page.FRONT, Page.SHARED, Page.WATCHES, Page.DEVICE + "mum", Page.SAVING, Page.FAR, Page.COMPUTERS, Page.HERE, Page.LOOK, Page.PAIRING, Page.FOLDER + Kind.MUSIC).withIndex()) {
            look = Look(mode = mode)
            page = p
            rule.waitForIdle()
            val view = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            rule.runOnUiThread { view.draw(Canvas(bitmap)) }
            File(out, "s$n-settings-${mode.name.lowercase()}.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun `a swipe sends, and a short one doesn't`() {
        var sent = 0
        val places = ArrayList<Float>()
        rule.setContent { FilexScreen(states.getValue("06-armed"), Actions(send = { sent++ }, drag = { places += it })) }
        rule.waitForIdle()
        fun swipe(by: Float) = rule.onRoot().performTouchInput {
            down(Offset(centerX, height * 0.5f))
            repeat(10) { moveBy(Offset(0f, -height * by / 10), 40) }
            repeat(4) { move(100) }
            up()
        }
        swipe(0.08f)
        rule.waitForIdle()
        assertEquals(0, sent)
        swipe(0.30f)
        rule.waitForIdle()
        assertEquals(1, sent)
        assertTrue("the pile left through the top", places.last() < -100f)
    }

    @Test fun `several phones get one swipe, and a tap leaves someone out`() {
        var state by mutableStateOf(states.getValue("05-chosen"))
        val taps = ArrayList<String>()
        var sent = 0
        rule.setContent { FilexScreen(state, Actions(gather = { taps += "gather" }, tap = { taps += it }, send = { sent++ })) }
        rule.onNodeWithText("Several phones").performClick()
        val there = LinkState.Ready("x", true)
        state = state.copy(gathering = true)
        rule.onNodeWithText("Ask your friends to open Filex nearby.").assertExists()
        fun swipe() = rule.onRoot().performTouchInput {
            down(Offset(centerX, height * 0.55f))
            repeat(10) { moveBy(Offset(0f, -height * 0.03f), 40) }
            repeat(4) { move(100) }
            up()
        }
        swipe()
        rule.waitForIdle()
        assertEquals("nobody to send to", 0, sent)
        state = state.copy(friends = listOf(Friend("liv", "Liv", 1, there), Friend("nick", "Nick", 2, there, out = true)))
        rule.waitForIdle()
        rule.onNodeWithText("Nick").performClick()
        assertEquals(listOf("gather", "nick"), taps)
        swipe()
        rule.waitForIdle()
        assertEquals(1, sent)
    }

    /** Shots that are 100 minutes apart, the latest first. Every fifth one is a video. */
    private fun shots(count: Int) = List(count) { i ->
        Shot(i + 1L, Uri.parse("content://media/external/images/media/${i + 1}"), "${i % 3}", listOf("Camera", "Screenshots", "WhatsApp Images")[i % 3], 1_798_000_000_000 - i * 6_000_000L, if (i % 5 == 4) 83_000L else null)
    }

    @Test fun `photos are picked with a tap, or by holding and dragging over them`() {
        val all = shots(300)
        val done = ArrayList<String>()
        var state by mutableStateOf(states.getValue("04-idle").copy(gallery = Gallery(null)))
        rule.setContent {
            FilexScreen(state, Actions(addShots = { done += it.joinToString { u -> u.lastPathSegment!! } }, closeGallery = { done += "closed" }, morePhotos = { done += "more" }))
        }
        fun tile(id: Int) = rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Photo", substring = true) or androidx.compose.ui.test.hasContentDescription("Video", substring = true))[id - 1]
        fun add(vararg ids: Int) { rule.onNodeWithText("Add ${ids.size}").performClick(); assertEquals(ids.joinToString(), done.removeAt(done.lastIndex)) }
        rule.onNodeWithText("There are no photos here yet").assertDoesNotExist()
        state = state.copy(gallery = Gallery(all))
        rule.waitForIdle()
        rule.onNodeWithText("Show more").assertDoesNotExist()
        tile(2).performClick()
        tile(5).performClick()
        tile(1).performClick()
        tile(1).performClick()
        add(2, 5)
        // Over one that's picked already, and back a bit.
        val at = listOf(4, 9, 8).map { tile(it).fetchSemanticsNode().boundsInRoot.center }
        fun sweep() = rule.onRoot().performTouchInput {
            down(at[0]); advanceEventTime(700); move()
            for (to in at.drop(1)) for (n in 1..8) { moveTo(androidx.compose.ui.geometry.lerp(currentPosition()!!, to, n / 8f), 16) }
            up()
        }
        sweep()
        rule.waitForIdle()
        add(2, 4, 5, 6, 7, 8)
        // The same again from one that's picked takes them back.
        sweep()
        rule.waitForIdle()
        add(2)
        // They stay picked in another album, which shows only its own.
        rule.onNodeWithText("Screenshots").performClick()
        rule.waitForIdle()
        tile(2).performClick()
        add(2, 5)
        // Holding still picks only that one, and letting go doesn't undo it.
        rule.onNodeWithText("All").performClick()
        rule.waitForIdle()
        rule.onRoot().performTouchInput { down(at[1]); advanceEventTime(700); move(); advanceEventTime(200); up() }
        rule.waitForIdle()
        add(2, 5, 9)
        // Scrolling doesn't pick anything.
        rule.onRoot().performTouchInput { swipeUp(at[1].y, at[0].y - 300) }
        rule.waitForIdle()
        add(2, 5, 9)
        // One of them is gone, and now only some may be seen.
        state = state.copy(gallery = Gallery(all.filter { it.id != 5L }, some = true))
        rule.waitForIdle()
        add(2, 9)
        rule.onNodeWithText("Show more").performClick()
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(listOf("more", "closed"), done)
        state = state.copy(gallery = Gallery(emptyList()))
        rule.onNodeWithText("There are no photos here yet").assertExists()
        // Someone has a question.
        state = states.getValue("25-far-asked").copy(gallery = Gallery(all))
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithText("Photos").assertDoesNotExist()
    }

    @Test fun `there's something to paste, and text that arrived can be copied`() {
        val done = ArrayList<String>()
        var state by mutableStateOf(states.getValue("04-idle"))
        rule.setContent { FilexScreen(state, Actions(paste = { done += "paste" }, copyText = { done += "copy ${it.name}"; it.name != "long.txt" }, open = { done += "open ${it.name}" })) }
        rule.onNodeWithText("Paste").assertDoesNotExist()
        state = state.copy(pastes = true)
        rule.onNodeWithText("Paste").performClick()
        state = states.getValue("11-got").copy(received = listOf(Received(Uri.EMPTY, "bbc.co.uk.txt", "text/plain")))
        rule.onNodeWithText("Copy").performClick()
        rule.onNodeWithText("Copied").assertExists()
        rule.onNodeWithText("Open").performClick()
        assertEquals(listOf("paste", "copy bbc.co.uk.txt", "open bbc.co.uk.txt"), done)
        state = state.copy(received = listOf(Received(Uri.EMPTY, "a.pdf", "application/pdf")))
        rule.onNodeWithText("Copy").assertDoesNotExist()
    }

    @Test fun `an app that arrived can be installed`() {
        val opened = ArrayList<String>()
        val app = Received(Uri.EMPTY, "Filex.apk", "application/octet-stream")
        rule.setContent { FilexScreen(states.getValue("11-got").copy(received = listOf(app)), Actions(open = { opened += it.name })) }
        rule.onNodeWithText("Install").performClick()
        assertEquals(listOf("Filex.apk"), opened)
    }

    @Test fun `an album that arrived can be moved, and the next ones follow by themselves`() {
        val done = ArrayList<String>()
        var state by mutableStateOf(states.getValue("20-album-here"))
        rule.setContent { FilexScreen(state, Actions(move = { done += "move" }, alwaysThere = { done += "always" }, open = { done += it.name }, finish = { done += "finish" })) }
        rule.onNodeWithText("Saved in Music/Filex.").assertExists()
        rule.onNodeWithText("Show").performClick()
        rule.onNodeWithText("Hide").assertExists()
        rule.onNodeWithText("Move to another folder").performClick()
        state = states.getValue("21-album-moved")
        rule.onNodeWithText("Always save music there").performClick()
        state = state.copy(moved = state.moved!!.copy(always = true))
        rule.onNodeWithText("Always save music there").assertDoesNotExist()
        rule.onNodeWithText("Done").performClick()
        assertEquals(listOf("move", "always", "finish"), done)
    }

    @Test fun `folders can be chosen for sending and for saving`() {
        val done = ArrayList<String>()
        var settings by mutableStateOf(false)
        val act = Actions(pickFolder = { done += "send" }, pickPlace = { done += "$it" }, resetPlace = { done += "reset $it" }, setTwice = { kind, what -> done += "$kind $what" })
        rule.setContent {
            if (settings) SettingsContent(UiState(places = mapOf(Kind.MUSIC to "Music/Albums")), act, Page.SAVING) else FilexScreen(UiState(link = ready), act)
        }
        rule.onNodeWithText("Folder").performClick()
        settings = true
        rule.onNodeWithText("Music/Albums").performScrollTo().performClick()
        rule.onNodeWithText("Music/Albums").performScrollTo().performClick()
        rule.onNodeWithText("Reset").performScrollTo().performClick()
        rule.onNodeWithText("Skip it").performScrollTo().performClick()
        rule.onNodeWithText("Back").performClick()
        rule.onNodeWithText("Files and folders").performScrollTo().performClick()
        rule.onNodeWithText("Change").performScrollTo().performClick()
        assertEquals(listOf("send", "MUSIC", "reset MUSIC", "MUSIC SKIP", "FILES"), done)
    }

    @Test fun `files can go to someone far away, and wait there`() {
        val done = ArrayList<String>()
        var state by mutableStateOf(states.getValue("23-far-chosen"))
        rule.setContent { FilexScreen(state, Actions(armPc = { done += "to $it" }, takeBack = { done += "back $it" })) }
        rule.onNodeWithText("Mum").performClick()
        rule.onNodeWithText("Dad").performClick()
        state = states.getValue("24-far-waiting")
        rule.onNodeWithText("12 files for Mum").assertExists()
        rule.onNodeWithText("Getting ready").assertExists()
        state = state.copy(people = state.people.map { it.copy(link = LinkState.Searching) }, tor = 45)
        rule.onNodeWithText("Connecting to Tor, 45%").assertExists()
        state = state.copy(tor = 100)
        rule.onNodeWithText("Looking for their phone").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        state = state.copy(files = album, people = state.people.filter { it.peer != "dad" })
        rule.onNodeWithText("Mum").performClick()
        assertEquals(listOf("to -1", "to -2", "back -1", "to -1"), done)
    }

    @Test fun `what arrived lately can be opened, and found in its folder`() {
        val done = ArrayList<String>()
        rule.setContent { FilexScreen(states.getValue("30-recent"), Actions(openRecent = { done += "open ${it.name}"; GONE.takeIf { _ -> it.name == "1.flac" } }, showRecent = { done += "show ${it.name}"; null }, clearRecent = { done += "clear" })) }
        rule.onNodeWithText("Recent").performClick()
        rule.onNodeWithText("Install").performClick()
        // The first one is for sending a folder, on the screen behind it.
        rule.onAllNodesWithText("Folder")[2].performClick()
        rule.onNodeWithText("Holocene, 3 files").performClick()
        rule.onNodeWithText("1.flac").performClick()
        rule.onNodeWithText(GONE).assertExists()
        rule.onNodeWithText("Clear this list").performClick()
        assertEquals(listOf("open Filex-0.6.60.apk", "show 0.flac", "open 1.flac", "clear"), done)
    }

    @Test fun `picking a computer asks which folder the files go to`() {
        val done = ArrayList<String>()
        var state by mutableStateOf(toDesktop)
        rule.setContent { FilexScreen(state, Actions(putIn = { some, spot -> done += "${some.size} into $spot" }, settle = { done += "settled $it"; state = state.copy(settled = it) })) }
        rule.onNodeWithText("Where on Desktop?").assertExists()
        rule.onNodeWithText("Uni work").performClick()
        rule.waitForIdle()
        assertEquals(listOf("${picked.size} into 2", "settled true"), done)
        rule.onNodeWithText("Where on Desktop?").assertDoesNotExist()
        rule.onNodeWithText("Goes to Memories").performClick()
        rule.onNodeWithText("Where on Desktop?").assertExists()
        // Nothing to choose where none are offered.
        state = state.copy(spots = mapOf("d" to listOf(Spot("", "Filex"))), settled = false)
        rule.waitForIdle()
        rule.onNodeWithText("Where on Desktop?").assertDoesNotExist()
        rule.onNodeWithText("Goes to", substring = true).assertDoesNotExist()
    }

    @Test fun `it shows which folders the files are going into`() {
        var state by mutableStateOf(states.getValue("31-into-folders"))
        rule.setContent { FilexScreen(state, Actions()) }
        for (text in listOf("Memories", "2 files", "Filex", "0 of 1")) rule.onNodeWithText(text).assertExists()
        assertEquals("Desktop has all 3 files, in Memories and Filex.", state.copy(progress = state.progress!!.copy(outcome = Outcome.DONE, doneFiles = 3)).words().second)
        // What arrives here goes by what it is.
        state = states.getValue("32-from-folders")
        rule.waitForIdle()
        for (text in listOf("Pictures", "Albums", "1 of 2", "3 files")) rule.onNodeWithText(text).assertExists()
    }

    @Test fun `devices can be given another name`() {
        val done = ArrayList<String>()
        rule.setContent { SettingsContent(UiState(myName = "PMA110", people = family.take(1)), Actions(call = { who, name -> done += "$who is $name" }), Page.HERE) }
        rule.onNodeWithContentDescription("Name of this device").performScrollTo().performTextReplacement("Oppo")
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(listOf("null is Oppo"), done)
    }

    @Test fun `what didn't get to someone far away goes again when that's wanted`() {
        val done = ArrayList<String>()
        var state by mutableStateOf(states.getValue("27-far-stuck"))
        rule.setContent { FilexScreen(state, Actions(again = { done += "again $it" }, finish = { done += "finish" }, takeBack = { done += "back $it" })) }
        rule.onNodeWithText("Try again and only that one goes.").assertExists()
        rule.onNodeWithText("Try again").performClick()
        rule.onNodeWithText("Not now").performClick()
        state = states.getValue("28-far-later")
        rule.onNodeWithText("Not enough room there").assertExists()
        rule.onNodeWithText("Check the date and time here").assertExists()
        rule.onNodeWithText("Try again").performClick()
        assertEquals(listOf("again -1", "finish", "again -1"), done)
    }

    @Test fun `files from far away are asked about first`() {
        val done = ArrayList<Boolean>()
        rule.setContent { FilexScreen(states.getValue("25-far-asked"), Actions(answer = { done += it })) }
        rule.onNodeWithText("From Mum").assertExists()
        rule.onNodeWithText("Accept").performClick()
        rule.onNodeWithText("No thanks").performClick()
        assertEquals(listOf(true, false), done)
    }

    @Test fun `people are turned on and off in settings`() {
        val done = ArrayList<String>()
        var state by mutableStateOf(UiState())
        rule.setContent { SettingsContent(state, Actions(setFar = { p, on -> done += "$p $on" }, setFarMobile = { done += "mobile $it" }, setFarAlways = { done += "always $it" }, meet = { done += "meet" })) }
        rule.onNodeWithText("Far away").assertDoesNotExist()
        rule.onNodeWithText("Pair a device").performClick()
        rule.onNodeWithText("Pair far away").performScrollTo().performClick()
        rule.onNodeWithText("Back").performClick()
        state = UiState(people = family.map { it.copy(id = 0) })
        rule.onNodeWithText("Far away").assertDoesNotExist()
        rule.onNodeWithText("Devices").performClick()
        rule.onNodeWithText("Mum").performClick()
        rule.onNode(hasText("Far away") and isToggleable()).performScrollTo().performClick()
        state = UiState(people = family)
        rule.onNode(hasText("Far away") and isToggleable()).performScrollTo().performClick()
        // The phone's own way back leads to the lists first.
        repeat(2) {
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            rule.waitForIdle()
        }
        rule.onAllNodesWithText("Far away").onLast().performClick()
        rule.onNodeWithText("Mobile data too").performScrollTo().performClick()
        rule.onNodeWithText("Always").performScrollTo().performClick()
        assertEquals(listOf("meet", "mum true", "mum false", "mobile true", "always true"), done)
    }

    @Test fun `there's a way back from every step on the phone`() {
        val done = ArrayList<String>()
        val file = states.getValue("05-chosen").files
        val pc = Computer(1, LinkState.Ready("Desktop", true), "pc")
        val start = UiState(link = LinkState.Searching, hasPc = true, pcs = listOf(pc), files = file, spots = mapOf("pc" to listOf(app.filex.core.Spot("", "Downloads"), app.filex.core.Spot("t", "Trip"))))
        var state by mutableStateOf(start)
        rule.setContent { FilexScreen(state, Actions(clearFiles = { done += "clear" }, disarm = { done += "disarm" }, settle = { done += "settle $it" }, cancel = { done += "cancel" }, finish = { done += "finish" })) }
        fun press() { rule.waitForIdle(); rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }
        rule.onNodeWithText("Back").performClick()
        press()
        assertEquals(listOf("clear", "clear"), done)
        done.clear()
        state = start.copy(via = 1, armed = true, settled = true)
        rule.onNodeWithText("Back").performClick()
        press()
        assertEquals("the folder comes before that", listOf("settle false", "settle false"), done)
        done.clear()
        state = start.copy(via = 1, armed = true, settled = true, spots = emptyMap())
        rule.onNodeWithText("Back").performClick()
        assertEquals(listOf("disarm"), done)
        done.clear()
        state = start.copy(via = 1, progress = Progress(true, 1, 4_000))
        press()
        rule.onNodeWithText("Stop sending?").assertExists()
        rule.onNodeWithText("Keep going").performClick()
        rule.waitForIdle()
        assertEquals(emptyList<String>(), done)
        rule.onNodeWithText("Back").performClick()
        rule.onNodeWithText("Stop and go back").performClick()
        assertEquals(listOf("cancel"), done)
        state = state.copy(progress = Progress(true, 1, 4_000, outcome = Outcome.CANCELLED))
        rule.waitForIdle()
        assertEquals(listOf("cancel", "finish"), done)
    }

    @Test fun `the folder step on the phone can be left without choosing`() {
        val done = ArrayList<String>()
        val pc = Computer(1, LinkState.Ready("Desktop", true), "pc")
        val state = UiState(link = LinkState.Searching, hasPc = true, pcs = listOf(pc), via = 1, armed = true, files = states.getValue("05-chosen").files, spots = mapOf("pc" to listOf(app.filex.core.Spot("", "Downloads"), app.filex.core.Spot("t", "Trip"))))
        rule.setContent { WhereContent(state, Actions(putIn = { f, spot -> done += "${f.size} to $spot" }), back = { done += "back" }) { done += "done" } }
        rule.onNodeWithText("Where on Desktop?").assertExists()
        rule.onNodeWithText("Back").performClick()
        rule.onNodeWithText("Trip").performClick()
        assertEquals(listOf("back", "${state.files.size} to t", "done"), done)
    }

    @Test fun `on the phone, everyone else, the code and the other devices' files are where they should be`() {
        val done = ArrayList<String>()
        val people = List(7) { Person("p$it", "Phone $it", -1 - it, LinkState.Ready("Phone $it", true)) }
        val file = states.getValue("05-chosen").files
        var state by mutableStateOf(UiState(link = LinkState.Searching, people = people, files = file))
        rule.setContent {
            FilexScreen(state, Actions(
                armPc = { done += "to $it" }, gather = { done += "gather" }, hand = { done += "hand $it" }, unhand = { done += "unhand" },
                get = GetActions(open = { done += "open $it" }, pick = { done += "pick $it" }, get = { done += "get" }, back = { done += "back" }),
            ))
        }
        rule.onNodeWithText("Phone 6").assertDoesNotExist()
        rule.onNodeWithText("Everyone else").performClick()
        rule.onNodeWithText("Phone 6").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Everyone else").performClick()
        rule.onNodeWithText("Several phones").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("QR code").performClick()
        assertEquals(listOf("to -7", "gather", "hand false"), done)
        state = state.copy(hand = Handing("http://192.168.1.2:5000/0123456789abcdef0123456789abcdef", 3))
        rule.onNodeWithText("Scan to get 3 files").assertExists()
        rule.onNodeWithText("Done").performClick()
        done.clear()
        val music = app.filex.core.Shared("m", "Music")
        state = UiState(link = LinkState.Ready("Liv", true), people = people)
        rule.onNodeWithText("Get files").assertDoesNotExist()
        state = state.copy(offers = mapOf("p1" to listOf(music)))
        rule.onNodeWithText("Get files").performClick()
        state = state.copy(browse = app.filex.core.Browse("p1", "Phone 1", listOf(music), music, entries = listOf(app.filex.core.Entry("a.flac", 4_000, 1_000)), picked = setOf("a.flac")))
        rule.onNodeWithText("a.flac").performClick()
        rule.onNodeWithText("Get 1").performClick()
        rule.waitForIdle()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(listOf("open p1", "pick a.flac", "get", "back"), done)
    }

    @Test fun `files from someone can come in without asking`() {
        val done = ArrayList<String>()
        var state by mutableStateOf(UiState(people = listOf(Person("mum", "Mum"))))
        rule.setContent { SettingsContent(state, Actions(setNoAsk = { who, on -> done += "$who $on" }), Page.DEVICE + "mum") }
        rule.onNodeWithText("Don't ask").assertDoesNotExist()
        state = state.copy(people = listOf(Person("mum", "Mum", -1)))
        rule.onNodeWithText("Don't ask").performScrollTo().performClick()
        state = state.copy(people = listOf(Person("mum", "Mum", -1, noAsk = true)))
        rule.onNodeWithText("Don't ask").performScrollTo().performClick()
        assertEquals(listOf("mum true", "mum false"), done)
    }

    @Test fun `pairing with someone far away`() {
        val done = ArrayList<String>()
        val code = "7K2M-9XQP-4TRD-H8WN"
        var state by mutableStateOf(UiState(link = LinkState.Ready("Liv", true), meet = Meet(code), tor = 40))
        rule.setContent { FilexScreen(state, Actions(copy = { done += it }, enter = { done += "enter $it"; false }, stopMeeting = { done += "stop" }, meet = { done += "new" }, answerCode = { done += "$it" })) }
        rule.onNodeWithText("Connecting to Tor, 40%").assertExists()
        rule.onNodeWithText("Copy").performClick()
        rule.onNodeWithContentDescription("Their code").performTextInput("abc")
        rule.onNodeWithText("Connect").performClick()
        rule.onNodeWithText("That isn't the whole code from their screen.").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        state = state.copy(meet = Meet(code, link = LinkState.Code("482913", false)))
        rule.onNodeWithText("482 913").assertExists()
        rule.onNodeWithText("Yes, it's the same").performClick()
        state = state.copy(meet = Meet(code, over = true))
        rule.onNodeWithText("New code").performClick()
        assertEquals(listOf(code, "enter abc", "stop", "true", "new"), done)
    }

    @Test fun `the code buttons answer`() {
        val answers = ArrayList<Boolean>()
        rule.setContent { FilexScreen(states.getValue("03-code"), Actions(answerCode = { answers += it })) }
        rule.onNodeWithText("Yes, it's the same").performClick()
        rule.onNodeWithText("No").performClick()
        assertEquals(listOf(true, false), answers)
    }
}

/** Starts the real app, to catch crashes on opening. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class LaunchTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun `the app opens and asks for permission`() {
        rule.onNodeWithText("Allow").assertExists()
    }
}

package app.filex.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.Density
import app.filex.Glows
import app.filex.Look
import app.filex.Mode
import app.filex.Scene
import app.filex.core.LinkState
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Progress
import app.filex.core.Stage
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.Assert.assertEquals
import org.junit.Test
import app.filex.Person
import java.io.File

/** Draws the window in every state into desktop/build/screens. */
class WindowPictures {
    private val ready = LinkState.Ready("Find X9 Ultra", true)
    private val picked = listOf("IMG_2026.jpg" to "image/jpeg", "Holocene.flac" to "audio/flac", "Christmas menu.pdf" to "application/pdf")
        .map { (n, m) -> OutFile(File(n), n, m, 4_000_000) }
    private val stage = Stage(3, 12_000_000, picked.map { Stage.Item(it.name, it.mime) }, Glows.getValue("Ocean").map { it.toArgb() })
    private val icon = Image.makeFromEncoded(javaClass.getResourceAsStream("/filex.png")!!.readBytes()).toComposeImageBitmap()
    private val running = Progress(true, 3, 12_000_000, 1, 0, 5_000_000)
    private val folder = File(File("C:/Users/me/Downloads"), "Filex")

    private val states = linkedMapOf(
        "1-pairing" to DeskState(link = LinkState.Searching, pairing = true),
        "2-code" to DeskState(link = LinkState.Code("482193", false)),
        "3-idle" to DeskState(link = ready),
        "4-armed" to DeskState(link = ready, files = picked, flashes = 1, images = mapOf(picked[0].ref to icon)),
        "5-peer" to DeskState(link = ready, peer = stage, flashes = 1),
        "6-sending" to DeskState(link = ready, files = picked, progress = running, speed = 48_000_000),
        "7-getting" to DeskState(link = ready, peer = stage, progress = running.copy(sending = false), speed = 48_000_000),
        "8-got" to DeskState(
            link = ready, peer = stage, received = picked.map { Arrival(File(it.name)) }, folder = folder,
            progress = running.copy(sending = false, outcome = Outcome.DONE, doneFiles = 3, doneBytes = 12_000_000),
        ),
    )

    private val laptop = Device(2, LinkState.Ready("Liv's Laptop", true), "l", computer = true)
    private val phone = Device(1, ready, "p")
    private val nick = Person("n", "Nick's S23 Ultra", -1, LinkState.Ready("Nick's S23 Ultra", true))
    private val mum = Person("m", "Mum", -2)

    private val parts = listOf(app.filex.core.Part("0", "image", 12, 120_000_000, 12, 120_000_000), app.filex.core.Part("1", "", 40, 400_000_000, 19, 190_000_000), app.filex.core.Part("", "", 18, 180_000_000))
    private val recent = System.currentTimeMillis().let { now ->
        fun f(name: String, dir: String = "") = app.filex.core.Kept("/$name", name, dir = dir)
        listOf(
            app.filex.core.Recent("Find X9 Ultra", now, listOf(f("Filex-Setup-ARM.msi"))), app.filex.core.Recent("Find X9 Ultra", now - 3_600_000, listOf(f("IMG_1.jpg")), 54),
            app.filex.core.Recent("Liv", now - 90_000_000, List(12) { f("$it.flac", "Holocene") }), app.filex.core.Recent("Laptop", now - 900_000_000, listOf(f("A very long name for an essay about something, final version 3.docx"))),
        )
    }
    private val places = listOf("Memories" to "D:\\Photos\\Memories", "Uni work" to "C:\\Users\\me\\Documents\\Uni", "Films" to "E:\\Films").mapIndexed { i, (n, f) -> Place(app.filex.core.Spot("$i", n), File(f)) }

    /** Letters, because more than nine. */
    private val more = linkedMapOf(
        "a-pairing pc" to DeskState(pairingPc = true, hasPc = true),
        "b-idle with several" to DeskState(link = ready, devices = listOf(phone, laptop), people = listOf(nick.copy(waiting = 3, asked = true), mum.copy(waiting = 1)), hasPc = true, farPossible = true, tor = 100),
        "c-who for" to DeskState(link = ready, devices = listOf(phone, laptop), people = listOf(nick, mum), files = picked, images = mapOf(picked[0].ref to icon), farPossible = true, tor = 100),
        "d-chosen nick" to DeskState(link = ready, devices = listOf(phone, laptop), people = listOf(nick, mum), files = picked, to = -1, images = mapOf(picked[0].ref to icon), farPossible = true, tor = 100),
        "e-asked" to DeskState(link = ready, devices = listOf(phone), people = listOf(nick), guests = mapOf(-1 to app.filex.Guest(app.filex.core.Ask(3, 12_000_000), stage)), farPossible = true, tor = 100),
        "g-meet" to DeskState(meet = app.filex.Meet("7K2M-9XQP-4TRD-H8WN"), farPossible = true, tor = 45),
        "h-meet looking" to DeskState(meet = app.filex.Meet("7K2M-9XQP-4TRD-H8WN", calling = true), farPossible = true, tor = 100),
        "i-meet number" to DeskState(meet = app.filex.Meet("7K2M-9XQP-4TRD-H8WN", link = LinkState.Code("482913", false)), farPossible = true, tor = 100),
        "j-meet over" to DeskState(meet = app.filex.Meet("7K2M-9XQP-4TRD-H8WN", over = true), farPossible = true, tor = 100),
        "k-didn't make it" to DeskState(link = ready, people = listOf(nick.copy(waiting = 1, stuck = running.copy(outcome = Outcome.DONE, failedFiles = 1))), via = -1, progress = running.copy(outcome = Outcome.DONE, doneFiles = 2, failedFiles = 1), farPossible = true, tor = 100),
        "l-stuck" to DeskState(link = ready, devices = listOf(phone), people = listOf(nick.copy(waiting = 1, stuck = running.copy(outcome = Outcome.NO_ROOM)), mum.copy(waiting = 2)), hasPc = true, farPossible = true, tor = 14, trouble = app.filex.Trouble.BLOCKED),
        "m-quitting" to DeskState(link = ready, files = picked, progress = running, speed = 48_000_000, quitting = true),
        "n-places" to DeskState(link = ready, people = listOf(nick.copy(name = "Desktop", computer = true)), files = picked, to = -1, images = mapOf(picked[0].ref to icon), farPossible = true, tor = 100, spots = mapOf(nick.peer to listOf(app.filex.core.Spot("", "Filex")) + places.map { it.spot }), settled = true, put = mapOf(picked[0].ref to "0")),
        "o-arrived" to DeskState(link = ready, devices = listOf(phone), via = 1, progress = Progress(false, 2, 9_000_000, 2, 0, 9_000_000, Outcome.DONE), received = listOf(Arrival(File("/home/me/Memories/beach.jpg")), Arrival(File("/home/me/Downloads/Filex/notes.pdf"))), places = places),
        "q-where" to (listOf("a.jpg", "b.jpg", "c.dng", "film.mov", "essay.docx", "notes.pdf").map { app.filex.core.OutFile(File(it), it, "", 9_000_000) } to listOf(app.filex.core.Spot("", "Filex")) + places.map { it.spot }).let { (all, spots) ->
            DeskState(link = ready, people = listOf(nick.copy(name = "Desktop", computer = true)), files = all, to = -1, farPossible = true, tor = 100, spots = mapOf(nick.peer to spots), went = mapOf(nick.peer to mapOf("ALL" to "0")))
        },
        "t-split" to (listOf("a.jpg", "b.jpg", "c.dng", "film.mov", "essay.docx", "notes.pdf").map { app.filex.core.OutFile(File(it), it, "", 9_000_000) } to listOf(app.filex.core.Spot("", "Filex")) + places.map { it.spot }).let { (all, spots) ->
            DeskState(link = ready, people = listOf(nick.copy(name = "Desktop", computer = true)), files = all, to = -1, farPossible = true, tor = 100, spots = mapOf(nick.peer to spots), went = mapOf(nick.peer to mapOf("PHOTOS" to "0", "DOCUMENTS" to "1")))
        },
        "r-into" to DeskState(link = ready, devices = listOf(phone), via = 1, folder = folder, places = places, peer = stage, speed = 48_000_000, progress = Progress(false, 70, 700_000_000, 31, 0, 310_000_000, parts = parts, now = 1)),
        "s-out" to DeskState(link = ready, devices = listOf(phone.copy(peer = "x")), via = 1, files = picked, spots = mapOf("x" to listOf(app.filex.core.Spot("", "Filex")) + places.map { it.spot }), speed = 48_000_000, progress = Progress(true, 70, 700_000_000, 31, 0, 310_000_000, parts = parts, now = 1)),
        "u-update" to DeskState(link = ready, devices = listOf(phone, laptop), hasPc = true, update = app.filex.core.Update(56)),
        "v-news" to DeskState(link = ready, devices = listOf(phone), news = app.filex.core.News.read(File("../shared/news/news.txt").readLines().asSequence(), computer = true).take(1)),
        "w-next" to DeskState(link = ready, devices = listOf(phone, laptop), files = picked, progress = running, next = app.filex.Next(picked)),
        "x-direct" to DeskState(link = ready, people = listOf(nick.copy(straight = true)), via = -1, peer = stage, progress = running.copy(sending = false), speed = 12_000_000),
        "y-for all" to DeskState(link = ready, forAll = File("Filex-all.zip")),
        "p-idle" to DeskState(link = ready, devices = listOf(phone, laptop), hasPc = true, recent = recent),
        "f-only far" to DeskState(people = listOf(mum), hasPc = true, farPossible = true, tor = 40),
    )

    // On the same thread as in real life: drawing from another one can lock up.
    @Test fun draw() = javax.swing.SwingUtilities.invokeAndWait(::drawAll)

    private fun drawAll() {
        // Slow without a graphics chip, so only when asked for, as in FILEX_PICTURES=349.
        val which = System.getenv("FILEX_PICTURES").orEmpty()
        if (which.isEmpty()) return
        val out = File("build/screens").apply { mkdirs() }
        assertEquals(Scene.PEER_ARMED, states.getValue("5-peer").scene)
        for ((name, s) in states + more) for (mode in listOf(Mode.DARK, Mode.LIGHT)) {
            if (name[0] !in which || mode == Mode.LIGHT && name[0] !in "348cegn") continue
            val scene = ImageComposeScene(480, 840, Density(1f)) {
                DeskScreen(s.copy(look = Look(mode = mode)), DeskActions()) { if (name == "5-peer") -150f else 1000f }
            }
            for (t in 0..22) scene.render(t * 100_000_000L).close()
            File(out, "$name-${mode.name.lowercase()}.png").writeBytes(scene.render(2_400_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            scene.close()
        }
        if ('p' in which) {
            val scene = ImageComposeScene(480, 520, Density(1f)) {
                androidx.compose.runtime.CompositionLocalProvider(app.filex.LocalTone provides app.filex.Dark) { DeskRecent(DeskState(recent = recent), DeskActions()) {} }
            }
            File(out, "p-recent.png").writeBytes(scene.render(100_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            scene.close()
        }
        if ('9' in which) for ((n, page) in listOf(null, "device n", "saving", "copying", "here", "look", "pairing").withIndex()) {
            val scene = ImageComposeScene(480, 840, Density(1f)) {
                androidx.compose.runtime.CompositionLocalProvider(app.filex.LocalTone provides app.filex.Dark) { DeskSettings(DeskState(folder = folder, myName = "DESKTOP-4F2K", places = places, devices = listOf(phone, laptop), people = listOf(nick, mum, Person("l", "Laptop", -3, LinkState.Ready("Laptop", true), computer = true, noAsk = true)), farPossible = true, tor = 100, sharesClips = true, menu = true, startsWithWindows = true), DeskActions(), "0.3.5", page) {} }
            }
            for (t in 0..20) scene.render(t * 100_000_000L).close()
            File(out, "9-settings-$n.png").writeBytes(scene.render(2_100_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            scene.close()
        }
    }
}

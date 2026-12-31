package app.filex.desktop

import androidx.compose.ui.input.key.isShiftPressed
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.window.WindowPlacement
import app.filex.WaysBack
import app.filex.WatchActions
import app.filex.GetActions
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key as pressed
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import app.filex.GONE
import app.filex.Onion
import app.filex.core.Handshake
import app.filex.core.LinkState
import app.filex.core.News
import app.filex.list
import org.jetbrains.skiko.GraphicsApi
import java.awt.Dimension
import java.awt.FileDialog
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.JFileChooser
import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import javax.swing.UIManager
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlinx.coroutines.delay
import org.jetbrains.skia.Image

private val version = System.getProperty("filex.version") ?: "test"
private val build = version.substringAfterLast('.').toIntOrNull()

fun main(args: Array<String>) {
    if ("--check" in args) exitProcess(check())
    if ("--check-far" in args) exitProcess(checkFar())
    // Not in "Filex", which is where the installer puts the program itself.
    val home = File(System.getenv("LOCALAPPDATA") ?: "${System.getProperty("user.home")}/.local/share", "Filex Data").apply { mkdirs() }
    val show = File(home, "show")
    val quit = File(home, "quit")
    val update = File(home, "update")
    // The installer does this, because Windows can't replace a program that's running.
    if ("--quit" in args) exitProcess(askToQuit(home, quit))
    // The same when it's removed for good.
    if ("--leave" in args) exitProcess(if (RightClick(home).set(false)) 1 else 0)
    if ("--check-menu" in args) exitProcess(checkMenu(home))
    // Opening Filex again brings the running one to the front. The lock goes when the program does.
    val lock = RandomAccessFile(File(home, "lock"), "rw").channel.tryLock()
    if (lock == null) {
        // Windows starts it in the background, which is no reason to open the one that's running.
        if ("--quiet" !in args) show.createNewFile()
        return
    }
    show.delete()
    quit.delete()
    update.delete()
    runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
    val clips = if (onWindows) runCatching { WindowsClips() }.getOrNull() else null
    val store = try {
        Store(home)
    } catch (_: IOException) {
        JOptionPane.showMessageDialog(null, "Another program is using Filex's settings. Try again in a moment.", "Filex", JOptionPane.ERROR_MESSAGE)
        exitProcess(1)
    }
    val desk = Desk(
        store, home, { SwingUtilities.invokeLater(it) }, clips = clips, node = Tor.program()?.let { Tor(it, home) },
        me = build?.let { itself(it, home) }, news = build?.let { unread(store, it) }.orEmpty(),
    )
    SwingUtilities.invokeLater(desk::start)
    // Started along with Windows, it waits by the clock instead of opening a window.
    run(desk, home, show, quit, update, quiet = "--quiet" in args)
    // Keeps hold of the lock for as long as the window lives.
    lock.release()
    exitProcess(0)
}

/** Has the Filex that's running quit, and waits until it has. If files are on their way, it asks the person first. */
private fun askToQuit(home: File, quit: File): Int {
    RandomAccessFile(File(home, "lock"), "rw").channel.use { lock ->
        for (n in 0 until 100) {
            lock.tryLock()?.let {
                it.release()
                // The last of it is still going.
                if (n > 0) Thread.sleep(1_000)
                return 0
            }
            if (n == 0) quit.createNewFile()
            Thread.sleep(100)
        }
    }
    quit.delete()
    return 1
}

@OptIn(ExperimentalComposeUiApi::class)
private fun run(desk: Desk, home: File, show: File, quit: File, update: File, quiet: Boolean) = application {
    val icon = remember { BitmapPainter(picture("filex.png").toComposeImageBitmap()) }
    val tray = rememberTrayState()
    var visible by remember { mutableStateOf(!quiet) }
    var wanted by remember { mutableStateOf(0) }
    var visit by remember { mutableStateOf(0) }
    val menu = remember { RightClick(home) }
    val room = remember { GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }
    // As big as the person left it, if that still fits.
    val before = remember { desk.store.window }
    val place = rememberWindowState(
        width = (before?.first ?: 480).coerceIn(400, maxOf(400, room.width)).dp, height = (before?.second ?: 840).coerceIn(560, maxOf(560, room.height - 40)).dp, position = WindowPosition(androidx.compose.ui.Alignment.Center),
    )
    val s = desk.state
    // Windows shuts down, or an update is about to replace Filex.
    val ending = remember {
        if (!onWindows) null else runCatching {
            Ending {
                val done = CountDownLatch(1)
                SwingUtilities.invokeLater { runCatching(desk::stop); done.countDown() }
                done.await(3, TimeUnit.SECONDS)
                thread { exitProcess(0) }
            }
        }.getOrNull()
    }
    val moving = s.progress?.finished == false
    LaunchedEffect(moving) { ending?.moving = moving }
    fun quit() {
        desk.stop()
        exitApplication()
    }
    // Closed for good, as soon as everything that was waiting has gone.
    var leaving by remember { mutableStateOf(false) }
    fun bringBack() {
        visible = true
        leaving = false
        place.isMinimized = false
        wanted++
    }
    LaunchedEffect(Unit) {
        desk.onWanted = ::bringBack
        desk.onTell = { title, text -> if (!visible || place.isMinimized) tray.sendNotification(Notification(title, text)) }
        desk.isHidden = { !visible || place.isMinimized }
        while (true) {
            delay(700)
            if (show.delete()) bringBack()
            menu.take().forEach { (peer, files) ->
                desk.sendTo(peer, files)
                // Not behind the settings.
                visit++
            }
            // The same as a click on the button, for the build to try it out.
            if (update.delete()) desk.update()
            if (quit.delete() && desk.mayQuit()) quit()
            if (leaving && !desk.waits && !desk.moving) {
                delay(5_000)
                if (leaving && !desk.waits && !desk.moving) quit()
            }
        }
    }
    // While someone is still signing in, Windows can be too busy to take the icon, and doesn't say so. So it's put there again.
    var icons by remember { mutableStateOf(0) }
    if (quiet) LaunchedEffect(Unit) {
        for (wait in listOf(15_000L, 45_000L)) {
            delay(wait)
            icons++
        }
    }
    key(icons) { Tray(
        icon, tray, tooltip = "Filex" + if (s.names.isEmpty()) "" else ", connected to ${s.names.list()}", onAction = ::bringBack,
    ) {
        Item("Open Filex", onClick = ::bringBack)
        Item("Quit") { if (desk.mayQuit()) quit() }
    } }
    val ways = remember { WaysBack() }
    // Set below, once there's a window to put them in front of.
    var choose by remember { mutableStateOf({}) }
    var chooseFolder by remember { mutableStateOf({}) }
    Window(
        onCloseRequest = {
            if (!desk.state.staysOpen) {
                if (!desk.mayQuit()) return@Window
                if (!desk.waits) return@Window quit()
            }
            desk.goHome()
            visit++
            visible = false
            leaving = !desk.state.staysOpen
            if (!desk.store.saidItStays || leaving) {
                desk.store.saidItStays = true
                tray.sendNotification(Notification("Filex is still running", if (desk.waits) "Your files go as soon as the other device is there. Right-click the icon by the clock to quit." else "Your devices can send files here. Right-click the icon by the clock to quit."))
            }
        },
        state = place, visible = visible, title = "Filex", icon = icon,
        onPreviewKeyEvent = { e ->
            // Files copied in Explorer can be pasted.
            if (e.type == KeyEventType.KeyDown && e.isCtrlPressed && e.pressed == Key.V) {
                val copied = runCatching { filesIn(Toolkit.getDefaultToolkit().systemClipboard.getContents(null)) }.getOrDefault(emptyList())
                desk.add(copied)
                copied.isNotEmpty()
            } else {
                false
            }
        },
        onKeyEvent = { e ->
            // And so can everything else. A field that someone types in gets it first.
            fun ctrl(key: Key, shift: Boolean = false) = e.type == KeyEventType.KeyDown && e.isCtrlPressed && e.isShiftPressed == shift && e.pressed == key
            if (e.type == KeyEventType.KeyDown && e.pressed == Key.Escape) ways.go()
            else if (e.type == KeyEventType.KeyDown && (e.pressed == Key.Enter || e.pressed == Key.NumPadEnter)) ways.on?.invoke() != null
            else if (ctrl(Key.O)) true.also { choose() }
            else if (ctrl(Key.O, shift = true)) true.also { chooseFolder() }
            else if (ctrl(Key.Comma)) ways.settings?.invoke() != null
            else (e.type == KeyEventType.KeyDown && e.isCtrlPressed && e.pressed == Key.V).also { if (it) desk.paste() }
        },
    ) {
        LaunchedEffect(Unit) {
            window.minimumSize = Dimension(400, 560)
            window.feelFingers()
        }
        LaunchedEffect(Unit) {
            snapshotFlow { place.size.takeIf { place.placement == WindowPlacement.Floating && !place.isMinimized } }.collectLatest { size ->
                delay(800)
                if (size != null) desk.store.window = size.width.value.toInt() to size.height.value.toInt()
            }
        }
        LaunchedEffect(wanted) {
            if (wanted == 0) return@LaunchedEffect
            window.toFront()
            window.requestFocus()
        }
        var over by remember { mutableStateOf(false) }
        // Without a graphics chip, glass would make everything slow.
        var fast by remember { mutableStateOf(true) }
        LaunchedEffect(Unit) {
            while (window.renderApi == GraphicsApi.UNKNOWN) delay(200)
            fast = window.renderApi != GraphicsApi.SOFTWARE_COMPAT && window.renderApi != GraphicsApi.SOFTWARE_FAST
        }
        val drop = remember {
            object : DragAndDropTarget {
                override fun onEntered(event: DragAndDropEvent) { over = true }
                override fun onExited(event: DragAndDropEvent) { over = false }
                override fun onEnded(event: DragAndDropEvent) { over = false }
                override fun onDrop(event: DragAndDropEvent): Boolean {
                    over = false
                    val files = runCatching { filesIn(event.awtTransferable) }.getOrDefault(emptyList())
                    desk.add(files)
                    return files.isNotEmpty()
                }
            }
        }
        val act = remember {
            fun openFile(f: File) = openLike(f) { SwingUtilities.invokeLater { desk.cantOpen(f.name) } }
            DeskActions(
                choose = { desk.add(pickFiles(window)) },
                chooseFolder = { pickFolders(window, desk.state.folder, "Choose folders to send", "Choose").takeIf { it.isNotEmpty() }?.let(desk::add) },
                clear = desk::clear, drag = desk::drag, send = desk::send, cancel = desk::cancel, finish = desk::finish,
                answerCode = desk::answerCode, tryAddress = desk::tryAddress, pairNew = { desk.pairNew() }, pairPc = { desk.pairNew(computer = true) },
                stopPairing = desk::stopPairing, setNoAsk = desk::setNoAsk, setStraight = desk::setStraight, meet = desk::meet, enter = desk::enter, stopMeeting = desk::stopMeeting,
                copy = { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(it), null) }, forgetAll = desk::forgetAll, paste = desk::paste, copyText = desk::copyText, aim = desk::aim, answer = desk::answer, takeBack = { desk.takeBack(it) }, again = desk::again, keepGoing = desk::keepGoing, quit = ::quit, setGetsClips = desk::setGetsClips, setFar = desk::setFar,
                setLook = desk::setLook, setStaysOpen = desk::setStaysOpen,
                setSharesClips = desk::setSharesClips, setStartsWithWindows = desk::setStartsWithWindows, setMenu = desk::setMenu, setOnMenu = desk::setOnMenu,
                pickFolder = { pickFolder(window, desk.state.folder, "Save files in", "Use this folder")?.let(desk::setFolder) },
                get = desk.get.run { GetActions(open, into, enter, back, pick, get, again, put, close, { pickFolder(window, desk.state.folder, "Share a folder", "Share this folder")?.let(desk::share) }, unshare, setMayGet) },
                hand = desk::hand, unhand = desk::unhand, setFront = desk::setFront, forget = desk::forget,
                watch = desk.watch.run { WatchActions({ pickFolder(window, desk.state.folder, "Watch a folder", "Watch this folder")?.let(desk::watch) }, set, stop, everything) },
                setInto = desk::setInto, setSides = desk::setSides, dropOn = desk::dropOn,
                sendFiles = { peer -> pickFiles(window).takeIf { it.isNotEmpty() }?.let { desk.dropOn(peer, it) } },
                sendFolder = { peer -> pickFolders(window, desk.state.folder, "Choose folders to send", "Choose").takeIf { it.isNotEmpty() }?.let { desk.dropOn(peer, it) } },
                addPlace = { pickFolder(window, desk.state.folder, "Add a folder", "Use this folder")?.let(desk::addPlace) },
                renamePlace = desk::renamePlace, removePlace = desk::removePlace, setMayPick = desk::setMayPick, putIn = desk::putIn, settle = desk::settle, call = desk::call,
                move = { to -> (to?.let { it.spot.name to it.folder } ?: pickFolder(window, desk.state.folder, "Move to", "Move here")?.let { it.name to it })?.let { (name, folder) -> desk.move(name, folder) } },
                open = ::openFile,
                openRecent = { k -> GONE.takeIf { !File(k.ref).exists() } ?: null.also { openFile(File(k.ref)) } },
                showRecent = { k -> GONE.takeIf { !File(k.ref).exists() } ?: null.also { showLike(File(k.ref)) } },
                clearRecent = desk::clearRecent, update = desk::update, readNews = desk::readNews, passOn = desk::passOn, setTwice = desk::setTwice, copyTo = desk.connections::copy, stopCopying = desk.connections::cancel, answerHello = desk.connections::answer, queue = desk.queue,
                showFolder = { showLike(desk.state.received.lastOrNull()?.let { it.folder ?: it.file } ?: desk.state.folder) },
            )
        }
        LaunchedEffect(act) { choose = { if (ways.idle) act.choose() }; chooseFolder = { if (ways.idle) act.chooseFolder() } }
        Box(Modifier.fillMaxSize().dragAndDropTarget({ e -> e.awtTransferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor) }, drop)) {
            DeskScreen(s, act, over, version, fast, visit, ways) { desk.peerDrag.floatValue }
        }
    }
}

/** It opens where the person was the last time. */
private fun pickFiles(window: Frame): List<File> = windowsPick(window, "Choose files to send", "Choose", null, many = true, folders = false)
    ?: FileDialog(window, "Choose files to send", FileDialog.LOAD).apply { isMultipleMode = true; isVisible = true }.files.toList()

private fun pickFolder(window: Frame, now: File, title: String, yes: String) = pickFolders(window, now, title, yes, many = false).firstOrNull()

/** Null where that isn't possible. */
private fun windowsPick(window: Frame, title: String, yes: String, start: File?, many: Boolean, folders: Boolean): List<File>? {
    if (!onWindows) return null
    // Everything else goes on in the meantime, or the connections would drop.
    val loop = Toolkit.getDefaultToolkit().systemEventQueue.createSecondaryLoop()
    var picked: Result<List<File>>? = null
    SwingUtilities.invokeLater {
        thread(name = "filex-folders", isDaemon = true) {
            picked = runCatching { Folders().pick((window as? ComposeWindow)?.windowHandle ?: 0L, title, yes, start, many, folders) }
            loop.exit()
        }
    }
    return if (loop.enter()) picked?.getOrNull() else null
}

private fun pickFolders(window: Frame, now: File, title: String, yes: String, many: Boolean = true): List<File> {
    val start = generateSequence(now) { it.parentFile }.firstOrNull(File::isDirectory)
    windowsPick(window, title, yes, start, many, folders = true)?.let { return it }
    return JFileChooser(start).run {
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        dialogTitle = title
        isMultiSelectionEnabled = many
        if (showDialog(window, yes) != JFileChooser.APPROVE_OPTION) emptyList() else if (many) selectedFiles.toList() else listOf(selectedFile)
    }
}

/** What changed since the version that was here before. Someone who's new doesn't need to hear about that. */
internal fun unread(store: Store, build: Int): List<News> {
    val read = store.newsRead
    val all = News.read(Desk::class.java.getResourceAsStream("/news.txt")!!.bufferedReader().readLines().asSequence(), computer = true)
    return if (read == null) emptyList<News>().also { store.newsRead = build } else News.since(all, read, build)
}

private fun picture(name: String) = Image.makeFromEncoded(Desk::class.java.getResourceAsStream("/$name")!!.readBytes())

/** Run by the build, on a PC where nobody has to be asked: puts Filex on the right-click menu, with two devices. */
private fun checkMenu(home: File): Int = RightClick(home).run {
    if (!possible) return 2
    val on = set(true)
    show(listOf("aa11" to "Liv's phone", "bb22" to "Me & you"))
    if (on) 0 else 1
}

/**
 * Run by the build on the finished program, to be sure that nothing was left out of it: that it can
 * encrypt, draw the glow and read its own icon. Returns 0 when all is well.
 */
fun check(): Int = runCatching {
    val toB = PipedOutputStream()
    val toA = PipedOutputStream()
    val inB = PipedInputStream(toB, 4096)
    val inA = PipedInputStream(toA, 4096)
    var code = ""
    val other = thread { code = Handshake.run(inB, toA, false).code }
    val mine = Handshake.run(inA, toB, true).code
    other.join()
    check(mine == code && mine.length == 6)
    check(picture("filex.png").width == 256)
    if (onWindows) check(WindowsClips().number() >= 0)
    if (onWindows) SwingUtilities.invokeAndWait(::checkFingers)
    // Once it's installed, this version can be passed on. Builds without the key can't be.
    if (System.getenv("FILEX_SEALED") == "yes") check(itself(build!!, File(".")).own() != null) { "Can't pass this version on: ${installer()}" }
    // On the same thread as in real life: drawing from another one can lock up.
    SwingUtilities.invokeAndWait(::checkDrawing)
    0
}.getOrElse {
    it.printStackTrace()
    File(System.getProperty("java.io.tmpdir"), "filex-check.txt").writeText(it.stackTraceToString())
    1
}

/** Also run by the build: goes out through the Tor that came along, and back in to itself. Gives 1 if Tor doesn't run, and 3 if it's just not getting through. */
fun checkFar(): Int {
    val said = StringBuilder()
    val start = System.nanoTime()
    fun say(what: String) = synchronized(said) { said.append("$what after ${(System.nanoTime() - start) / 100_000_000 / 10.0} s\n") }
    val tor = Tor(Tor.program() ?: return 1, kotlin.io.path.createTempDirectory("filex far ").toFile())
    var runs = false
    val result = runCatching {
        val seed = Handshake.random(32)
        tor.host(seed) { s -> thread(isDaemon = true) { runCatching { s.input.copyTo(s.output) }; s.close() } }
        runs = true
        say("Tor runs")
        val up = CountDownLatch(1)
        tor.open { if (it == 100) up.countDown() }
        check(up.await(180, TimeUnit.SECONDS)) { "No connection to Tor" }
        say("connected")
        val s = (1..8).firstNotNullOfOrNull { runCatching { tor.dial(Onion.address(seed), 40) }.getOrElse { Thread.sleep(3_000); null } } ?: error("No way there")
        say("found itself")
        val there = Handshake.random(500_000)
        thread(isDaemon = true) { runCatching { s.output.write(there); s.output.flush() } }
        val back = ByteArray(there.size).also { DataInputStream(s.input).readFully(it) }
        check(there.contentEquals(back)) { "It came back different" }
        say("500 KB there and back")
        tor.quit()
        meetOverTor(::say)
    }.onFailure { said.append(it.stackTraceToString()) }
    tor.quit()
    File(System.getProperty("java.io.tmpdir"), "filex-far.txt").writeText(said.toString())
    return if (result.isSuccess) 0 else if (runs) 3 else 1
}

/** Two of these windows' engines, each with its own Tor, that have never been near each other. */
private fun meetOverTor(say: (String) -> Unit) {
    class Side(n: Int) {
        val main = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }
        val home = kotlin.io.path.createTempDirectory("filex side ").toFile()
        val store = Store(home).apply { folder = File(home, "Downloads") }
        // Ports of their own, so that they can't meet on this network instead.
        val desk = Desk(store, home, { main.execute(it) }, 47_810 + n, 47_820 + 4 * n, node = Tor(Tor.program()!!, File(home, "tor")))
        fun <R> on(f: Desk.() -> R): R = main.submit(java.util.concurrent.Callable { desk.f() }).get()
        val state get() = on { state }
    }
    fun until(what: String, seconds: Int, test: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!test()) if (System.nanoTime() > end) error("Still waiting: $what") else Thread.sleep(100)
    }
    val sides = List(2) { Side(it) }
    val (a, b) = sides
    try {
        sides.forEach { it.on { start(); meet() } }
        check(b.on { enter(a.state.meet!!.code) }) { "The code isn't one" }
        until("both numbers", 240) { sides.all { it.state.code != null } }
        check(a.state.code!!.code == b.state.code!!.code) { "Different numbers" }
        say("two strangers met")
        sides.forEach { it.on { answerCode(true) } }
        until("paired", 60) { sides.all { it.state.meet == null && it.state.people.size == 1 } }
        until("the usual way", 180) { sides.all { it.state.people.single().link is app.filex.core.LinkState.Ready } }
        val file = File(a.home, "a.bin").apply { writeBytes(Handshake.random(3_000_000)) }
        a.on { add(listOf(file)) }
        until("chosen", 10) { a.state.files.size == 1 }
        a.on { send() }
        until("asked", 60) { b.state.guest != null }
        b.on { answer(true) }
        until("arrived", 120) { File(b.store.folder, "a.bin").let { it.isFile && it.length() == file.length() } }
        check(File(b.store.folder, "a.bin").readBytes().contentEquals(file.readBytes())) { "It arrived different" }
        say("3 MB from one to the other")
    } finally {
        sides.forEach { s -> runCatching { s.on { stop() } } }
    }
}

/** Only works as long as Java and Compose look the same on the inside. */
internal fun checkFingers() {
    val window = ComposeWindow()
    try {
        window.setContent {}
        window.pack()
        check(window.feelFingers()) { "A touchscreen would be a mouse" }
    } finally {
        window.dispose()
    }
}

private fun checkDrawing() {
    val scene = ImageComposeScene(480, 840, Density(1f)) { DeskScreen(DeskState(link = LinkState.Ready("Phone", true), flashes = 1), DeskActions()) }
    try {
        for (t in 0..12) scene.render(t * 100_000_000L).close()
        val pixels = scene.render(1_300_000_000L).toComposeImageBitmap()
        val row = IntArray(480).also { pixels.readPixels(it, 0, 837, 480, 1) }
        check(row.distinct().size > 20) { "no glow" }
    } finally {
        scene.close()
    }
}

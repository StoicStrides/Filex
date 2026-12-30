package app.filex.desktop

import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.nio.ByteOrder
import java.util.Optional
import kotlin.concurrent.thread

val onWindows = System.getProperty("os.name").startsWith("Windows")

/** What's been copied on this computer. */
interface Clips {
    /** Changes whenever something is copied. Looking at it doesn't get in any program's way. */
    fun number(): Int

    /** The text that was copied, or null when it isn't text, or whoever copied it marked it as private. */
    fun read(): String?
    fun put(text: String)

    /** Files that were copied, and a picture, as a PNG. Nothing for what's private. */
    fun files(): List<File> = emptyList()
    fun picture(): ByteArray? = null
    fun put(files: List<File>) = Unit
    fun put(picture: java.awt.image.BufferedImage) = Unit
}

/**
 * Calls Windows itself, without a library for it. Java 21 can already do this, but still counts it as
 * unfinished, so it has to be looked up by name.
 */
internal class Native(library: String) {
    private val arena = Class.forName("java.lang.foreign.Arena").getMethod("global").invoke(null)
    private val lookupType = Class.forName("java.lang.foreign.SymbolLookup")
    private val layoutType = Class.forName("java.lang.foreign.MemoryLayout")
    private val segmentType = Class.forName("java.lang.foreign.MemorySegment")
    private val shapeType = Class.forName("java.lang.foreign.FunctionDescriptor")
    private val linkerType = Class.forName("java.lang.foreign.Linker")
    private val optionType = Class.forName("java.lang.foreign.Linker\$Option")
    private val values = Class.forName("java.lang.foreign.ValueLayout")
    private val arenaType = Class.forName("java.lang.foreign.Arena")
    private val linker = linkerType.getMethod("nativeLinker").invoke(null)
    private val lookup = lookupType.getMethod("libraryLookup", String::class.java, arenaType).invoke(null, library, arena)

    /** A function that gives back a whole number. [text] is for each thing it takes: a text, or a number. */
    fun function(name: String, vararg text: Boolean): MethodHandle {
        val at = (lookupType.getMethod("find", String::class.java).invoke(lookup, name) as Optional<*>).get()
        val number = values.getField("JAVA_INT").get(null)
        val takes = java.lang.reflect.Array.newInstance(layoutType, text.size)
        text.forEachIndexed { i, t -> java.lang.reflect.Array.set(takes, i, if (t) values.getField("ADDRESS").get(null) else number) }
        val shape = shapeType.getMethod("of", layoutType, takes.javaClass).invoke(null, number, takes)
        val options = java.lang.reflect.Array.newInstance(optionType, 0)
        return linkerType.getMethod("downcallHandle", segmentType, shapeType, options.javaClass).invoke(linker, at, shape, options) as MethodHandle
    }

    /** A function that takes and gives back whole numbers. An L is for a long one, which addresses are too, and an I for a short one. */
    fun numbers(name: String, gives: Char, takes: String): MethodHandle {
        val at = (lookupType.getMethod("find", String::class.java).invoke(lookup, name) as Optional<*>).get()
        val options = java.lang.reflect.Array.newInstance(optionType, 0)
        return linkerType.getMethod("downcallHandle", segmentType, shapeType, options.javaClass).invoke(linker, at, shape(gives, takes), options) as MethodHandle
    }

    /** The same for a function that's at an address, which is how parts of Windows itself are used. */
    fun numbers(at: Long, gives: Char, takes: String): MethodHandle {
        val options = java.lang.reflect.Array.newInstance(optionType, 0)
        val place = segmentType.getMethod("ofAddress", Long::class.java).invoke(null, at)
        return linkerType.getMethod("downcallHandle", segmentType, shapeType, options.javaClass).invoke(linker, place, shape(gives, takes), options) as MethodHandle
    }

    /** What's in memory from an address on. */
    fun look(at: Long, bytes: Long): java.nio.ByteBuffer {
        val place = segmentType.getMethod("reinterpret", Long::class.java).invoke(segmentType.getMethod("ofAddress", Long::class.java).invoke(null, at), bytes)
        return (segmentType.getMethod("asByteBuffer").invoke(place) as java.nio.ByteBuffer).order(ByteOrder.nativeOrder())
    }

    /** The address of [target] for Windows to call. Stays there for good. */
    fun callback(target: MethodHandle, gives: Char, takes: String): Long {
        val options = java.lang.reflect.Array.newInstance(optionType, 0)
        return address(linkerType.getMethod("upcallStub", MethodHandle::class.java, shapeType, arenaType, options.javaClass).invoke(linker, target, shape(gives, takes), arena, options))
    }

    fun address(place: Any) = segmentType.getMethod("address").invoke(place) as Long
    fun space(bytes: Long) = address(arenaType.getMethod("allocate", Long::class.java, Long::class.java).invoke(arena, bytes, 8L))

    private fun shape(gives: Char, takes: String): Any {
        fun layout(c: Char) = values.getField(if (c == 'L') "JAVA_LONG" else "JAVA_INT").get(null)
        val all = java.lang.reflect.Array.newInstance(layoutType, takes.length)
        takes.forEachIndexed { i, c -> java.lang.reflect.Array.set(all, i, layout(c)) }
        return shapeType.getMethod("of", layoutType, all.javaClass).invoke(null, layout(gives), all)
    }

    /** Text the way that Windows wants it. Stays in memory, so only for a few fixed names. */
    fun text(s: String): Any {
        val bytes = s.toByteArray(Charsets.UTF_16LE) + byteArrayOf(0, 0)
        val place = arenaType.getMethod("allocate", Long::class.java, Long::class.java).invoke(arena, bytes.size.toLong(), 2L)
        (segmentType.getMethod("asByteBuffer").invoke(place) as java.nio.ByteBuffer).order(ByteOrder.nativeOrder()).put(bytes)
        return place
    }
}

class WindowsClips : Clips {
    private val user = Native("user32")
    private val sequence = user.function("GetClipboardSequenceNumber")
    private val available = user.function("IsClipboardFormatAvailable", false)
    private val clipboard get() = Toolkit.getDefaultToolkit().systemClipboard

    private val register = user.function("RegisterClipboardFormatW", true)
    private fun format(name: String) = register.invokeWithArguments(user.text(name)) as Int

    /** How password managers and browsers ask for something not to be passed on. For these it's enough that they're there. */
    private val never = listOf("ExcludeClipboardContentFromMonitorProcessing", "Clipboard Viewer Ignore").map(::format).filter { it != 0 }
    /** These say yes or no. The Snipping Tool and others use them to say that it's fine. */
    private val asked = listOf("CanIncludeInClipboardHistory", "CanUploadToCloudClipboard").map(::format).filter { it != 0 }
    private val png = listOf("PNG", "image/png").map(::format).filter { it != 0 }

    private val open = user.numbers("OpenClipboard", 'I', "L")
    private val close = user.numbers("CloseClipboard", 'I', "")
    private val data = user.numbers("GetClipboardData", 'L', "I")
    private val kernel = Native("kernel32")
    private val lock = kernel.numbers("GlobalLock", 'L', "L")
    private val unlock = kernel.numbers("GlobalUnlock", 'I', "L")
    private val size = kernel.numbers("GlobalSize", 'L', "L")

    private fun has(format: Int) = available.invokeWithArguments(format) as Int != 0

    /** What's there in one format, exactly as it was put there. */
    private fun raw(format: Int): ByteArray? {
        if (!has(format)) return null
        check(open.invokeWithArguments(0L) as Int != 0) { "Another program has it open" }
        try {
            val it = data.invokeWithArguments(format) as Long
            val at = if (it == 0L) 0L else lock.invokeWithArguments(it) as Long
            if (at == 0L) return null
            try {
                val bytes = size.invokeWithArguments(it) as Long
                return if (bytes in 1..MOST) ByteArray(bytes.toInt()).also { all -> user.look(at, bytes).get(all) } else null
            } finally {
                unlock.invokeWithArguments(it)
            }
        } finally {
            close.invokeWithArguments()
        }
    }

    /** Whether whoever copied it wants it to stay here. When it can't be told, it does. */
    private fun secret() = never.any(::has) || asked.any { has(it) && raw(it)?.any { b -> b.toInt() != 0 } != true }

    override fun number() = sequence.invokeWithArguments() as Int

    override fun read(): String? = patiently {
        if (secret()) return@patiently null
        if (!clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) null else clipboard.getData(DataFlavor.stringFlavor) as? String
    }

    override fun put(text: String) {
        patiently { clipboard.setContents(StringSelection(text), null) }
    }

    private fun <T> get(flavor: DataFlavor): T? = patiently {
        if (secret() || !clipboard.isDataFlavorAvailable(flavor)) null
        else @Suppress("UNCHECKED_CAST") (clipboard.getData(flavor) as? T)
    }

    override fun files(): List<File> {
        val all = get<List<*>>(DataFlavor.javaFileListFlavor).orEmpty().filterIsInstance<File>().filter(File::exists)
        // A snip is there twice: as a picture, and as a file with a name that nobody chose. It's a picture.
        return if (all.singleOrNull()?.extension?.lowercase() == "png" && png.any(::has)) emptyList() else all
    }

    override fun picture(): ByteArray? {
        // As it is, if there's one that is a PNG already.
        patiently { if (secret()) null else png.firstNotNullOfOrNull { f -> raw(f)?.takeIf { it.size > 8 && it[0] == 0x89.toByte() && it[1] == 'P'.code.toByte() } } }?.let { return it }
        val image = get<java.awt.Image>(DataFlavor.imageFlavor) ?: return null
        return runCatching {
            val drawn = image as? java.awt.image.BufferedImage ?: java.awt.image.BufferedImage(image.getWidth(null), image.getHeight(null), java.awt.image.BufferedImage.TYPE_INT_ARGB)
                .also { b -> b.createGraphics().run { drawImage(image, 0, 0, null); dispose() } }
            java.io.ByteArrayOutputStream().also { check(javax.imageio.ImageIO.write(drawn, "png", it)) }.toByteArray()
        }.getOrNull()
    }

    override fun put(files: List<File>) = hold(DataFlavor.javaFileListFlavor, files)
    override fun put(picture: java.awt.image.BufferedImage) = hold(DataFlavor.imageFlavor, picture)

    private fun hold(flavor: DataFlavor, what: Any) {
        patiently {
            clipboard.setContents(object : java.awt.datatransfer.Transferable {
                override fun getTransferDataFlavors() = arrayOf(flavor)
                override fun isDataFlavorSupported(f: DataFlavor) = f == flavor
                override fun getTransferData(f: DataFlavor) = if (f == flavor) what else throw java.awt.datatransfer.UnsupportedFlavorException(f)
            }, null)
        }
    }

    /** Only one program can have the clipboard open, so another one may be in the way for a moment. */
    private fun <T> patiently(what: () -> T): T? {
        repeat(6) {
            try {
                return what()
            } catch (_: IllegalStateException) {
                Thread.sleep(40L * (it + 1))
            } catch (_: java.io.IOException) {
                // It may still be on its way from the other program.
                Thread.sleep(40L * (it + 1))
            } catch (_: Exception) {
                return null
            }
        }
        return null
    }

    private companion object {
        const val MOST = 500_000_000L
    }
}

/**
 * Hears when this computer is being shut down, or an update wants to replace Filex. While files are on their way,
 * Windows says so first, and lets the person decide. It asks windows, so this has one that nobody sees.
 */
class Ending(private val onEnd: () -> Unit) {
    private val user = Native("user32")
    private val usual = user.numbers("DefWindowProcW", 'L', "LILL")
    private val post = user.numbers("PostMessageW", 'I', "LILL")
    private val hold = user.numbers("ShutdownBlockReasonCreate", 'I', "LL")
    private val release = user.numbers("ShutdownBlockReasonDestroy", 'I', "L")
    private val why = user.address(user.text("Files are on their way."))
    @Volatile private var window = 0L

    /** Whether there's something that shouldn't be cut off. */
    @Volatile var moving = false
        set(on) {
            field = on
            // Only the thread that the window belongs to may say why.
            if (window != 0L) post.invokeWithArguments(window, CHANGED, 0L, 0L)
        }

    init {
        thread(name = "filex-ending", isDaemon = true) {
            runCatching {
                val at = user.numbers("CreateWindowExW", 'L', "ILLIIIIILLLL").invokeWithArguments(
                    0, user.address(user.text("STATIC")), user.address(user.text(TITLE)), 0, 0, 0, 0, 0, 0L, 0L, 0L, 0L,
                ) as Long
                check(at != 0L)
                val hear = MethodHandles.lookup().bind(this, "hear", MethodType.methodType(Long::class.java, Long::class.java, Int::class.java, Long::class.java, Long::class.java))
                user.numbers("SetWindowLongPtrW", 'L', "LIL").invokeWithArguments(at, -4, user.callback(hear, 'L', "LILL"))
                window = at
                moving = moving
                val next = user.numbers("GetMessageW", 'I', "LLII")
                val pass = user.numbers("DispatchMessageW", 'L', "L")
                val message = user.space(64)
                while (next.invokeWithArguments(message, 0L, 0, 0) as Int > 0) pass.invokeWithArguments(message)
            }
        }
    }

    @Suppress("unused") // Windows calls this.
    fun hear(window: Long, message: Int, w: Long, l: Long): Long = try {
        when (message) {
            CHANGED -> 0L.also { if (moving) hold.invokeWithArguments(window, why) else release.invokeWithArguments(window) }
            ASKED -> if (moving) 0 else 1
            // Windows waits for this to come back, but not for long.
            OVER -> 0L.also { if (w != 0L) onEnd() }
            else -> usual.invokeWithArguments(window, message, w, l) as Long
        }
    } catch (_: Throwable) {
        // Nothing may get out of here, or all of Filex would go down.
        0
    }

    companion object {
        const val TITLE = "Filex, listening for shutdown"
        const val ASKED = 0x11
        const val OVER = 0x16
        private const val CHANGED = 0x8001
    }
}

/** Windows' own window for picking files or folders. The ones that come with Java look like they're from 1995. */
internal class Folders {
    private val ole = Native("ole32")
    private val shell = Native("shell32")
    private val known = HashMap<Pair<Long, String>, MethodHandle>()

    /** Waits until the person has picked something. Nothing means that they changed their mind. Never call this on the thread that draws. */
    fun pick(owner: Long, title: String, yes: String, start: File?, many: Boolean, folders: Boolean = true): List<File> {
        ok(ole.numbers("CoInitializeEx", 'I', "LI").invokeWithArguments(0L, 2) as Int)
        val out = ole.space(16)
        fun result() = ole.look(out, 8).getLong(0)
        val made = ArrayList<Long>()
        try {
            ok(ole.numbers("CoCreateInstance", 'I', "LLILL").invokeWithArguments(id("DC1C5A9C-E88A-4DDE-A5A1-60F82A20AEF7"), 0L, 1, id("D57C7288-D4AD-4768-BE02-9D969532D960"), out) as Int)
            val window = result().also(made::add)
            // Only what's really there: folders, or files.
            ok(call(window, 9, "I", (if (folders) 0x20 else 0x1000) or 0x40 or 0x800 or if (many) 0x200 else 0))
            ok(call(window, 17, "L", ole.address(ole.text(title))))
            ok(call(window, 18, "L", ole.address(ole.text(yes))))
            // It opens somewhere else if that folder is gone.
            if (start != null && shell.numbers("SHCreateItemFromParsingName", 'I', "LLLL").invokeWithArguments(ole.address(ole.text(start.absolutePath)), 0L, id("43826D1E-E718-42EE-BC55-A1E261C37BFE"), out) as Int == 0) {
                call(window, 12, "L", result().also(made::add))
            }
            val said = call(window, 3, "L", owner)
            if (said == CANCELLED) return emptyList()
            ok(said)
            ok(call(window, 27, "L", out))
            val picked = result().also(made::add)
            ok(call(picked, 7, "L", out))
            return List(ole.look(out, 4).getInt(0)) { i ->
                ok(call(picked, 8, "IL", i, out))
                val one = result().also(made::add)
                ok(call(one, 5, "IL", 0x80058000.toInt(), out))
                val at = result()
                val text = StringBuilder()
                while (true) text.append(ole.look(at + text.length * 2L, 2).getChar(0).takeIf { it != '\u0000' } ?: break)
                ole.numbers("CoTaskMemFree", 'I', "L").invokeWithArguments(at)
                File(text.toString())
            }
        } finally {
            made.asReversed().forEach { call(it, 2, "") }
            ole.numbers("CoUninitialize", 'I', "").invokeWithArguments()
        }
    }

    private fun ok(said: Int) = check(said >= 0) { "Windows says ${said.toUInt().toString(16)}" }

    /** Uses something that Windows made: its functions are in a list, and its first field says where that is. */
    private fun call(thing: Long, which: Int, takes: String, vararg what: Any): Int {
        val list = ole.look(thing, 8).getLong(0)
        // Thousands of files may have been picked, and they all go through the same few.
        return known.getOrPut(ole.look(list + which * 8L, 8).getLong(0) to takes) { ole.numbers(ole.look(list + which * 8L, 8).getLong(0), 'I', "L$takes") }
            .invokeWithArguments(listOf<Any>(thing) + what) as Int
    }

    /** One of the long names that Windows has for its parts. */
    private fun id(name: String): Long {
        val n = java.util.UUID.fromString(name)
        val at = ole.space(16)
        ole.look(at, 16).putInt((n.mostSignificantBits ushr 32).toInt()).putShort((n.mostSignificantBits ushr 16).toShort()).putShort(n.mostSignificantBits.toShort())
            .order(ByteOrder.BIG_ENDIAN).putLong(n.leastSignificantBits)
        return at
    }

    private companion object {
        const val CANCELLED = 0x800704C7.toInt()
    }
}

/**
 * Opens a file the way a double click does. Java's own way refuses programs and installers. Windows can take its time
 * over it, or ask something first, so [failed] is told later.
 */
fun openLike(f: File, failed: () -> Unit) {
    thread(name = "filex-open", isDaemon = true) {
        val opened = runCatching {
            if (!onWindows) java.awt.Desktop.getDesktop().open(f) else {
                val shell = Native("shell32")
                // Some programs only open from a thread that has been set up for it.
                val said = Native("ole32").numbers("CoInitializeEx", 'I', "LI").invokeWithArguments(0L, 6) as Int
                val how = shell.numbers("ShellExecuteW", 'L', "LLLLLI")
                    .invokeWithArguments(0L, 0L, shell.address(shell.text(f.absolutePath)), 0L, shell.address(shell.text(f.absoluteFile.parent)), 1) as Long
                if (said >= 0) Native("ole32").numbers("CoUninitialize", 'I', "").invokeWithArguments()
                // Up to 32 are problems. 5 is also what it says when the person changes their mind.
                check(how > 32 || how == 5L) { "Windows says $how" }
            }
        }
        if (opened.isFailure) failed()
    }
}

/**
 * Opens the folder that a file or folder is in, with that one selected. Explorer's own command line gets confused by some
 * names, and then opens Documents instead.
 */
fun showLike(f: File) {
    thread(name = "filex-show", isDaemon = true) {
        val shown = runCatching {
            check(onWindows && f.exists())
            val shell = Native("shell32")
            val ole = Native("ole32")
            val said = ole.numbers("CoInitializeEx", 'I', "LI").invokeWithArguments(0L, 6) as Int
            try {
                val out = shell.space(8)
                fun ok(code: Int) = check(code >= 0) { "Windows says ${code.toUInt().toString(16)}" }
                ok(shell.numbers("SHParseDisplayName", 'I', "LLLIL").invokeWithArguments(shell.address(shell.text(f.absolutePath)), 0L, out, 0, 0L) as Int)
                val item = shell.look(out, 8).getLong(0)
                try {
                    val open = shell.numbers("SHOpenFolderAndSelectItems", 'I', "LILI")
                    ok(open.invokeWithArguments(item, 0, 0L, 0) as Int)
                    // A folder that wasn't open yet is still being read, and then nothing gets selected the first time.
                    Thread.sleep(1_000)
                    ok(open.invokeWithArguments(item, 0, 0L, 0) as Int)
                } finally {
                    ole.numbers("CoTaskMemFree", 'I', "L").invokeWithArguments(item)
                }
            } finally {
                if (said >= 0) ole.numbers("CoUninitialize", 'I', "").invokeWithArguments()
            }
        }
        // The nearest folder that's still there.
        if (shown.isFailure) generateSequence(f.absoluteFile.parentFile) { it.parentFile }.firstOrNull(File::isDirectory)?.let { openLike(it) {} }
    }
}

/** Starting along with Windows, for this person only. */
class Startup(private val program: String? = System.getProperty("jpackage.app-path"), private val name: String = "Filex") {
    val possible get() = onWindows && program != null

    /** Whether Windows really starts it: the person can also turn that off in the settings of Windows. */
    val on: Boolean get() = possible && read(KEY) != null && !off

    fun set(on: Boolean): Boolean = if (!on) reg("delete", KEY, "/v", name, "/f") else {
        if (off) reg("delete", APPROVED, "/v", name, "/f")
        write()
    }

    /** What Windows was told may be about an older Filex, somewhere else. */
    fun repair() { read(KEY)?.let { if (it != "\"$program\" --quiet") write() } }

    /** Windows keeps this beside the list, as a number that's odd for what doesn't start. */
    private val off get() = read(APPROVED)?.take(2)?.toIntOrNull(16)?.let { it % 2 == 1 } == true

    private fun write() = reg("add", KEY, "/v", name, "/t", "REG_SZ", "/d", "\\\"$program\\\" --quiet", "/f")

    private fun read(key: String): String? = if (!possible) null else runCatching {
        val p = ProcessBuilder("reg.exe", "query", key, "/v", name).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val said = p.inputStream.bufferedReader().readText()
        if (p.waitFor() != 0) null else Regex("REG_(SZ|BINARY)\\s+(.*)").find(said)?.groupValues?.get(2)?.trim().orEmpty()
    }.getOrNull()

    private fun reg(vararg words: String) = possible && runCatching {
        ProcessBuilder(listOf("reg.exe") + words).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0
    }.getOrDefault(false)

    private companion object {
        const val KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run"
        const val APPROVED = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\StartupApproved\\Run"
    }
}

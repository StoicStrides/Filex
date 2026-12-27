package app.filex.desktop

import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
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

    /** How password managers and browsers ask for something not to be passed on. */
    private val private = user.function("RegisterClipboardFormatW", true).let { register ->
        listOf(
            "ExcludeClipboardContentFromMonitorProcessing", "CanIncludeInClipboardHistory", "CanUploadToCloudClipboard",
            "Clipboard Viewer Ignore",
        ).map { register.invokeWithArguments(user.text(it)) as Int }.filter { it != 0 }
    }

    override fun number() = sequence.invokeWithArguments() as Int

    override fun read(): String? = patiently {
        if (private.any { available.invokeWithArguments(it) as Int != 0 }) return@patiently null
        if (!clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) null else clipboard.getData(DataFlavor.stringFlavor) as? String
    }

    override fun put(text: String) {
        patiently { clipboard.setContents(StringSelection(text), null) }
    }

    /** Only one program can have the clipboard open, so another one may be in the way for a moment. */
    private fun <T> patiently(what: () -> T): T? {
        repeat(6) {
            try {
                return what()
            } catch (_: IllegalStateException) {
                Thread.sleep(40L * (it + 1))
            } catch (_: Exception) {
                return null
            }
        }
        return null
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

/** Starting along with Windows, for this person only. */
class Startup(private val program: String? = System.getProperty("jpackage.app-path"), private val name: String = "Filex") {
    val possible get() = onWindows && program != null

    val on: Boolean get() = possible && reg("query", KEY, "/v", name)

    fun set(on: Boolean) = if (on) reg("add", KEY, "/v", name, "/t", "REG_SZ", "/d", "\\\"$program\\\" --quiet", "/f") else reg("delete", KEY, "/v", name, "/f")

    private fun reg(vararg words: String) = possible && runCatching {
        ProcessBuilder(listOf("reg.exe") + words).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0
    }.getOrDefault(false)

    private companion object {
        const val KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    }
}

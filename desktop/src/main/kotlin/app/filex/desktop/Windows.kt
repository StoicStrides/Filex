package app.filex.desktop

import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.lang.invoke.MethodHandle
import java.nio.ByteOrder
import java.util.Optional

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

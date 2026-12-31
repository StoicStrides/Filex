package app.filex.desktop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO

/** The real clipboard of Windows, with what other programs put there. */
class ClipsTest {
    private val user by lazy { Native("user32") }
    private val kernel by lazy { Native("kernel32") }
    private val owner by lazy {
        user.numbers("CreateWindowExW", 'L', "ILLIIIIILLLL").invokeWithArguments(0, user.address(user.text("STATIC")), user.address(user.text("x")), 0, 0, 0, 0, 0, 0L, 0L, 0L, 0L) as Long
    }
    private val register by lazy { user.function("RegisterClipboardFormatW", true) }
    private fun format(name: String) = register.invokeWithArguments(user.text(name)) as Int

    private fun copy(vararg all: Pair<Int, ByteArray>) {
        val open = user.numbers("OpenClipboard", 'I', "L")
        var tries = 0
        while (open.invokeWithArguments(owner) as Int == 0) { check(tries++ < 50); Thread.sleep(50) }
        user.numbers("EmptyClipboard", 'I', "").invokeWithArguments()
        for ((format, bytes) in all) {
            val at = kernel.numbers("GlobalAlloc", 'L', "IL").invokeWithArguments(2, bytes.size.toLong()) as Long
            kernel.look(kernel.numbers("GlobalLock", 'L', "L").invokeWithArguments(at) as Long, bytes.size.toLong()).put(bytes)
            kernel.numbers("GlobalUnlock", 'I', "L").invokeWithArguments(at)
            check(user.numbers("SetClipboardData", 'L', "IL").invokeWithArguments(format, at) as Long != 0L)
        }
        user.numbers("CloseClipboard", 'I', "").invokeWithArguments()
    }

    private val colours = listOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFFFFFFFF.toInt())
    private val image = BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB).apply { for (x in 0 until 40) for (y in 0 until 20) setRGB(x, y, colours[x / 20 + y / 10 * 2]) }
    private val png = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()

    /** The way that Windows has kept pictures all along. The newer kind says where each colour is. */
    private fun dib(newer: Boolean, alpha: Int = 0): ByteArray = ByteBuffer.allocate((if (newer) 124 else 40) + 40 * 20 * 4).order(ByteOrder.LITTLE_ENDIAN).run {
        val head = if (newer) 124 else 40
        putInt(head).putInt(40).putInt(20).putShort(1).putShort(32).putInt(if (newer) 3 else 0).putInt(40 * 20 * 4)
        if (newer) { putInt(40, 0xFF0000).putInt(44, 0xFF00).putInt(48, 0xFF).putInt(52, 0xFF000000.toInt()).putInt(56, 0x73524742) }
        position(head)
        for (y in 19 downTo 0) for (x in 0 until 40) putInt(image.getRGB(x, y) and 0xFFFFFF or (alpha shl 24))
        array()
    }

    private fun number(n: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()
    private fun words(s: String) = (s + "\u0000").toByteArray(Charsets.UTF_16LE)

    private fun check(what: String, bytes: ByteArray?) {
        assertNotNull(what, bytes)
        val got = ImageIO.read(bytes!!.inputStream())
        assertEquals(what, 40 to 20, got.width to got.height)
        assertEquals(what, colours.map { Integer.toHexString(it) }, listOf(5 to 5, 30 to 5, 5 to 15, 30 to 15).map { (x, y) -> Integer.toHexString(got.getRGB(x, y)) })
    }

    @Test fun `a picture that was copied is found, unless it's private`() {
        assumeTrue(onWindows)
        val clips = WindowsClips()
        val yes = arrayOf(format("CanIncludeInClipboardHistory") to number(1), format("CanUploadToCloudClipboard") to number(1))
        val kinds = mapOf("old" to (8 to dib(false)), "new" to (17 to dib(true, 255)), "png" to (format("PNG") to png))
        for ((what, kind) in kinds) {
            copy(kind)
            check(what, clips.picture())
            copy(kind, *yes)
            check("$what that may go anywhere, like a snip", clips.picture())
            assertNull(clips.read())
            for (no in listOf("CanIncludeInClipboardHistory", "CanUploadToCloudClipboard")) {
                copy(kind, format(no) to number(0))
                assertNull("$what, but not to be passed on", clips.picture())
            }
            copy(kind, format("ExcludeClipboardContentFromMonitorProcessing") to number(1))
            assertNull("$what, and private", clips.picture())
        }
        copy(8 to dib(false), format("PNG") to png, *yes)
        assertArrayEquals("exactly as it was copied", png, clips.picture())

        // A snip is also a file, in a hidden place and with a long number for a name.
        val file = java.io.File.createTempFile("{8D7D8A16", ".png").apply { deleteOnExit(); writeBytes(png) }
        fun list(f: java.io.File) = 15 to ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN).putInt(20).putInt(16, 1).array() + words(f.path) + byteArrayOf(0, 0)
        copy(list(file), format("PNG") to png, 8 to dib(false))
        assertEquals("not that file", emptyList<java.io.File>(), clips.files())
        assertArrayEquals(png, clips.picture())
        copy(list(file))
        assertEquals("a file that's only a file", listOf(file), clips.files())
        copy(list(java.io.File(file.path + ".gone.png")), 8 to dib(false))
        assertEquals("one that isn't there any more", emptyList<java.io.File>(), clips.files())
        check("but the picture still is", clips.picture())

        // What comes from another device is there for every program.
        clips.put(image)
        assertEquals(1, user.function("IsClipboardFormatAvailable", false).invokeWithArguments(8))
        check("from another device", clips.picture())

        copy(13 to words("hello"), *yes)
        // Java still goes by what it had there itself, until it hears that somebody else has copied something.
        for (n in 0 until 40) if (clips.read() == null) Thread.sleep(50)
        assertEquals("hello", clips.read())
        copy(13 to words("hunter2"), format("CanIncludeInClipboardHistory") to number(0))
        assertNull("a password stays here", clips.read())
        copy(13 to words("hunter2"), format("Clipboard Viewer Ignore") to number(0))
        assertNull(clips.read())
    }
}

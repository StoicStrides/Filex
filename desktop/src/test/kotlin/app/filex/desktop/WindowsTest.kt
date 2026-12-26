package app.filex.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Things that only Windows can answer. The first one also runs elsewhere, on another system function. */
class WindowsTest {
    @Test fun `system functions can be called`() {
        if (onWindows) {
            assertEquals(ProcessHandle.current().pid().toInt(), Native("kernel32").function("GetCurrentProcessId").invokeWithArguments())
        } else {
            val c = Native("libc.so.6")
            assertEquals(ProcessHandle.current().pid().toInt(), c.function("getpid").invokeWithArguments())
            assertEquals(5, c.function("abs", false).invokeWithArguments(-5))
        }
    }

    private fun powershell(script: String) = assertEquals(
        0, ProcessBuilder("powershell", "-NoProfile", "-STA", "-Command", "Add-Type -AssemblyName System.Windows.Forms; $script").inheritIO().start().waitFor(),
    )

    @Test fun `copies are noticed and read, and private ones are left alone`() {
        assumeTrue(onWindows)
        val clips = WindowsClips()
        val before = clips.number()
        powershell("[Windows.Forms.Clipboard]::SetText('copied in another program')")
        assertNotEquals(before, clips.number())
        assertEquals("copied in another program", clips.read())
        powershell(
            "\$d = New-Object Windows.Forms.DataObject; \$d.SetText('hunter2'); " +
                "\$d.SetData('ExcludeClipboardContentFromMonitorProcessing', (New-Object IO.MemoryStream(,[byte[]](1,0,0,0)))); " +
                "[Windows.Forms.Clipboard]::SetDataObject(\$d, \$true)",
        )
        assertNull(clips.read())
        clips.put("Straße 💡\nline two")
        assertEquals("Straße 💡\nline two", clips.read())
    }

    @Test fun `starting with Windows can be switched on and off`() {
        assumeTrue(onWindows)
        val s = Startup("C:\\Some Folder\\Filex.exe", "Filex test")
        assertFalse(s.on)
        assertTrue(s.set(true) && s.on)
        val said = ProcessBuilder("reg.exe", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run", "/v", "Filex test").start()
            .inputStream.bufferedReader().readText()
        assertTrue(said, said.contains("\"C:\\Some Folder\\Filex.exe\" --quiet"))
        assertTrue(s.set(false) && !s.on)
    }

    /** The number at an address that Windows was given. */
    private fun number(at: Long): java.nio.ByteBuffer {
        val type = Class.forName("java.lang.foreign.MemorySegment")
        val place = type.getMethod("reinterpret", Long::class.java).invoke(type.getMethod("ofAddress", Long::class.java).invoke(null, at), 8L)
        return (type.getMethod("asByteBuffer").invoke(place) as java.nio.ByteBuffer).order(java.nio.ByteOrder.nativeOrder())
    }

    @Test fun `Windows hears that files are on their way before it shuts down`() {
        assumeTrue(onWindows)
        var over = 0
        val ending = Ending { over++ }
        val user = Native("user32")
        val find = user.numbers("FindWindowW", 'L', "LL")
        val ask = user.numbers("SendMessageTimeoutW", 'L', "LILLIIL")
        val why = user.numbers("ShutdownBlockReasonQuery", 'I', "LLL")
        val answer = user.space(8)
        val title = user.address(user.text(Ending.TITLE))
        var window = 0L
        for (n in 1..100) {
            window = find.invokeWithArguments(0L, title) as Long
            if (window != 0L) break
            Thread.sleep(50)
        }
        assertNotEquals("the window is there", 0L, window)
        // Asks the way Windows does, and says what came back.
        fun send(message: Int, w: Long): Long {
            assertNotEquals("it answers", 0L, ask.invokeWithArguments(window, message, w, 0L, 0, 5_000, answer))
            return number(answer).getLong(0)
        }
        fun held() = why.invokeWithArguments(window, 0L, user.space(8).also { number(it).putInt(0, 200) }) as Int != 0
        assertEquals("nothing is moving", 1L, send(Ending.ASKED, 0))
        assertFalse(held())
        ending.moving = true
        Thread.sleep(300)
        assertEquals("files are on their way", 0L, send(Ending.ASKED, 0))
        assertTrue("and Windows knows why", held())
        send(Ending.OVER, 0)
        assertEquals("the person decided against it", 0, over)
        ending.moving = false
        Thread.sleep(300)
        assertEquals(1L, send(Ending.ASKED, 0))
        assertFalse(held())
        send(Ending.OVER, 1)
        assertEquals(1, over)
    }
}

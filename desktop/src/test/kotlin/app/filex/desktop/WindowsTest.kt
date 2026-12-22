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
}

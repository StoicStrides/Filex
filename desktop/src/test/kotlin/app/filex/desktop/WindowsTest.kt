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

    @Test fun `the window for picking folders opens where it should, and says what was picked`() {
        assumeTrue(onWindows)
        val user = Native("user32")
        val find = user.numbers("FindWindowW", 'L', "LL")
        val post = user.numbers("PostMessageW", 'I', "LILL")
        val at = java.nio.file.Files.createTempDirectory("Fötos 💡 ").toFile()
        java.io.File(at, "inside").mkdirs()
        for ((answer, want) in listOf(1 to listOf(at), 2 to emptyList())) for (many in listOf(false, true)) {
            val title = "Filex test $answer $many"
            val name = user.address(user.text(title))
            var got: Result<List<java.io.File>>? = null
            val asked = kotlin.concurrent.thread { got = runCatching { Folders().pick(0L, title, "Use this folder", at, many) } }
            var window = 0L
            for (n in 0 until 150) {
                window = find.invokeWithArguments(0L, name) as Long
                if (window != 0L || !asked.isAlive) break
                Thread.sleep(100)
            }
            // OK or Cancel, once it has had a moment to look around in there.
            for (n in 0 until 20) if (asked.isAlive) {
                Thread.sleep(1_500)
                post.invokeWithArguments(window, 0x111, answer.toLong(), 0L)
                asked.join(1_000)
            }
            assertEquals("$answer $many, window $window, ${got?.exceptionOrNull()}", want.map { it.canonicalPath }, got?.getOrNull()?.map { it.canonicalPath })
        }
        at.deleteRecursively()
    }

    /** Java's own way of opening files refuses these. */
    @Test fun `programs and installers open`() {
        assumeTrue(onWindows)
        val dir = java.nio.file.Files.createTempDirectory("some folder, ü").toFile()
        fun installers() = ProcessHandle.allProcesses().filter { it.info().command().orElse("").endsWith("\\msiexec.exe", true) }.toList()
        val before = installers().map { it.pid() }
        // A small program that leaves a file behind in the folder where it was started.
        val tool = java.io.File(dir, "Set up.exe")
        val ran = java.io.File(dir, "ran.txt")
        val source = java.io.File(dir, "p.cs").apply { writeText("class P { static void Main() { System.IO.File.WriteAllText(\"ran.txt\", \"yes\"); } }") }
        powershell("Add-Type -OutputType ConsoleApplication -OutputAssembly '${tool.path}' -Path '${source.path}'")
        val setup = java.io.File(dir, "Set up.msi").apply { writeText("not a real one, so Windows only says that") }
        var failed = 0
        openLike(tool) { failed++ }
        openLike(setup) { failed++ }
        val end = System.nanoTime() + 20_000_000_000
        while (System.nanoTime() < end && (!ran.exists() || installers().all { it.pid() in before })) Thread.sleep(100)
        val new = installers().filter { it.pid() !in before }
        new.forEach { it.destroyForcibly() }
        assertEquals("the program ran, the installer opened, and neither failed", listOf(true, true, 0), listOf(ran.exists(), new.isNotEmpty(), failed))
        openLike(java.io.File(dir, "gone.exe")) { failed++ }
        while (System.nanoTime() < end + 10_000_000_000 && failed == 0) Thread.sleep(50)
        assertEquals("says so when it can't", 1, failed)
    }

    /** Explorer's own command line opened Documents instead. */
    @Test fun `the folder that a file is in opens, whatever it's called`() {
        assumeTrue(onWindows)
        val home = java.nio.file.Files.createTempDirectory("filex show").toFile().canonicalFile
        val folder = java.io.File(home, "My photos, 2026 & more (ü)").apply { mkdirs() }
        val said = java.io.File(home, "said.txt")
        fun windows(): String {
            powershell("(New-Object -ComObject Shell.Application).Windows() | ForEach-Object { \$_.Document.Folder.Self.Path + '|' + ((\$_.Document.SelectedItems() | ForEach-Object { \$_.Name }) -join ';') } | Out-File -Encoding utf8 '${said.path}'")
            return said.readText().removePrefix("\uFEFF")
        }
        for (name in listOf("IMG 1, copy.jpg", "plain.jpg")) {
            val file = java.io.File(folder, name).apply { writeText("x") }
            showLike(file)
            val end = System.nanoTime() + 40_000_000_000
            var now = ""
            while (System.nanoTime() < end && !(folder.path in now && name.substringBeforeLast('.') in now)) { Thread.sleep(700); now = windows() }
            assertTrue("$name is selected in its folder, but there's: $now", now.lines().any { folder.path in it && name.substringBeforeLast('.') in it.substringAfter('|') })
        }
        powershell("(New-Object -ComObject Shell.Application).Windows() | ForEach-Object { \$_.Quit() }")
    }
}

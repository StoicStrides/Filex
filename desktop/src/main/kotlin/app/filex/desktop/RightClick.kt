package app.filex.desktop

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Filex on the menu that a right click on a file opens in Windows 11. What's shown there is in desktop/menu, and all that
 * does is leave a note here about which files go to whom.
 */
class RightClick(
    private val home: File,
    private val program: String? = System.getProperty("jpackage.app-path"),
    /** What came with Filex. */
    private val from: File? = System.getProperty("compose.application.resources.dir")?.let { File(it, "menu") },
) {
    private val menu = File(home, "menu")
    /** Windows keeps to this folder, whichever version of Filex is running. */
    private val now = File(menu, "now")
    private val notes = File(home, "send")

    /** Older versions of Windows have another kind of menu. */
    val possible = onWindows && program != null && from?.isDirectory == true && System.getProperty("os.name").matches(Regex("Windows (1[1-9]|Server 20(2[5-9]|[3-9]\\d))"))

    val on: Boolean get() = possible && runCatching {
        val arch = if (System.getProperty("os.arch") == "aarch64") "arm64" else "x64"
        ProcessBuilder("reg.exe", "query", "$KEY\\Filex.Menu_1.0.0.0_${arch}__ptq8xerkjk88p")
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0
    }.getOrDefault(false)

    /** Windows asks the person before it puts something on the menu. Returns how it is after that. */
    fun set(yes: Boolean): Boolean {
        if (!possible || yes == on) return on
        if (yes) {
            refresh()
            val add = "Add-AppxPackage -AllowUnsigned -Path ${quoted(File(from, "Filex.msix"))} -ExternalLocation ${quoted(now)}"
            if (runCatching { asAdmin(SHELL, "$PLAIN -WindowStyle Hidden -Command \"$add\"") }.getOrDefault(false)) wait(120) { on }
        } else {
            // This one is the person's own, so nobody has to be asked. If it has just been used, Windows would first wait for it
            // for a minute and a half.
            runCatching {
                ProcessBuilder(listOf(SHELL) + PLAIN.split(' ') + listOf("-Command", OFF))
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor(120, TimeUnit.SECONDS)
            }
            if (!on) menu.deleteRecursively()
        }
        return on
    }

    /** Puts this version's part in place. Windows may be using the one before, which can't be replaced then, but can be moved. */
    fun refresh() {
        now.mkdirs()
        now.listFiles { f -> f.extension == "old" }?.forEach(File::delete)
        for (name in listOf("FilexMenu.dll", "filex.ico")) runCatching {
            val new = File(from, name)
            val there = File(now, name)
            if (there.isFile && there.readBytes().contentEquals(new.readBytes())) return@runCatching
            val part = File(now, "$name.new")
            new.copyTo(part, overwrite = true)
            if (there.exists() && !there.delete()) there.renameTo(File(now, "$name.${System.nanoTime()}.old"))
            part.renameTo(there)
        }
        keep(File(menu, "program.txt"), "$program\n")
    }

    /** Who's on the menu, by their id and name. After them there's always [SOMEONE], for anyone who isn't. */
    fun show(devices: List<Pair<String, String>>) {
        keep(File(menu, "devices.txt"), (devices.take(19) + (SOMEONE to "Someone else")).joinToString("") { (id, name) -> "$id\t${name.filterNot(Char::isISOControl)}\n" })
    }

    private fun keep(f: File, text: String) {
        if (runCatching { f.readText() }.getOrNull() == text) return
        f.parentFile.mkdirs()
        runCatching { f.writeText(text) }
    }

    /** What was picked on the menu since the last time: who it's for, and the files and folders. */
    fun take(): List<Pair<String, List<File>>> = notes.listFiles { f -> f.extension == "txt" }.orEmpty().sortedBy(File::lastModified).mapNotNull { f ->
        // Nobody expects something from yesterday to be sent once Filex opens.
        val fresh = System.currentTimeMillis() - f.lastModified() < 120_000
        val lines = runCatching { f.readLines() }.getOrDefault(emptyList())
        // One that can't be taken away would come back again and again.
        if (!f.delete() || !fresh || lines.size < 2) null else lines[0] to lines.drop(1).map(::File).filter { it.isAbsolute && it.exists() }
    }

    companion object {
        const val SOMEONE = "other"
        private const val KEY = "HKCU\\Software\\Classes\\Local Settings\\Software\\Microsoft\\Windows\\CurrentVersion\\AppModel\\Repository\\Packages"
        private const val PLAIN = "-NoProfile -NonInteractive"
        private const val OFF = "Get-Process dllhost -ErrorAction SilentlyContinue | Where-Object { \$_.Modules.ModuleName -contains 'FilexMenu.dll' } | Stop-Process -Force; " +
            "Get-AppxPackage Filex.Menu | Remove-AppxPackage"
        private val SHELL get() = "${System.getenv("SystemRoot") ?: "C:\\Windows"}\\System32\\WindowsPowerShell\\v1.0\\powershell.exe"

        private fun quoted(f: File) = "'${f.absolutePath.replace("'", "''")}'"

        private fun wait(seconds: Int, what: () -> Boolean) {
            val end = System.nanoTime() + seconds * 1_000_000_000L
            while (!what() && System.nanoTime() < end) Thread.sleep(500)
        }

        /** Returns once the person has answered: false when they said no. */
        private fun asAdmin(program: String, words: String): Boolean {
            val shell = Native("shell32")
            val said = Native("ole32").numbers("CoInitializeEx", 'I', "LI").invokeWithArguments(0L, 6) as Int
            val how = shell.numbers("ShellExecuteW", 'L', "LLLLLI").invokeWithArguments(
                0L, shell.address(shell.text("runas")), shell.address(shell.text(program)), shell.address(shell.text(words)), 0L, 0,
            ) as Long
            if (said >= 0) Native("ole32").numbers("CoUninitialize", 'I', "").invokeWithArguments()
            return how > 32
        }
    }
}

package app.filex.desktop

import app.filex.core.Itself
import app.filex.core.Seal
import java.io.File

/** The Filex on this computer. Nothing else checks who an installer is from, so that happens here. */
fun itself(build: Int, home: File): Itself {
    val kind = if (System.getProperty("os.arch") == "aarch64") "win-arm64" else "win-x64"
    fun real(f: File, build: Int) = runCatching { Seal.of(f) }.getOrNull()?.let { it.kind == kind && it.build == build } == true
    return Itself(kind, build, own = { runCatching { installer() }.getOrNull()?.takeIf { real(it, build) } }, real = ::real, install = { install(it, home) })
}

/** Must be the same as in build.gradle.kts. */
private const val FAMILY = "{5D0C7F0E-2D5B-4A0C-9A53-6A7C1F6E8B21}"

/** Windows keeps the file that Filex was installed with. */
internal fun installer(): File? {
    if (!onWindows) return null
    val msi = Native("msi")
    for (n in 0 until 20) {
        val product = msi.space(39 * 2)
        if (msi.numbers("MsiEnumRelatedProductsW", 'I', "LIIL").invokeWithArguments(msi.address(msi.text(FAMILY)), 0, n, product) as Int != 0) return null
        val path = msi.space(2048)
        val size = msi.space(4)
        msi.look(size, 4).putInt(0, 1024)
        val got = msi.numbers("MsiGetProductInfoW", 'I', "LLLL")
            .invokeWithArguments(product, msi.address(msi.text("LocalPackage")), path, size) as Int
        if (got != 0) continue
        val chars = msi.look(path, 2048).asCharBuffer()
        File(String(CharArray(msi.look(size, 4).getInt(0)) { chars[it] })).takeIf { it.isFile }?.let { return it }
    }
    return null
}

/** The installer asks Filex to quit by itself. Whether that worked or not, Filex opens again afterwards. */
private fun install(file: File, home: File) {
    val program = System.getProperty("jpackage.app-path") ?: return
    val script = File(home, "updates/install.cmd")
    // The names come from outside, because a script can't have every letter in it that a name can.
    script.writeText("@echo off\r\nmsiexec /i \"%FILEX_MSI%\" /passive /norestart\r\nstart \"\" \"%FILEX_EXE%\"\r\n")
    ProcessBuilder(File(System.getenv("SystemRoot") ?: "C:\\Windows", "System32\\cmd.exe").path, "/d", "/c", script.path).apply {
        environment()["FILEX_MSI"] = file.absolutePath
        environment()["FILEX_EXE"] = program
        // Or Windows can't replace the folder that Filex runs in.
        directory(home)
        redirectErrorStream(true)
        redirectOutput(ProcessBuilder.Redirect.DISCARD)
    }.start()
}

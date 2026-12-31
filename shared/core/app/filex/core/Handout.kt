package app.filex.core

import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Collections
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/** How it's going: how many devices have opened the page, and how many of the files have gone out whole. */
data class Taken(val devices: Int = 0, val files: Int = 0, val busy: Boolean = false)

/**
 * A small web page with [files] on it, for someone nearby who doesn't have Filex. It's only there on the network that
 * [address] belongs to, only for whoever has the link, and only until it's closed. There's nothing to send or change on
 * it. A browser can't check who it's talking to on a home network, so unlike everything else in Filex this isn't
 * encrypted, and it only ever starts when the person asks for it.
 */
class Handout(
    private val files: List<OutFile>, private val from: String, address: InetAddress,
    private val open: (Any) -> InputStream?, private val onTaken: (Taken) -> Unit,
) : AutoCloseable {
    private val key = Handshake.random(16).let { b -> b.joinToString("") { "%02x".format(it) } }
    private val door = ServerSocket().apply {
        require(Lan.isPrivate(address)) { "not a network at home" }
        bind(InetSocketAddress(address, 0), 32)
    }
    val url = "http://${address.hostAddress}:${door.localPort}/$key"
    private val sockets = Collections.synchronizedSet(HashSet<Socket>())
    private val seen = HashSet<InetAddress>()
    private val whole = HashSet<Int>()
    private var going = 0
    @Volatile private var closed = false

    init {
        thread(name = "filex-handout", isDaemon = true) {
            while (!closed) {
                val s = runCatching { door.accept() }.getOrNull() ?: if (closed || door.isClosed) break else continue
                if (!Lan.isPrivate(s.inetAddress) || synchronized(sockets) { sockets.size >= MOST || sockets.count { it.inetAddress == s.inetAddress } >= MOST_EACH }) {
                    runCatching { s.close() }
                    continue
                }
                sockets += s
                if (closed) runCatching { s.close() }
                thread(name = "filex-handout-one", isDaemon = true) {
                    runCatching { serve(s) }
                    runCatching { s.close() }
                    sockets -= s
                }
            }
        }
    }

    override fun close() {
        closed = true
        runCatching { door.close() }
        synchronized(sockets) { sockets.toList() }.forEach { runCatching { it.close() } }
    }

    private fun tell(change: () -> Unit) = synchronized(whole) {
        change()
        if (!closed) onTaken(Taken(seen.size, whole.size, going > 0))
    }

    private class Ask(val get: Boolean, val path: String, val range: String?)

    private fun read(s: Socket): Ask? {
        // The whole of it has to be there in time, not just one more letter now and then.
        val until = System.nanoTime() + 10_000_000_000
        val inp = s.getInputStream()
        val text = StringBuilder()
        while (!text.endsWith("\r\n\r\n")) {
            val left = (until - System.nanoTime()) / 1_000_000
            if (left <= 0 || text.length > 8_000) return null
            s.soTimeout = left.toInt().coerceAtLeast(1)
            text.append(inp.read().also { if (it < 0) return null }.toChar())
        }
        val lines = text.split("\r\n")
        val first = lines[0].split(' ')
        if (first.size != 3 || first[0] != "GET" && first[0] != "HEAD") return null
        return Ask(first[0] == "GET", first[1], lines.firstOrNull { it.startsWith("Range:", ignoreCase = true) }?.substringAfter(':')?.trim())
    }

    private fun serve(s: Socket) {
        val ask = read(s) ?: return
        val steps = ask.path.removePrefix("/").split('/')
        val out = BufferedOutputStream(s.getOutputStream(), 1 shl 16)
        if (!MessageDigest.isEqual(steps[0].toByteArray(), key.toByteArray()) || steps.size > 3) return head(out, "404 Not Found", listOf("Content-Length: 0")).also { out.flush() }
        val what = steps.getOrNull(1).orEmpty()
        val n = what.toIntOrNull()
        when {
            what.isEmpty() -> {
                val page = page().toByteArray()
                head(out, "200 OK", listOf("Content-Type: text/html; charset=utf-8", "Content-Length: ${page.size}"))
                if (ask.get) {
                    out.write(page)
                    tell { seen += s.inetAddress }
                }
            }
            what == "all" && steps.size == 2 -> {
                head(out, "200 OK", listOf("Content-Type: application/zip", saveAs("Filex.zip")))
                if (ask.get) during { zip(out) }
            }
            n != null && n in files.indices -> file(out, ask, n, save = steps.getOrNull(2) == "save")
            else -> head(out, "404 Not Found", listOf("Content-Length: 0"))
        }
        out.flush()
    }

    private fun during(what: () -> Unit) {
        tell { going++ }
        try { what() } finally { tell { going-- } }
    }

    private fun head(out: OutputStream, status: String, lines: List<String>) {
        val all = listOf("HTTP/1.1 $status") + lines + listOf(
            "Connection: close", "Cache-Control: no-store", "X-Content-Type-Options: nosniff", "Referrer-Policy: no-referrer", "X-Robots-Tag: noindex",
            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
        )
        out.write((all.joinToString("\r\n") + "\r\n\r\n").toByteArray())
    }

    private fun saveAs(name: String) = "Content-Disposition: attachment; filename=\"${name.map { if (it.code in 32..126 && it !in "\"\\%;") it else '_' }.joinToString("")}\"; filename*=UTF-8''${URLEncoder.encode(name, "UTF-8").replace("+", "%20")}"

    private fun file(out: OutputStream, ask: Ask, n: Int, save: Boolean) {
        val f = files[n]
        val inp = open(f.ref) ?: return head(out, "404 Not Found", listOf("Content-Length: 0"))
        inp.use {
            // Only what a browser shows as it is. Anything else might do something.
            val shows = !save && shows(f)
            val about = listOf("Content-Type: ${if (shows) f.mime else "application/octet-stream"}") + (if (shows) emptyList() else listOf(saveAs(f.name)))
            if (f.size < 0) {
                head(out, "200 OK", about)
                if (ask.get) during { inp.copyTo(out, 1 shl 16); tell { whole += n } }
                return
            }
            val part = range(ask.range, f.size)
            if (ask.range != null && part == null && ask.range.startsWith("bytes=") && !ask.range.contains(',')) return head(out, "416 Range Not Satisfiable", listOf("Content-Range: bytes */${f.size}", "Content-Length: 0"))
            val from = part?.first ?: 0
            val to = part?.last ?: (f.size - 1)
            head(
                out, if (part == null) "200 OK" else "206 Partial Content",
                about + listOf("Accept-Ranges: bytes", "Content-Length: ${to - from + 1}") + (if (part == null) emptyList() else listOf("Content-Range: bytes $from-$to/${f.size}")),
            )
            if (ask.get) during {
                skip(inp, from)
                copy(inp, out, to - from + 1)
                out.flush()
                if (to == f.size - 1) tell { whole += n }
            }
        }
    }

    private fun shows(f: OutFile) = f.mime in SHOWS

    /** Just as much as was promised. If the file is shorter by now, it breaks off, and the browser says that it failed. */
    private fun copy(inp: InputStream, out: OutputStream, size: Long) {
        val b = ByteArray(1 shl 16)
        var left = size
        while (left > 0) {
            val n = inp.read(b, 0, minOf(left, b.size.toLong()).toInt())
            if (n < 0) throw IOException("it's shorter now")
            out.write(b, 0, n)
            left -= n
        }
    }

    private fun skip(inp: InputStream, n: Long) {
        var left = n
        while (left > 0) left -= inp.skip(left).let { if (it > 0) it else if (inp.read() < 0) throw IOException("it's shorter now") else 1 }
    }

    /** Everything in one file, not compressed, with the folders as they are. */
    private fun zip(out: OutputStream) {
        val zip = ZipOutputStream(out).apply { setLevel(Deflater.NO_COMPRESSION) }
        val taken = HashSet<String>()
        for (f in files) {
            val dir = Protocol.safePath(f.dir).let { if (it.isEmpty()) "" else "$it/" }
            val name = numbered(Protocol.safeName(f.name)).map { dir + it }.first { taken.add(it.lowercase()) }
            zip.putNextEntry(ZipEntry(name))
            (open(f.ref) ?: throw IOException("can't read ${f.name}")).use { if (f.size >= 0) copy(it, zip, f.size) else it.copyTo(zip, 1 shl 16) }
            zip.closeEntry()
        }
        // Without its end it doesn't open, so nobody takes half of it for all of it.
        zip.finish()
        out.flush()
        tell { whole += files.indices }
    }

    private fun page(): String {
        val rows = files.take(MOST_ROWS).withIndex().joinToString("") { (n, f) ->
            val name = plain((if (f.dir.isEmpty()) "" else f.dir + "/") + f.name)
            val link = if (shows(f)) "<a class=n href=\"/$key/$n\">$name</a>" else "<span class=n>$name</span>"
            "<li><div>$link<small>${if (f.size >= 0) size(f.size) else ""}</small></div><a class=b href=\"/$key/$n/save\">Save</a></li>"
        }
        val all = if (files.size > 1) "<a class=\"b all\" href=\"/$key/all\">Save all ${files.size} in one file</a>" else ""
        val tip = if (files.any(::shows)) "<p>On an iPhone, open a photo and hold it to save it to Photos.</p>" else ""
        val more = if (files.size > MOST_ROWS) "<p>The rest is in the one file with everything.</p>" else ""
        return """<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>From ${plain(from)}</title><style>
:root{color-scheme:light dark;--b:#f6f4fb;--c:#fff;--i:#17151f;--s:#6b6779}@media(prefers-color-scheme:dark){:root{--b:#0f0e14;--c:#1c1a24;--i:#f4f2fa;--s:#a19db0}}
*{box-sizing:border-box}body{margin:0;background:var(--b);color:var(--i);font:17px/1.45 system-ui,sans-serif}main{max-width:560px;margin:auto;padding:40px 22px}h1{font-size:32px;line-height:1.15;letter-spacing:-.5px;margin:0 0 6px}p{color:var(--s);margin:0 0 18px;font-size:15px}
ul{list-style:none;margin:18px 0;padding:4px 0;background:var(--c);border-radius:22px}li{display:flex;align-items:center;gap:12px;padding:10px 10px 10px 18px}li div{flex:1;min-width:0}.n{display:block;overflow-wrap:anywhere;color:inherit;font-weight:600}small{color:var(--s)}
.b{display:inline-block;padding:11px 18px;border-radius:99px;background:var(--b);color:var(--i);font-weight:600;text-decoration:none;white-space:nowrap}.all{display:block;text-align:center;background:var(--i);color:var(--b);padding:16px}
</style></head><body><main><h1>From ${plain(from)}</h1><p>${files.size} ${if (files.size == 1) "file" else "files"}. This page is gone when they close it.</p>$all<ul>$rows</ul>$more$tip</main></body></html>"""
    }

    private fun plain(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

    private fun size(n: Long): String = if (n < 1_000_000) "${(n + 999) / 1000} KB" else if (n < 1_000_000_000) "%.1f MB".format(java.util.Locale.UK, n / 1e6) else "%.2f GB".format(java.util.Locale.UK, n / 1e9)

    companion object {
        private const val MOST = 24
        private const val MOST_EACH = 10
        private const val MOST_ROWS = 2_000
        private val SHOWS = setOf("image/jpeg", "image/png", "image/gif", "image/webp", "image/heic", "image/heif", "image/avif", "video/mp4", "video/quicktime", "audio/mpeg", "audio/flac", "audio/mp4", "audio/x-m4a")

        internal fun range(text: String?, size: Long): LongRange? {
            val m = Regex("bytes=(\\d{0,18})-(\\d{0,18})").matchEntire(text ?: return null) ?: return null
            val (a, b) = m.destructured
            val r = when {
                a.isEmpty() && b.isEmpty() -> return null
                a.isEmpty() -> (size - b.toLong()).coerceAtLeast(0) until size
                else -> a.toLong()..minOf(if (b.isEmpty()) Long.MAX_VALUE else b.toLong(), size - 1)
            }
            return r.takeIf { it.first in 0..it.last && it.last < size }
        }

        /** The addresses here that somebody nearby could reach, the likeliest first: a hotspot of this device, and then the network it's on. */
        fun addresses(): List<InetAddress> {
            val all = Lan.addresses().map { it.address }.distinct()
            // Finds out which way things would go. Nothing is sent.
            val usual = runCatching { DatagramSocket().use { it.connect(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 1)), 9)); it.localAddress } }.getOrNull()
            fun rank(a: InetAddress) = when {
                a.hostAddress == "192.168.137.1" || HOTSPOT.any { (runCatching { NetworkInterface.getByInetAddress(a)?.name }.getOrNull() ?: "").startsWith(it) } -> 0
                a == usual -> 1
                a.isLinkLocalAddress -> 3
                else -> 2
            }
            return all.sortedBy(::rank)
        }

        private val HOTSPOT = listOf("ap", "swlan", "softap", "wlan1", "wlan2")
    }
}

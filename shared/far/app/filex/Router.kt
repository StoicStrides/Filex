package app.filex

import app.filex.core.Lan
import app.filex.core.Straight
import app.filex.core.Streams
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Asks the router at home for a way in from outside, in the two languages that routers have for that: UPnP and NAT-PMP.
 * It only ever talks to the router itself, never to anyone on the internet. The router forgets about it after an hour, in
 * case Filex can't say goodbye.
 */
class Router(
    /** The router's address, where the device knows that. Otherwise it's taken to be the first or the last one at home. */
    private val gateway: () -> InetAddress? = { null },
    private val wellKnown: Int = 1900,
    private val pmp: Int = 5351,
    /** Whether an address may be used. Only different in tests, which can't reach the internet. */
    private val fits: (InetAddress) -> Boolean = Straight::isPublic,
) : Straight {
    private class Way(val outside: InetAddress, val port: Int, val close: () -> Unit)

    override fun open(onStreams: (Streams) -> Unit): Straight.Door? {
        val home = Lan.addresses().map { it.address }.filterIsInstance<Inet4Address>().ifEmpty { return null }
        val door = ServerSocket(0, 16)
        val way = runCatching { upnp(home, door.localPort) ?: natPmp(home, door.localPort) }.getOrNull()
        if (way == null) {
            door.close()
            return null
        }
        thread(name = "filex-door", isDaemon = true) {
            while (true) {
                val s = try {
                    door.accept()
                } catch (_: IOException) {
                    break
                }
                runCatching { onStreams(Lan.streams(s)) }.onFailure { runCatching { s.close() } }
            }
        }
        return object : Straight.Door {
            override val address = "${way.outside.hostAddress}:${way.port}"
            private var closed = false
            override fun close() {
                if (synchronized(this) { closed.also { closed = true } }) return
                runCatching { door.close() }
                thread(name = "filex-door-close") { runCatching(way.close) }
            }
        }
    }

    override fun dial(address: String): Streams {
        val (to, port) = Straight.parse(address)?.takeIf { fits(it.first) } ?: throw IOException("not an address")
        val s = Socket()
        try {
            s.connect(InetSocketAddress(to, port), 6_000)
            return Lan.streams(s)
        } catch (e: IOException) {
            runCatching { s.close() }
            throw e
        }
    }

    // --- UPnP ------------------------------------------------------------------------------

    private class Service(val host: InetAddress, val port: Int, val path: String, val type: String)

    private fun upnp(home: List<Inet4Address>, port: Int): Way? {
        for (place in find(home)) {
            val service = runCatching { service(place) }.getOrNull() ?: continue
            val outside = runCatching { ask(service, "GetExternalIPAddress").second.let { inside(it, "NewExternalIPAddress") } }.getOrNull()
                ?.let { Straight.parse("$it:1") }?.first?.takeIf(fits) ?: continue
            var at = port
            repeat(4) {
                val me = mine(service)
                fun add(seconds: Int) = ask(
                    service, "AddPortMapping", "NewRemoteHost" to "", "NewExternalPort" to "$at", "NewProtocol" to "TCP", "NewInternalPort" to "$port",
                    "NewInternalClient" to me.hostAddress!!, "NewEnabled" to "1", "NewPortMappingDescription" to "Filex", "NewLeaseDuration" to "$seconds",
                )
                var (code, said) = add(LEASE)
                // Some older ones only do this for good, so then it depends on saying goodbye.
                if (code != 200 && inside(said, "errorCode") == "725") add(0).let { code = it.first; said = it.second }
                val taken = at
                if (code == 200) return Way(outside, taken) { ask(service, "DeletePortMapping", "NewRemoteHost" to "", "NewExternalPort" to "$taken", "NewProtocol" to "TCP") }
                // Somebody else at home has that one.
                if (inside(said, "errorCode") != "718") return@repeat
                at = Random.nextInt(20_000, 60_000)
            }
        }
        return null
    }

    /** Where the router describes itself. Only the one that answered may be there, and only at home. */
    private fun find(home: List<Inet4Address>): List<Pair<InetAddress, String>> {
        val found = Collections.synchronizedSet(LinkedHashSet<Pair<InetAddress, String>>())
        val known = gateway()
        home.map { me ->
            thread(name = "filex-router", isDaemon = true) {
                runCatching {
                    DatagramSocket(InetSocketAddress(me, 0)).use { s ->
                        val to = InetAddress.getByName("239.255.255.250")
                        val until = System.nanoTime() + 2_500_000_000
                        var round = 0
                        s.soTimeout = 500
                        while (System.nanoTime() < until && found.isEmpty()) {
                            if (round++ % 2 == 0) for (n in 1..2) {
                                val call = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: urn:schemas-upnp-org:device:InternetGatewayDevice:$n\r\n\r\n".toByteArray()
                                // Some routers only listen to one of these.
                                s.send(DatagramPacket(call, call.size, to, wellKnown))
                                if (known != null) runCatching { s.send(DatagramPacket(call, call.size, known, wellKnown)) }
                            }
                            val p = DatagramPacket(ByteArray(2048), 2048)
                            if (runCatching { s.receive(p) }.isFailure || !Lan.isPrivate(p.address)) continue
                            val said = String(p.data, 0, p.length)
                            val at = Regex("(?im)^location:\\s*(http://\\S+)").find(said)?.groupValues?.get(1) ?: continue
                            if ("InternetGatewayDevice" in said) found += p.address to at
                        }
                    }
                }
            }
        }.forEach { it.join(4_000) }
        return synchronized(found) { found.toList() }.sortedBy { if (it.first == known) 0 else 1 }
    }

    private fun service(place: Pair<InetAddress, String>): Service? {
        val (host, url) = place
        val (port, path) = split(url, host) ?: return null
        val (code, page) = http(host, port, "GET $path HTTP/1.1")
        if (code != 200) return null
        return Regex("<service>(.*?)</service>", RegexOption.DOT_MATCHES_ALL).findAll(page).mapNotNull { m ->
            val type = inside(m.value, "serviceType")?.takeIf { t -> WANTED.any { it in t } && t.none { it in "\"<>\r\n" } } ?: return@mapNotNull null
            val at = inside(m.value, "controlURL")?.takeIf { c -> c.none { it <= ' ' } } ?: return@mapNotNull null
            if (at.startsWith("http://")) split(at, host)?.let { Service(host, it.first, it.second, type) } else Service(host, port, if (at.startsWith("/")) at else "/$at", type)
        }.minByOrNull { s -> WANTED.indexOfFirst { it in s.type } }
    }

    /** The port and the rest of an address, if it's on that same router. */
    private fun split(url: String, host: InetAddress): Pair<Int, String>? {
        val m = Regex("http://([0-9.]+)(?::(\\d{1,5}))?(/\\S*)?").matchEntire(url) ?: return null
        if (m.groupValues[1] != host.hostAddress) return null
        return (m.groupValues[2].ifEmpty { "80" }.toInt().takeIf { it in 1..65535 } ?: return null) to m.groupValues[3].ifEmpty { "/" }
    }

    private fun ask(s: Service, what: String, vararg with: Pair<String, String>): Pair<Int, String> {
        val body = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>" +
            "<u:$what xmlns:u=\"${s.type}\">" + with.joinToString("") { (k, v) -> "<$k>$v</$k>" } + "</u:$what></s:Body></s:Envelope>"
        return http(s.host, s.port, "POST ${s.path} HTTP/1.1", "Content-Type: text/xml; charset=\"utf-8\"\r\nSOAPAction: \"${s.type}#$what\"\r\n", body)
    }

    private fun inside(page: String, tag: String) = Regex("<(?:\\w+:)?$tag[^>]*>\\s*(.*?)\\s*</(?:\\w+:)?$tag>", RegexOption.DOT_MATCHES_ALL).find(page)?.groupValues?.get(1)

    /** This device's own address on the way to the router. */
    private fun mine(s: Service) = Socket().use { it.connect(InetSocketAddress(s.host, s.port), 3_000); it.localAddress }

    /** As little of it as a router needs. Android wouldn't do this by itself, because it isn't encrypted. */
    private fun http(host: InetAddress, port: Int, first: String, more: String = "", body: String = ""): Pair<Int, String> = Socket().use { s ->
        s.connect(InetSocketAddress(host, port), 3_000)
        s.soTimeout = 4_000
        s.getOutputStream().run {
            write("$first\r\nHost: ${host.hostAddress}:$port\r\nConnection: close\r\n${more}Content-Length: ${body.toByteArray().size}\r\n\r\n$body".toByteArray())
            flush()
        }
        val all = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        val until = System.nanoTime() + 8_000_000_000
        val inp = s.getInputStream()
        while (all.size() < 300_000 && System.nanoTime() < until) {
            val n = try {
                inp.read(buffer)
            } catch (_: IOException) {
                break
            }
            if (n < 0) break
            all.write(buffer, 0, n)
            // Not every router hangs up when it's done.
            val text = all.toString("ISO-8859-1")
            val head = text.indexOf("\r\n\r\n")
            val length = Regex("(?im)^content-length:\\s*(\\d+)").find(text.take(maxOf(head, 0)))?.groupValues?.get(1)?.toIntOrNull()
            if (head >= 0 && length != null && all.size() >= head + 4 + length) break
        }
        val text = all.toString("UTF-8")
        (Regex("HTTP/1\\.\\d (\\d{3})").find(text)?.groupValues?.get(1)?.toInt() ?: 0) to text.substringAfter("\r\n\r\n", "")
    }

    // --- NAT-PMP ---------------------------------------------------------------------------

    private fun natPmp(home: List<Inet4Address>, port: Int): Way? {
        val routers = listOfNotNull(gateway()).ifEmpty { home.flatMap { me -> listOf(1, 254).map { n -> InetAddress.getByAddress(me.address.also { it[3] = n.toByte() }) } } - home.toSet() }
        for (r in routers.distinct().take(4)) {
            val outside = speak(r, byteArrayOf(0, 0), 12)?.let { InetAddress.getByAddress(it.copyOfRange(8, 12)) }?.takeIf(fits) ?: continue
            fun map(outer: Int, seconds: Int) = speak(r, ByteBuffer.allocate(12).put(0).put(2).putShort(0).putShort(port.toShort()).putShort(outer.toShort()).putInt(seconds).array(), 16)
            val got = map(port, LEASE) ?: continue
            return Way(outside, ByteBuffer.wrap(got).getShort(10).toInt() and 0xFFFF) { map(0, 0) }
        }
        return null
    }

    /** One question and its answer, which only counts when it comes from the router and says that it worked. */
    private fun speak(router: InetAddress, what: ByteArray, size: Int): ByteArray? = DatagramSocket().use { s ->
        s.connect(router, pmp)
        for (wait in listOf(250, 500, 1_000)) {
            runCatching { s.send(DatagramPacket(what, what.size)) }
            s.soTimeout = wait
            val p = DatagramPacket(ByteArray(64), 64)
            if (runCatching { s.receive(p) }.isFailure) continue
            val said = p.data.copyOf(p.length)
            if (said.size >= size && said[1] == (what[1] + 128).toByte()) return said.takeIf { ByteBuffer.wrap(it).getShort(2).toInt() == 0 }
        }
        return null
    }

    private companion object {
        val LEASE = TimeUnit.HOURS.toSeconds(1).toInt()
        val WANTED = listOf(":WANIPConnection:", ":WANPPPConnection:")
    }
}

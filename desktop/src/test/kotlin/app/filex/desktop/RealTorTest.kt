package app.filex.desktop

import app.filex.Node
import app.filex.Onion
import app.filex.core.Streams
import app.filex.core.trace
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random

class RealTorTest {
    private val t0 = System.nanoTime()
    private val out = StringBuilder()
    private fun note(x: String) = synchronized(out) { out.append("${(System.nanoTime() - t0) / 100_000_000 / 10.0} $x\n") }.let { }
    private val timer = Executors.newSingleThreadScheduledExecutor()

    private fun first() {
        val nodes = List(2) { Tor(Tor.program()!!, kotlin.io.path.createTempDirectory("try").toFile()) }
        nodes.forEach { n -> val up = CountDownLatch(1); n.open { if (it == 100) up.countDown() }; up.await(100, TimeUnit.SECONDS) }
        note("up")
        for (round in 1..4) for (first in listOf("caller", "both", "host")) {
            val seed = Random.nextBytes(32)
            val door = nodes[0].host(seed) { s -> thread(isDaemon = true) { runCatching {
                note("  host in")
                if (first != "caller") { s.output.write(ByteArray(8) { 1 }); s.output.flush() }
                DataInputStream(s.input).readFully(ByteArray(8)); note("  host read")
                if (first == "caller") s.output.write(ByteArray(8) { 1 })
            }.onFailure { note("  host $it") } } }
            Thread.sleep(3_000)
            var tries = 0
            var hung = 0
            for (i in 1..8) {
                nodes[1].await()
                tries++
                val s = runCatching { nodes[1].dial(Onion.address(seed), 30) }.onFailure { note("  caller $it") }.getOrNull() ?: continue
                note("  through")
                timer.schedule({ s.close() }, 12, TimeUnit.SECONDS)
                val ok = runCatching {
                    if (first != "host") { s.output.write(ByteArray(8) { 2 }); s.output.flush() }
                    DataInputStream(s.input).readFully(ByteArray(8)); note("  caller read")
                    if (first == "host") s.output.write(ByteArray(8) { 2 })
                }.onFailure { note("  caller $it") }.isSuccess
                Thread.sleep(500)
                s.close()
                if (ok) break
                hung++
            }
            note("$first: tries $tries, hung $hung")
            door.close()
        }
        nodes.forEach { it.quit() }
    }

    private inner class Side(val n: Int) {
        val main = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }
        val home = kotlin.io.path.createTempDirectory("side").toFile()
        val store = Store(home).apply { folder = File(home, "Downloads") }
        val desk = Desk(store, home, { main.execute(it) }, 47_810 + n, 47_820 + 4 * n, node = Logged(Tor(Tor.program()!!, File(home, "tor"))))
        fun <R> on(f: Desk.() -> R): R = main.submit(Callable { desk.f() }).get()
        val state get() = on { state }
        inner class Logged(private val real: Node) : Node by real {
            override fun dial(address: String, seconds: Long, lane: Int): Streams {
                note("  $n calls ${address.take(4)}")
                val r = runCatching { real.dial(address, seconds, lane) }
                note("  $n called ${address.take(4)}: ${r.exceptionOrNull() ?: "through"}")
                return r.getOrThrow()
            }
        }
    }

    private fun meetings() {
        trace = { note("    $it") }
        for (round in 1..9) {
            val sides = List(2) { Side(it) }
            val (a, b) = sides
            note("round $round")
            val from = synchronized(out) { out.length }
            sides.forEach { it.on { start(); meet() } }
            b.on { enter(a.state.meet!!.code) }
            val end = System.nanoTime() + 150_000_000_000
            while (System.nanoTime() < end && !sides.all { it.state.code != null }) Thread.sleep(50)
            val met = sides.all { it.state.code != null }
            note("round $round met=$met ${sides.map { "tor=${it.state.tor} meet=${it.state.meet?.link}" }}")
            // Only the details of what went wrong.
            if (met) synchronized(out) { val end = out.substring(out.lastIndexOf("\n", out.length - 2) + 1); out.setLength(from); out.append(end) }
            sides.forEach { it.on { stop() } }
            Thread.sleep(2_000)
        }
    }

    @Test fun tryIt() {
        assumeTrue(System.getenv("FILEX_TRY") != null)
        runCatching { if (System.getenv("FILEX_TRY") == "first") first() else meetings() }.onFailure { note(it.stackTraceToString()) }
        File(System.getenv("FILEX_TRY_OUT")).writeText(out.toString())
    }
}

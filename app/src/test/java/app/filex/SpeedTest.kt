package app.filex

import app.filex.core.Streams
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

/** How much the real Tor network carries, over one route and over several. Only for measuring. */
class SpeedTest {
    @Before fun onlyWhenAsked() = assumeTrue(System.getenv("FILEX_TOR_SPEED") != null)

    @Test fun `several routes at once`() {
        val nodes = List(2) { TorTest.Real(it) }
        nodes.forEach { n -> var p = 0; n.open { p = it }; until("Tor", 120) { p == 100 } }
        val seed = Random.nextBytes(32)
        val address = Onion.address(seed)
        val got = AtomicLong()
        val visitors = CopyOnWriteArrayList<Streams>()
        val door = nodes[0].host(seed) { s ->
            visitors += s
            thread(isDaemon = true) {
                val b = ByteArray(1 shl 16)
                runCatching { while (true) { val n = s.input.read(b); if (n < 0) break; got.addAndGet(n.toLong()) } }
            }
        }
        until("found", 200) { runCatching { nodes[1].dial(address, 20, 0).close() }.isSuccess }
        for (round in 1..2) for (lanes in listOf(1, 2, 4, 6, 8, 12, 16)) {
            val t = System.nanoTime()
            val open = CopyOnWriteArrayList<Streams>()
            val calls = List(lanes) { l -> thread(isDaemon = true) { runCatching { nodes[1].dial(address, 30, round * 1000 + lanes * 100 + l) }.onSuccess { open += it } } }
            calls.forEach { it.join() }
            val ready = (System.nanoTime() - t) / 1_000_000_000.0
            val block = Random.nextBytes(1 shl 14)
            var going = true
            open.forEach { s -> thread(isDaemon = true) { runCatching { while (going) s.output.write(block) } } }
            Thread.sleep(6_000)
            val a = got.get()
            val from = System.nanoTime()
            Thread.sleep(12_000)
            val speed = (got.get() - a) / ((System.nanoTime() - from) / 1e9) / 1e6
            going = false
            open.forEach { runCatching { it.close() } }
            println("SPEED round $round: ${open.size} of $lanes routes, ready in %.1f s: %.2f MB/s".format(ready, speed))
            Thread.sleep(2_000)
        }
        door.close()
    }
}

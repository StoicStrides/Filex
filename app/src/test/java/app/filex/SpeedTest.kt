package app.filex

import app.filex.core.Link
import app.filex.core.OutFile
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

/** How fast Filex sends over the real Tor network, over one route and over several. Only for measuring. */
class SpeedTest {
    @get:Rule val tmp = TemporaryFolder()

    @Before fun onlyWhenAsked() = assumeTrue(System.getenv("FILEX_TOR_SPEED") != null)

    @Test fun `one route and several`() {
        val secret = Random.nextBytes(32)
        val (a, b) = listOf('a' to "Oppo", 'b' to "Mum").mapIndexed { i, (c, name) ->
            FarPhone(c.toString().repeat(16), name, tmp.newFolder(), TorTest.Real(i), quietMs = 60_000, waitMs = 4_000L..60_000L)
        }
        a.secrets[b.myId] = secret
        b.secrets[a.myId] = secret
        a.on { far.set(listOf(b.myId)) }
        b.on { far.set(listOf(a.myId)) }
        for (round in 1..3) for (several in listOf(false, true)) {
            listOf(a, b).forEach { it.on { far.open() } }
            until("connected", 300) { a.ready && b.ready }
            Thread.sleep(2_000)
            if (!several) listOf(a, b).forEach { p ->
                val conn = p.on { Link::class.java.getDeclaredField("conn").apply { isAccessible = true }.get(far.everyone.first().link)!! }
                conn.javaClass.getDeclaredField("canSpread").apply { isAccessible = true }.setBoolean(conn, false)
            }
            // Both directions, because only one of them can open routes.
            val (from, to) = if (round % 2 == 1) a to b else b to a
            val size = if (several) 100_000_000 else 20_000_000
            val movie = OutFile(Random.nextBytes(size), "a.mp4", "video/mp4", size.toLong())
            from.send(to, movie)
            until("asked", 60) { to.ask != null }
            val t = System.nanoTime()
            to.answer(true)
            val points = ArrayList<String>()
            var done = 0L
            var next = t + 5_000_000_000
            while (to.saved.isEmpty() && System.nanoTime() - t < 240_000_000_000) {
                Thread.sleep(20)
                if (System.nanoTime() < next) continue
                next += 5_000_000_000
                val now = to.progress!!.doneBytes
                points += "%.1f".format((now - done) / 5e6)
                done = now
            }
            val took = (System.nanoTime() - t) / 1e9
            val right = to.saved.firstOrNull()?.second?.contentEquals(movie.ref as ByteArray)
            println("SPEED ${if (several) "several" else "one route"}: ${size / 1_000_000} MB in %.1f s, %.2f MB/s, right: $right, every 5 s: $points".format(took, size / took / 1e6))
            to.saved.clear()
            listOf(a, b).forEach { it.on { far.close() } }
            Thread.sleep(3_000)
        }
    }
}

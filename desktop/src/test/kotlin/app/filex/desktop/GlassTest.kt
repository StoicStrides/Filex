package app.filex.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import app.filex.Look
import app.filex.Mode
import app.filex.Shards
import app.filex.core.LinkState
import app.filex.core.OutFile
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.swing.SwingUtilities
import kotlin.math.roundToInt

/** What keeps Filex as quick after a day as it is at first. */
class GlassTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ready = LinkState.Ready("Find X9 Ultra", true)

    @Test fun `nothing is drawn any more once nobody has touched it for a while`() {
        for (glass in listOf(true, false)) {
            var s by mutableStateOf(DeskState(link = ready, look = Look(mode = Mode.DARK, glass = glass)))
            lateinit var scene: ImageComposeScene
            fun <T> on(f: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(f) }; return r!!.getOrThrow() }
            on { scene = ImageComposeScene(110, 190, Density(0.25f), coroutineContext = Dispatchers.Main) { DeskScreen(s, DeskActions()) } }
            var t = 0L
            /** How many of so many frames had something new on them. */
            fun drawn(frames: Int, ms: Int) = (1..frames).count { t += ms * 1_000_000L; on { scene.hasInvalidations().also { if (it) scene.render(t).close() } } }
            assertTrue("it's alive, glass: $glass", drawn(50, 16) > 40)
            drawn(400, 90)
            assertEquals("at rest, glass: $glass", 0, drawn(300, 16))
            // Something new wakes it up again, and then it goes back to sleep.
            on { s = s.copy(files = listOf(OutFile(File("a.jpg"), "a.jpg", "image/jpeg", 4)), flashes = 1) }
            assertTrue("awake, glass: $glass", drawn(50, 16) > 40)
            drawn(400, 90)
            assertEquals("at rest again, glass: $glass", 0, drawn(300, 16))
            on { scene.close() }
        }
    }

    @Test fun `it never breaks the same way twice, and always all the way around`() {
        val sizes = listOf(Size(1440f, 3168f) to 3.5f, Size(1080f, 2340f) to 2.8f, Size(400f, 560f) to 1f, Size(3840f, 2100f) to 2f)
        for ((size, dp) in sizes) {
            val seen = HashSet<Any>()
            for (seed in 0L until 150) {
                val flipped = seed % 2 == 1L
                val it = Shards(size, dp, seed, flipped)
                val name = "$size, $seed"
                assertTrue("$name: ${it.shards.size}", it.shards.size in 30..400)
                assertEquals(name, it.shards.map { s -> s.at }.sorted(), it.shards.map { s -> s.at })
                // The last ones need the time to turn over as well, and it ends at 1.3.
                assertTrue(name, it.shards.first().at >= 0f && it.shards.last().at + Shards.TURNS < 1.29f)
                for (some in it.edges) assertEquals(name, some.map { e -> e.at }.sorted(), some.map { e -> e.at })
                val corners = it.shards.flatMap { s -> s.corners }
                assertTrue(name, corners.all { p -> p.x in 0f..size.width && p.y in 0f..size.height })
                // From where they touch to the other side, along both sides.
                val (from, to) = if (flipped) size.height to 0f else 0f to size.height
                assertTrue(name, it.shards.take(8).any { s -> Offset(size.width / 2, from) in s.corners })
                for (p in listOf(Offset(size.width / 2, to), Offset(0f, 0f), Offset(size.width, 0f), Offset(0f, size.height), Offset(size.width, size.height))) assertTrue("$name: $p", p in corners)
                seen.add(it.ends)
            }
            assertEquals("no two are the same", 150, seen.size)
        }
    }

    /** The shader only knows the shapes from these two pictures. */
    @Test fun `every place on the screen knows which shard it is in`() {
        for ((size, dp) in listOf(Size(1440f, 3168f) to 3.5f, Size(3840f, 2100f) to 2f)) for (seed in 0L until 5) {
            val it = Shards(size, dp, seed)
            assertEquals(it.shards.size, it.facts.width)
            val map = it.map.toPixelMap()
            fun at(p: Offset) = map[(p.x * it.scale).toInt(), (p.y * it.scale).toInt()].let { c -> (c.red * 255).roundToInt() + 256 * (c.green * 255).roundToInt() }
            /** How far the middle is from the nearest edge, in dots of the picture. */
            fun thick(s: Shards.Shard) = s.corners.indices.minOf { i ->
                val a = s.corners[i]
                val d = s.corners[(i + 1) % s.corners.size] - a
                ((s.middle.y - a.y) * d.x - (s.middle.x - a.x) * d.y) / d.getDistance()
            } * it.scale
            assertTrue("every edge is the right way around", it.shards.all { s -> thick(s) > 0f })
            val some = it.shards.withIndex().filter { (_, s) -> thick(s) > 1.5f }
            assertTrue("hardly any are too thin to matter", some.size > it.shards.size * 0.9f)
            for ((n, s) in some) assertEquals("$size, $seed", n + 1, at(s.middle))
            // What the words and the files are on stays whole.
            assertEquals(0, at(Offset(size.width / 2, size.height * 0.6f)))
        }
    }

    @Test fun `glass is on until somebody turns it off, also after an update`() {
        val home = tmp.newFolder()
        val store = Store(home)
        assertTrue(store.look.glass)
        store.look = store.look.copy(glow = "Ocean", glass = false)
        assertEquals(Look(glow = "Ocean", haptics = 0, glass = false), Store(home).look)
    }
}

package app.filex.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import app.filex.Look
import app.filex.Mode
import app.filex.Web
import app.filex.core.LinkState
import app.filex.core.OutFile
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.swing.SwingUtilities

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

    @Test fun `every crack is another one, and all of them follow the pulse`() {
        val sizes = listOf(Size(1440f, 3168f) to 3.5f, Size(1080f, 2340f) to 2.8f, Size(400f, 560f) to 1f, Size(3840f, 2100f) to 2f)
        for ((size, dp) in sizes) {
            val seen = HashSet<List<Any>>()
            for (seed in 0L until 300) {
                val web = Web(size, dp, seed)
                val all = web.splinters.flatten()
                assertTrue("enough of them", all.size > 60)
                assertTrue("not too many to draw in time: ${all.size}", all.size < 1_400 && web.shards.size < 700)
                for (some in web.splinters) assertEquals("in order", some.map { it.at }, some.map { it.at }.sorted())
                for (s in all) {
                    assertTrue("$size, $seed: ${s.a} ${s.b}", listOf(s.a.x, s.a.y, s.b.x, s.b.y).all { it.isFinite() && it in -size.maxDimension..2 * size.maxDimension })
                    // All of it is open at the end, which is at 1.3.
                    assertTrue("${s.at}", s.at in 0f..1.26f)
                }
                assertTrue("it starts where they touch", all.minBy { it.at }.a.let { it.y < 1f && kotlin.math.abs(it.x - size.width / 2) < size.width * 0.05f })
                assertTrue("and goes all the way", all.any { it.a.y > size.height * 0.95f })
                seen += all.take(5).map { it.b }
            }
            assertEquals("no two are the same", 300, seen.size)
        }
        assertNotEquals(Web(sizes[0].first, 3f, 1).ends, Web(sizes[0].first, 3f, 2).ends)
    }

    @Test fun `glass is on until somebody turns it off, also after an update`() {
        val home = tmp.newFolder()
        val store = Store(home)
        assertTrue(store.look.glass)
        store.look = store.look.copy(glow = "Ocean", glass = false)
        assertEquals(Look(glow = "Ocean", haptics = 0, glass = false), Store(home).look)
    }
}

package app.filex

import app.filex.core.Kept
import app.filex.core.Recent
import app.filex.core.Recents
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/** The list of what arrived lately. */
class RecentsTest {
    @get:Rule val tmp = TemporaryFolder()
    private var time = 1_000L
    private fun list(f: File) = Recents(f) { time }
    private fun k(n: Any) = Kept("ref/$n", "$n.jpg", "image/jpeg", "Trip", "Pictures/Filex")

    @Test fun `each sender's files stay together, the newest first, also after a restart`() {
        val f = File(tmp.root, "recent.json")
        list(f).run {
            add("a", "Liv", k(1))
            add("b", "Oppo", k(2))
            add("a", "Liv", k(3))
            assertEquals("not before all of it is there", emptyList<Recent>(), all)
            time = 2_000
            end("b")
            end("a")
            end("a")
            end("nobody")
            assertEquals(listOf(Recent("Liv", 1_000, listOf(k(1), k(3))), Recent("Oppo", 1_000, listOf(k(2)))), all)
        }
        list(f).run {
            assertEquals(listOf("Liv", "Oppo"), all.map { it.from })
            moved(mapOf("ref/3" to k("new")))
            assertEquals(listOf(k(1), k("new")), all[0].files)
        }
        assertEquals(k("new"), list(f).all[0].files[1])
        list(f).clear()
        assertEquals(emptyList<Recent>(), list(f).all)
    }

    @Test fun `it doesn't grow forever, and a damaged list is just empty`() {
        val f = File(tmp.root, "recent.json")
        list(f).run {
            repeat(40) { n ->
                add("a", "$n", k(n))
                end("a")
            }
            repeat(5_000) { add("a", "Liv", k(it)) }
            end("a")
            assertEquals(30, all.size)
            assertEquals(listOf(200, 5_000), listOf(all[0].files.size, all[0].count))
        }
        assertEquals(30, list(f).all.size)
        f.writeText(f.readText().take(300))
        assertEquals(emptyList<Recent>(), list(f).all)
    }

    @Test fun `it says when that was`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.UK)
            val zone = ZoneId.of("Europe/London")
            fun at(day: Int, month: Int = 12, year: Int = 2026) = ZonedDateTime.of(year, month, day, 14, 5, 0, 0, zone).toInstant().toEpochMilli()
            val today = java.time.LocalDate.of(2026, 12, 27)
            assertEquals(listOf("14:05", "yesterday 14:05", "3 Dec", "30 Nov 2025"), listOf(at(27), at(26), at(3), at(30, 11, 2025)).map { whenWas(it, today, zone) })
        } finally {
            Locale.setDefault(before)
        }
    }
}

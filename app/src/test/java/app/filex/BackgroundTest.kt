package app.filex

import android.app.Notification
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** What Filex does without its screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackgroundTest {
    private val app get() = ApplicationProvider.getApplicationContext<FilexApp>()

    @Test fun `text can't go anywhere before a computer is paired`() {
        val intent = Intent(Intent.ACTION_PROCESS_TEXT).putExtra(Intent.EXTRA_PROCESS_TEXT, "hello")
        assertTrue(Robolectric.buildActivity(SendTextActivity::class.java, intent).create().get().isFinishing)
        assertEquals("Pair a computer in Filex first", ShadowToast.getTextOfLatestToast())
    }

    @Test fun `staying connected shows that it does, and stops when it's turned off`() {
        Prefs(app, computers = true).remember("0123456789abcdef", ByteArray(32))
        app.engine.setBackground(true)
        val service = Robolectric.buildService(LinkService::class.java, Intent()).create().startCommand(0, 1).get()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Ready for your computer", shadowOf(service).lastForegroundNotification.extras.getString(Notification.EXTRA_TITLE))
        app.engine.setBackground(false)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test fun `it says why a transfer got slow, but only when it did and the phone knows`() {
        assertEquals("Your phone is hot, which slows it down", Slow.reason(2, 2_437, 50))
        assertEquals("Your phone is on 2.4 GHz Wi-Fi, which is slow", Slow.reason(0, 2_437, 50))
        assertEquals("Your phone's Wi-Fi signal is weak here", Slow.reason(1, 5_180, 87))
        assertEquals(null, Slow.reason(1, 5_180, 1_200))
        assertEquals(null, Slow.reason(0, 0, 0))
        shadowOf(app.getSystemService(android.os.PowerManager::class.java)).setCurrentThermalStatus(3)
        val slow = Slow(app)
        fun say(mb: Double, second: Int) = slow.why((mb * 1e6).toLong(), second * 1_000L, home = true)
        assertEquals(List(4) { null }, listOf(say(0.0, 0), say(40.0, 1), say(5.0, 2), say(5.0, 6)))
        assertEquals("Your phone is hot, which slows it down", say(5.0, 8))
        assertEquals("also when nothing moves", "Your phone is hot, which slows it down", say(0.0, 9))
        assertEquals("fast again", null, say(30.0, 10))
        assertEquals("a dip isn't worth a word", null, say(5.0, 11))
    }

    @Test fun `a phone stays awake for as long as files are moving, however long that takes`() {
        LinkService.note.value = LinkService.Note("Getting 1 file from Oppo", "", 10)
        val service = Robolectric.buildService(LinkService::class.java, Intent()).create().startCommand(0, 1)
        fun wait(time: java.time.Duration) = shadowOf(Looper.getMainLooper()).idleFor(time)
        fun awake() = org.robolectric.shadows.ShadowPowerManager.getLatestWakeLock()?.isHeld == true
        wait(java.time.Duration.ofSeconds(1))
        assertTrue(awake())
        for (n in 1..50) {
            wait(java.time.Duration.ofMinutes(5))
            LinkService.note.value = LinkService.Note("Getting 1 file from Oppo", "", 10 + n)
            wait(java.time.Duration.ofSeconds(1))
            assertTrue("after ${n * 5} minutes", awake())
        }
        LinkService.note.value = null
        wait(java.time.Duration.ofSeconds(2))
        assertTrue(!awake())
        service.destroy()
    }
}

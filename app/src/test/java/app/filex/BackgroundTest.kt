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

package app.filex

import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import app.filex.core.LinkState
import app.filex.core.OutFile
import app.filex.core.Progress
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Draws every state of the screen into app/build/screens, and checks the main buttons. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class ScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val ready = LinkState.Ready("Galaxy S25 FE", fast = true)
    private val picked = listOf("IMG_20261222_101500.jpg", "IMG_20261222_101512.jpg", "Christmas menu.pdf")
        .map { OutFile(it, it, "image/jpeg", 4_000_000) }
    private val got = picked.map { Received(Uri.EMPTY, it.name, it.mime) }

    @Test fun `every state draws`() {
        val states = mapOf(
            "1-permission" to UiState(allowed = false),
            "2-pairing" to UiState(link = LinkState.Searching, pairing = true, notice = "Turn on Wi-Fi for fast sending. You don't need to be connected to a network."),
            "3-code" to UiState(link = LinkState.Code("482193", false), pairing = true),
            "4-ready" to UiState(link = ready),
            "5-chosen" to UiState(link = ready, files = picked),
            "6-sending" to UiState(link = ready, files = picked, progress = Progress(true, 3, 12_000_000, 1, 0, 5_000_000)),
            "7-receiving" to UiState(link = ready, progress = Progress(false, 3, 12_000_000, 1, 0, 5_000_000)),
            "8-received" to UiState(link = ready, received = got, progress = Progress(false, 3, 12_000_000, 3, 0, 12_000_000)),
        )
        var state by mutableStateOf(UiState())
        rule.setContent { FilexScreen(state, Actions()) }
        val out = File("build/screens").apply { mkdirs() }
        for ((name, s) in states) {
            state = s
            rule.waitForIdle()
            val view = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            rule.runOnUiThread { view.draw(Canvas(bitmap)) }
            File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun `the code buttons answer`() {
        val answers = ArrayList<Boolean>()
        rule.setContent {
            FilexScreen(UiState(link = LinkState.Code("482193", false)), Actions(answerCode = { answers += it }))
        }
        rule.onNodeWithText("Yes, same code").performClick()
        rule.onNodeWithText("No").performClick()
        assertEquals(listOf(true, false), answers)
    }
}

/** Starts the real app, to catch crashes on opening. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LaunchTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun `the app opens and asks for permission`() {
        rule.onNodeWithText("Allow").assertExists()
    }
}

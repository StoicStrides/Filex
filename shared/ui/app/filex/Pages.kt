package app.filex

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The pages behind the settings. One that's about a device starts with [DEVICE], and its number follows. The same goes for a folder. */
object Page {
    const val SAVING = "saving"
    const val SHARED = "shared"
    const val FRONT = "front"
    const val LAYOUT = "layout"
    const val DEVICES = "devices"
    const val WATCHES = "watches"
    const val WATCH = "watch "
    const val COPYING = "copying"
    const val FAR = "far"
    const val COMPUTERS = "computers"
    const val HERE = "here"
    const val LOOK = "look"
    const val PAIRING = "pairing"
    const val DEVICE = "device "
    const val FOLDER = "folder "

    /** Where Back leads to. */
    fun before(page: String?) = when {
        page == null -> null
        page.startsWith(FOLDER) -> SAVING
        page.startsWith(WATCH) -> WATCHES
        page.startsWith(DEVICE) || page == PAIRING || page == FRONT -> DEVICES
        else -> null
    }
    fun depth(page: String?) = generateSequence(page) { before(it) }.count()
}

/** A short list, which [page] is null for, and one page at a time that opens from it. What's at the top stays there. */
@Composable
fun Pages(page: String?, title: (String?) -> String, edges: PaddingValues, feel: Feel, modifier: Modifier = Modifier, /** What it opens from is beside it, so there's no need to go back to that. */ top: Boolean = false, back: () -> Unit, done: () -> Unit, content: @Composable ColumnScope.(String?) -> Unit) {
    val goes = page != null && !top
    OnBack(goes, back)
    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 528.dp).fillMaxWidth().padding(edges).padding(top = 12.dp, bottom = 10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            if (goes) Corner("Back", feel, back)
            Text(title(page), Modifier.weight(1f), color = LocalTone.current.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Corner("Done", feel, done)
        }
        AnimatedContent(
            page, Modifier.fillMaxWidth().weight(1f),
            transitionSpec = {
                val way = if (Page.depth(targetState) < Page.depth(initialState)) -1 else 1
                (slideInHorizontally(tween(260)) { way * it / 5 } + fadeIn(tween(200))) togetherWith (slideOutHorizontally(tween(260)) { -way * it / 5 } + fadeOut(tween(110)))
            },
            label = "page",
        ) { at ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = 528.dp).fillMaxWidth().padding(edges).padding(top = 4.dp, bottom = 24.dp), Arrangement.spacedBy(12.dp)) { content(at) }
            }
        }
    }
}

/** Things that belong together, on one card. */
@Composable
fun Rows(content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth().surface(22.dp, LocalTone.current.card).padding(vertical = 4.dp), content = content)

/** Leads to another page. [value] says how things are now, so that often there's no need to go there. [detail] is below the title. */
@Composable
fun Goto(title: String, value: String?, feel: Feel, detail: String? = null, open: Boolean = false, onClick: () -> Unit) {
    val tone = LocalTone.current
    Row(
        Modifier.fillMaxWidth().background(if (open) tone.ink.copy(alpha = 0.1f) else Color.Transparent).clickable(role = Role.Button) { feel.press(); onClick() }.heightIn(min = 54.dp).padding(start = 18.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = tone.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, color = tone.soft, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        }
        if (value != null) Text(value, Modifier.widthIn(max = 190.dp).padding(start = 10.dp), color = tone.soft, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(
            Modifier.padding(start = 12.dp).size(7.dp, 12.dp).drawBehind {
                for (y in listOf(0f, size.height)) drawLine(tone.soft, Offset(0f, y), Offset(size.width, size.height / 2), 2.dp.toPx(), StrokeCap.Round)
            },
        )
    }
}

/** A line or two about what's above it. */
@Composable
fun Note(text: String) = Text(text, color = LocalTone.current.soft, fontSize = 14.sp, lineHeight = 20.sp)

package app.filex

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.core.Kept
import app.filex.core.Recent
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** What arrived lately. A click opens a file, and several of them unfold first. [open] and [folder] give what to say when that isn't possible. */
@Composable
fun RecentList(all: List<Recent>, feel: Feel, open: (Kept) -> String?, folder: (Kept) -> String?) {
    val tone = LocalTone.current
    var shown by remember { mutableStateOf<Long?>(null) }
    var problems by remember { mutableStateOf(emptyMap<String, String>()) }
    fun go(f: Kept, how: (Kept) -> String?) {
        feel.press()
        val said = how(f)
        problems = if (said == null) problems - f.ref else problems + (f.ref to said)
    }

    @Composable
    fun line(title: String, detail: String?, action: String, f: Kept, inside: Boolean = false, onClick: () -> Unit) = Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = action, role = Role.Button, onClick = onClick)
            .padding(start = if (inside) 34.dp else 18.dp, end = 4.dp, top = if (inside) 0.dp else 6.dp, bottom = if (inside) 0.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = tone.ink, fontSize = if (inside) 15.sp else 16.sp, fontWeight = if (inside) FontWeight.Normal else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            val said = problems[f.ref] ?: detail
            if (said != null) Text(said, color = tone.soft, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(action, Modifier.padding(start = 14.dp, end = if (inside) 14.dp else 0.dp), color = tone.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (!inside) Quiet("Folder", feel) { go(f, folder) }
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(tone.card).padding(vertical = 4.dp)) {
        for (r in all) {
            val first = r.files.firstOrNull() ?: continue
            val detail = "${r.from}, ${whenWas(r.at)}"
            if (r.count == 1) {
                line(first.name, detail, first.verb(), first) { go(first, open) }
            } else {
                val dir = first.dir.takeIf { d -> d.isNotEmpty() && r.files.all { it.dir == d } }
                line(dir?.let { "$it, ${files(r.count)}" } ?: files(r.count), detail, if (shown == r.at) "Hide" else "Show", first) {
                    feel.press()
                    shown = if (shown == r.at) null else r.at
                }
                if (shown == r.at) {
                    for (f in r.files.take(LINES)) line(f.name, null, f.verb(), f, inside = true) { go(f, open) }
                    if (r.count > LINES) Text("And ${files(r.count - LINES)} more in the folder", Modifier.padding(start = 34.dp, top = 8.dp, bottom = 12.dp), color = tone.soft, fontSize = 14.sp)
                }
            }
        }
    }
}

private fun Kept.verb() = if (name.endsWith(".apk", true) || name.endsWith(".msi", true)) "Install" else "Open"

internal fun whenWas(at: Long, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): String {
    val t = Instant.ofEpochMilli(at).atZone(zone)
    val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(t)
    return when (t.toLocalDate()) {
        today -> time
        today.minusDays(1) -> "yesterday $time"
        else -> DateTimeFormatter.ofPattern(if (t.year == today.year) "d MMM" else "d MMM yyyy").format(t)
    }
}

/** What to say when a file was deleted or moved since. */
const val GONE = "It isn't there any more"

/** More than this is easier to find in the folder. */
private const val LINES = 50

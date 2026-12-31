package app.filex

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.core.Qr
import app.filex.core.Taken

/** Files on a page for someone without Filex. [url] is null when there's no network to put it on. [others] is whether there's another one. */
data class Handing(val url: String?, val files: Int, val taken: Taken = Taken(), val others: Boolean = false)

@Composable
fun CodeSheet(h: Handing, note: String?, feel: Feel, modifier: Modifier = Modifier, other: () -> Unit, close: () -> Unit) = Cover {
    val tone = LocalTone.current
    OnBack(go = close)
    Column(
        Modifier.fillMaxSize().then(modifier).verticalScroll(rememberScrollState()).padding(horizontal = 26.dp, vertical = 14.dp),
        Arrangement.spacedBy(14.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        if (h.url == null) {
            Text("No network yet", color = tone.ink, fontSize = 30.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text("Connect to Wi-Fi, or turn on your hotspot and let them join it.", color = tone.soft, fontSize = 17.sp, lineHeight = 24.sp, textAlign = TextAlign.Center)
            Big("Try again", feel, onClick = other)
        } else {
            Text("Scan to get ${files(h.files)}", color = tone.ink, fontSize = 28.sp, lineHeight = 33.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            val code = remember(h.url) { Qr.of(h.url) }
            // Always dark on white, or some cameras don't see it.
            Canvas(Modifier.widthIn(max = 300.dp).fillMaxWidth().aspectRatio(1f).background(Color.White, RoundedCornerShape(28.dp)).semantics { contentDescription = "QR code" }) {
                val n = code.size + 8
                val step = size.minDimension / n
                for ((y, row) in code.withIndex()) {
                    var x = 0
                    while (x < row.size) {
                        val from = x
                        while (x < row.size && row[x]) x++
                        // In one go, so that no light shows in between.
                        if (x > from) drawRect(Color.Black, Offset((from + 4) * step, (y + 4) * step), Size((x - from) * step + 0.4f, step + 0.4f)) else x++
                    }
                }
            }
            Text(h.url.substringBeforeLast('/').removePrefix("http://"), color = tone.soft, fontSize = 13.sp)
            Text(
                when {
                    h.taken.files >= h.files -> "All downloaded"
                    h.taken.files > 0 -> "${h.taken.files} of ${files(h.files)} downloaded"
                    h.taken.busy -> "Downloading"
                    h.taken.devices > 0 -> "Opened"
                    else -> "They need to be on the same Wi-Fi, or on your hotspot."
                },
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = tone.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
            )
            Text(listOfNotNull("Not encrypted, so skip this on public Wi-Fi. The page is gone when you press Done.", note).joinToString(" "), color = tone.soft, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center)
            if (h.others) Quiet("Use my other network", feel, other)
        }
        Big("Done", feel, main = h.url != null, onClick = close)
    }
}

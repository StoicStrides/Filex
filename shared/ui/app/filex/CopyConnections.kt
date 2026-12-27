package app.filex

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.filex.core.Copying
import app.filex.core.Hello

/** Part of the settings: one device gets what this one is connected with. Only makes sense from two on. */
@Composable
fun CopyConnections(people: List<Person>, copying: List<Copying>, feel: Feel, copy: (String, List<String>) -> Unit, cancel: () -> Unit) {
    val tone = LocalTone.current
    var open by rememberSaveable { mutableStateOf(false) }
    var to by rememberSaveable { mutableStateOf<String?>(null) }
    var without by rememberSaveable { mutableStateOf(emptyList<String>()) }
    fun close() { open = false; to = null; without = emptyList() }
    val target = people.firstOrNull { it.peer == to }
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
        if (copying.isNotEmpty()) {
            Text(
                copying.groupBy { it.to }.entries.joinToString("\n") { (to, all) -> "$to gets ${all.map { it.who }.list()}, once they've all said yes." },
                color = tone.soft, fontSize = 14.sp, lineHeight = 20.sp,
            )
            Quiet("Stop", feel, cancel)
        } else if (!open) {
            Big("Copy connections", feel, main = false) { open = true }
            Text("Connects one of your devices with the others.", color = tone.soft, fontSize = 14.sp, lineHeight = 20.sp)
        } else if (target == null) {
            Text("Which device gets them?", color = tone.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(tone.card).padding(vertical = 4.dp)) {
                for (p in people) Text(
                    p.name, Modifier.fillMaxWidth().clickable { feel.press(); to = p.peer }.padding(18.dp, 13.dp),
                    color = tone.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                )
            }
            Quiet("Not now", feel, ::close)
        } else {
            Text("Connect ${target.name} with", color = tone.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            val others = people.filter { it.peer != target.peer }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(tone.card).padding(vertical = 4.dp)) {
                for (p in others) Toggle(p.name, null, p.peer !in without) { on -> feel.press(); without = if (on) without - p.peer else without + p.peer }
            }
            Text("Each of them is asked once.", color = tone.soft, fontSize = 14.sp, lineHeight = 20.sp)
            val chosen = others.map { it.peer }.filter { it !in without }
            if (chosen.isNotEmpty()) Big("Copy", feel) { copy(target.peer, chosen); close() }
            Quiet("Not now", feel, ::close)
        }
    }
}

/** Another device would like this one to be paired with someone. */
@Composable
fun HelloSheet(hello: Hello, feel: Feel, modifier: Modifier = Modifier, onAnswer: (Boolean) -> Unit) {
    val tone = LocalTone.current
    Column(
        Modifier.fillMaxSize().background(tone.back).clickable(enabled = false) {}.then(modifier).padding(30.dp),
        Arrangement.spacedBy(10.dp, Alignment.Bottom), Alignment.CenterHorizontally,
    ) {
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "Connect with ${hello.who.list()}?", color = tone.ink, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold,
                letterSpacing = (-1).sp, textAlign = TextAlign.Center,
            )
            Text(
                "${hello.by} asks. You can send each other files then${if (hello.far) ", also from far away" else ""}.", Modifier.padding(top = 10.dp, bottom = 12.dp),
                color = tone.soft, fontSize = 16.sp, lineHeight = 23.sp, textAlign = TextAlign.Center,
            )
        }
        Column(Modifier.widthIn(max = 480.dp), Arrangement.spacedBy(10.dp)) {
            Big("Connect", feel) { onAnswer(true) }
            Big("No thanks", feel, main = false) { onAnswer(false) }
        }
    }
}

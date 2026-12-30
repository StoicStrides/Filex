package app.filex

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** What the person wants on the screen where they say who files are for. */
data class Front(
    /** Whose each device is, if they've said so. */
    val owners: Map<String, String> = emptyMap(),
    /** The ones that always have a circle, and everyone that something went to, the latest first. */
    val pins: List<String> = emptyList(), val lately: List<String> = emptyList(),
    val code: Boolean = true,
) {
    /** What [pins] calls this device, or whoever has it. */
    fun key(peer: String) = owners[peer]?.let { "who " + it.lowercase() } ?: peer

    /** Turns one of them on or off. Not more than there's room for. */
    fun pin(key: String, on: Boolean) = if (!on) copy(pins = pins - key) else if (key in pins || pins.size >= MOST) this else copy(pins = pins + key)
    fun used(peer: String) = copy(lately = (listOf(peer) + (lately - peer)).take(20))

    fun own(peer: String, who: String): Front {
        // The same name written in another way is the same person.
        val typed = who.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim().take(40)
        val name = (owners - peer).values.firstOrNull { it.equals(typed, ignoreCase = true) } ?: typed
        val before = key(peer)
        val new = copy(owners = if (name.isEmpty()) owners - peer else owners + (peer to name))
        // A circle stays with them, unless somebody else still has it.
        return if (new.has(before)) new.tidy() else new.copy(pins = pins.map { if (it == before) new.key(peer) else it }).tidy()
    }

    fun without(peers: Collection<String>) = copy(owners = owners - peers.toSet(), pins = pins - peers.toSet(), lately = lately - peers.toSet()).tidy()

    private fun has(key: String) = owners.keys.any { key(it) == key }
    private fun tidy() = copy(pins = pins.filter { !it.startsWith("who ") || has(it) }.distinct())

    fun write() = (listOf("code\t$code") + owners.map { "own\t${it.key}\t${it.value}" } + pins.map { "pin\t$it" } + lately.map { "went\t$it" }).joinToString("\n")

    companion object {
        const val MOST = 4
        fun read(text: String?): Front {
            val all = text.orEmpty().split('\n').map { it.split('\t') }
            fun of(what: String) = all.filter { it[0] == what && it.size > 1 }
            return Front(of("own").filter { it.size == 3 }.associate { it[1] to it[2] }, of("pin").map { it[1] }.take(MOST), of("went").map { it[1] }, of("code").none { it[1] == "false" })
        }
    }
}

/** Someone with their devices, or a device on its own. */
class Bunch(val key: String, val name: String, val devices: List<Target>) {
    val one get() = devices.singleOrNull()
}

/** Puts the devices of one person together, in the order in which they come. */
fun List<Target>.bunches(front: Front): List<Bunch> = groupBy { t -> t.peer?.let(front::key) ?: "id ${t.id}" }
    .map { (key, all) -> Bunch(key, all[0].peer?.let { front.owners[it] } ?: all[0].name, all) }

/** The circles to show, and who there's no circle for. [inside] is the person whose devices to choose from. */
class Circles(val shown: List<Target>, val rest: List<Bunch>)

/** Up to four that the person chose, or else those that something went to last, and then a way to everyone else and to the code. */
fun circles(targets: List<Target>, front: Front, inside: String?, several: Boolean): Circles {
    val all = targets.bunches(front)
    all.firstOrNull { it.key == inside && it.one == null }?.let { b ->
        return Circles(b.devices.take(MOST_INSIDE) + Target(Target.BACK, "Back", "Everyone"), emptyList())
    }
    fun rank(b: Bunch): Int {
        val pin = front.pins.indexOf(b.key)
        if (pin >= 0) return pin
        val went = b.devices.map { front.lately.indexOf(it.peer) }.filter { it >= 0 }.minOrNull()
        return if (went != null) 100 + went else if (b.devices.any { it.there }) 1_000 else 1_001
    }
    val sorted = all.withIndex().sortedWith(compareBy({ rank(it.value) }, { it.index })).map { it.value }
    // A circle for everyone else would be a waste if it's just one more.
    val room = if (sorted.size == Front.MOST + 1 && !several) Front.MOST + 1 else Front.MOST
    val rest = sorted.drop(room)
    val shown = sorted.take(room).map { b ->
        b.one?.let { t -> if (b.key == t.peer || t.peer == null) t else t.copy(name = b.name, words = t.words) }
            ?: Target(Target.person(b.key), b.name, b.devices.count { it.there }.let { n -> if (n == 0) "Not here yet" else "${b.devices.size} devices" }, b.devices.any { it.there }, peer = b.key, person = true)
    }
    return Circles(
        shown + listOfNotNull(if (rest.isNotEmpty()) Target(Target.MORE, "Everyone else", "${rest.sumOf { it.devices.size }} more") else if (several) Target(Target.SEVERAL, "Several phones", "Nearby") else null,
            Target(Target.CODE, "QR code", "Any phone").takeIf { front.code }), rest,
    )
}

private const val MOST_INSIDE = 11

/** Everyone, one below the other. [several] is for asking a few phones nearby at once. */
@Composable
fun Everyone(targets: List<Target>, front: Front, feel: Feel, modifier: Modifier = Modifier, several: (() -> Unit)?, code: () -> Unit, close: () -> Unit, onPick: (Int) -> Unit) = Cover {
    val tone = LocalTone.current
    Column(Modifier.fillMaxSize().then(modifier).verticalScroll(rememberScrollState()).padding(horizontal = 26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 528.dp).fillMaxWidth().padding(top = 12.dp, bottom = 24.dp), Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("Who's it for?", color = tone.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Corner("Cancel", feel, close)
            }
            val (people, single) = targets.bunches(front).partition { it.one == null || front.owners.containsKey(it.devices[0].peer) }
            @Composable
            fun ColumnScope.row(t: Target) = Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { feel.press(); onPick(t.id) }.heightIn(min = 54.dp).padding(18.dp, 8.dp).graphicsLayer { alpha = if (t.there) 1f else 0.5f },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(t.name, Modifier.weight(1f), color = tone.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(t.words, Modifier.padding(start = 10.dp), color = tone.soft, fontSize = 15.sp, maxLines = 1)
            }
            for (b in people.sortedBy { it.name.lowercase() }) {
                Heading(b.name)
                Rows { b.devices.forEach { row(it) } }
            }
            if (single.isNotEmpty()) {
                if (people.isNotEmpty()) Heading("Others")
                Rows { single.forEach { row(it.devices[0]) } }
            }
            Rows {
                if (several != null) Goto("Several phones", "Nearby", feel, onClick = several)
                Goto("QR code", "Any phone", feel, onClick = code)
            }
        }
    }
}

/** Who gets a circle. */
@Composable
fun FrontSettings(people: List<Person>, front: Front, feel: Feel, onChange: (Front) -> Unit) {
    val all = people.map { Target(1, it.name, "", peer = it.peer) }.bunches(front)
    if (all.isNotEmpty()) {
        Heading("Always show")
        Rows { for (b in all) Toggle(b.name, b.devices.takeIf { it.size > 1 }?.let { "${it.size} devices" }, b.key in front.pins) { feel.press(); onChange(front.pin(b.key, it)) } }
        Note(if (front.pins.size >= Front.MOST) "That's all four. Turn one off to choose another." else "Up to four. Whoever you sent to last fills the rest.")
    }
    Rows { Toggle("QR code", "For people without Filex", front.code) { feel.press(); onChange(front.copy(code = it)) } }
    if (people.size > 1) Note("Several devices of one person can share a circle. Say whose they are on each device's page.")
}

/** How many there are, and how many of those can be reached right now. */
fun List<Person>.howMany(there: (Person) -> Boolean): String = count(there).let { n -> if (n == 0) "$size" else "$n of $size connected" }

/** Every device, with those of one person together. [state] says how things are with one of them. */
@Composable
fun DeviceList(people: List<Person>, front: Front, feel: Feel, state: (Person) -> String, open: (String) -> Unit) {
    val (owned, others) = people.partition { it.peer in front.owners }
    @Composable
    fun rows(all: List<Person>) = Rows { for (p in all) Goto(p.name, state(p), feel) { open(Page.DEVICE + p.peer) } }
    for ((_, all) in owned.groupBy { front.key(it.peer) }.toSortedMap()) {
        Heading(front.owners.getValue(all[0].peer))
        rows(all)
    }
    if (others.isNotEmpty()) {
        if (owned.isNotEmpty()) Heading("Others")
        rows(others)
    }
    Rows {
        Goto("Pair another device", null, feel) { open(Page.PAIRING) }
        Goto("Send screen", if (front.pins.isEmpty()) "Most recent" else "${front.pins.size} chosen", feel) { open(Page.FRONT) }
    }
}

/** What a device is called, and whose it is. Those with the same name go together. */
@Composable
fun NameAndOwner(p: Person, front: Front, feel: Feel, call: (String) -> Unit, onChange: (Front) -> Unit) {
    val mine = front.owners[p.peer].orEmpty()
    Rows {
        key(p.peer) { Named(p.name, if (p.computer) "Computer" else "Phone", "Name of ${p.name}", call) }
        key(p.peer, mine) { Named(mine, if (mine.isEmpty()) "Whose is it? Type a name" else "Whose it is", "Whose ${p.name} is") { onChange(front.own(p.peer, it)) } }
    }
    val names = (listOf("Me") + front.owners.values).distinctBy { it.lowercase() }
    if (mine.isEmpty()) Pills(names.map { it to it }, null, feel, wraps = false) { onChange(front.own(p.peer, it)) }
}

/** Asks once more, because only pairing again brings it back. */
@Composable
fun Forget(name: String, feel: Feel, forget: () -> Unit) {
    var sure by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
        if (!sure) return@Column Quiet("Forget this device", feel) { sure = true }
        Note("You'd have to pair with $name again. It stays on the list over there until it's forgotten there too.")
        Big("Forget $name", feel, onClick = forget)
        Quiet("Keep it", feel) { sure = false }
    }
}

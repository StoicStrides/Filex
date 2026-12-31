package app.filex.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ExecutorService

/** A folder that the person lets others get files from. */
data class Shared(val id: String, val name: String)

/** Something inside one. */
data class Entry(val name: String, val size: Long = 0, val time: Long = 0, val folder: Boolean = false)

/** The shared folders on this device. Everything but [shared] may take a while, and throw. */
interface Shelves {
    /** Those that [peer] may look in. Usually that's none. */
    fun shared(peer: String): List<Shared>
    /** What's in the folder that [path] leads to. Never anything outside the shared folder, whatever [path] says. */
    fun list(id: String, path: List<String>): List<Entry>
    /** The files called [names] in there, and everything in the folders among them. */
    fun collect(id: String, path: List<String>, names: Set<String>): List<OutFile>
}

/** What the person sees while looking through another device. */
data class Browse(
    val peer: String, val name: String, val shared: List<Shared>,
    /** The shared folder, and the way from there. Null while there's still one to choose. */
    val at: Shared? = null, val path: List<String> = emptyList(),
    /** Null while waiting for the other device. */
    val entries: List<Entry>? = null, val more: Boolean = false,
    val picked: Set<String> = emptySet(), val getting: Boolean = false, val problem: String? = null,
    /** The folders here to choose from, the one that they go to unless the person says otherwise, and what was said for each. */
    val spots: List<Spot> = emptyList(), val into: String = "", val put: Map<Any, String> = emptyMap(),
) {
    /** What's picked, as if it was there already, to choose where it goes. A folder stays in one piece. */
    val files by lazy { entries.orEmpty().filter { it.name in picked }.map { e -> OutFile(e.name, e.name, mime(e.name), e.size, if (e.folder) e.name else "") } }
    val going by lazy { Going(spots, files.associate { it.ref to (put[it.ref] ?: into) }) }

    private fun mime(name: String) = java.net.URLConnection.guessContentTypeFromName(name) ?: "application/octet-stream"

    val title get() = path.lastOrNull() ?: at?.name ?: name
}

/**
 * Looks through folders on other devices and asks for files, and answers when they do the same here. Nothing can be
 * changed this way. What's asked for is sent like anything else, so it arrives checked and encrypted. Runs on the main
 * thread, apart from reading folders.
 */
class Finder(
    private val io: ExecutorService,
    private val main: (() -> Unit) -> Unit,
    private val later: (ms: Long, () -> Unit) -> Unit,
    private val shelves: Shelves,
    private val nameOf: (peer: String) -> String,
    /** Sends [files] to [peer], as the parcel that it was told about. */
    private val give: (peer: String, parcel: String, files: List<OutFile>) -> Unit,
    /** What there is to look through, by who has it. Only of devices that are connected. */
    private val onOffers: (Map<String, List<Shared>>) -> Unit,
    private val onBrowse: (Browse?) -> Unit,
    /** The folders here that files can go to, and the one that they usually do. */
    private val mine: () -> Pair<List<Spot>, String> = { emptyList<Spot>() to "" },
    private val waitMs: Long = 40_000,
) {
    /** Everyone who's connected. One of them can be here twice, near and far. */
    private val links = LinkedHashMap<Link, String>()
    private val offers = HashMap<Link, List<Shared>>()
    private val told = HashMap<Link, String>()
    /** How many answers are still being looked up for each of them. */
    private val asked = HashMap<Link, Int>()
    private var number = 0
    private var waiting: Waiting? = null
    private class Waiting(val id: Int, val link: Link, val gets: Boolean, val then: (JSONObject?) -> Unit)

    var browse: Browse? = null
        private set(b) {
            field = b
            onBrowse(b)
        }

    fun onLink(link: Link?, state: LinkState) {
        link ?: return
        val peer = link.peerId
        if (state is LinkState.Ready && peer != null) {
            if (links.put(link, peer) != peer) forget(link).also { links[link] = peer }
            tell(link)
        } else if (links.containsKey(link)) {
            forget(link)
            offered()
            waiting?.takeIf { it.link === link }?.let { answered(it, null) }
        }
    }

    private fun forget(link: Link) {
        links -= link
        offers -= link
        told -= link
        asked -= link
    }

    /** Something about the folders here has changed, or about who may look in them. */
    fun tell() = links.keys.toList().forEach(::tell)

    private fun tell(link: Link) {
        val all = JSONArray(shelves.shared(links[link] ?: return).take(MOST_SHARED).map { JSONObject().put("i", it.id).put("n", it.name) }).toString()
        // Nothing is what they expect anyway.
        if (all == (told[link] ?: "[]")) return
        told[link] = all
        link.passFinds(JSONObject().put("s", JSONArray(all)).toString().toByteArray())
    }

    private fun offered() {
        onOffers(offers.entries.filter { it.value.isNotEmpty() }.associate { links[it.key]!! to it.value })
        val b = browse ?: return
        val now = offers.entries.firstOrNull { links[it.key] == b.peer }?.value.orEmpty()
        if (now.isEmpty()) browse = b.copy(entries = b.entries.orEmpty(), getting = false, problem = "It isn't connected any more")
        else if (now != b.shared) browse = b.copy(shared = now)
    }

    // --- Looking around over there ---------------------------------------------------------

    fun open(peer: String) {
        val shared = offers.entries.firstOrNull { links[it.key] == peer }?.value?.takeIf { it.isNotEmpty() } ?: return
        val (spots, into) = mine()
        browse = Browse(peer, nameOf(peer), shared, spots = spots, into = into.takeIf { id -> spots.any { it.id == id } }.orEmpty())
        shared.singleOrNull()?.let(::into)
    }

    fun close() {
        waiting = null
        browse = null
    }

    fun into(shared: Shared) = look { it.copy(at = shared, path = emptyList()) }
    fun into(folder: String) = look { it.copy(path = it.path + folder) }

    /** One step back. False when there's nowhere left to go. */
    fun back(): Boolean {
        val b = browse ?: return false
        if (b.path.isNotEmpty()) look { it.copy(path = it.path.dropLast(1)) }
        else if (b.at != null && b.shared.size > 1) { waiting = null; browse = Browse(b.peer, b.name, b.shared, spots = b.spots, into = b.into) }
        else return false
        return true
    }

    fun again() = look { it }

    fun pick(name: String) {
        val b = browse ?: return
        if (!b.getting) browse = b.copy(picked = if (name in b.picked) b.picked - name else b.picked + name)
    }

    /** Says where some of what's picked goes. */
    fun put(files: List<OutFile>, spot: String) {
        browse = browse?.let { b -> b.copy(put = b.put + files.map { it.ref to spot }) }
    }

    private fun look(to: (Browse) -> Browse) {
        val b = to(browse ?: return).copy(entries = null, more = false, picked = emptySet(), put = emptyMap(), getting = false, problem = null)
        browse = b
        ask(JSONObject().put("l", way(b))) { j ->
            val e = j?.optJSONArray("e")
            browse = if (e == null) b.copy(entries = emptyList(), problem = if (j == null) SILENT else GONE) else b.copy(more = j.optBoolean("x"), entries = entries(e))
        }
    }

    private fun entries(e: JSONArray) = List(e.length().coerceAtMost(MOST_SHOWN)) { e.getJSONArray(it) }.mapNotNull {
        val name = it.optString(0).takeIf(::fine) ?: return@mapNotNull null
        Entry(name, it.optLong(1).coerceAtLeast(0), it.optLong(2).coerceAtLeast(0), it.optInt(3) == 1)
    }.distinctBy(Entry::name)

    /** Asks for what's picked. It comes by itself after that. [then] is how many files there will be. */
    fun get(then: (Int) -> Unit) {
        val b = browse ?: return
        if (b.picked.isEmpty() || b.getting || b.entries == null) return
        browse = b.copy(getting = true, problem = null)
        val to = b.files.map { it.ref.toString() to b.going.spot(it) }.filter { it.second.isNotEmpty() }
        way(b.peer)?.welcome(to.map { it.second })
        ask(JSONObject().put("g", way(b)).put("w", JSONArray(b.picked.toList())).put("to", JSONObject(to.toMap())), 3 * waitMs) { j ->
            val now = browse ?: return@ask
            val parcel = j?.optString("p").orEmpty()
            if (!parcel.matches(PARCEL)) {
                browse = now.copy(getting = false, problem = if (j == null) SILENT else if (j.optString("no") == MANY) "That's too much at once" else GONE)
                return@ask
            }
            browse = null
            then(j!!.optInt("c"))
        }
    }

    /** The best way there, if there's more than one. */
    private fun way(peer: String?) = offers.keys.filter { links[it] == peer && offers[it]!!.isNotEmpty() }.minByOrNull { it.isFar }

    private fun way(b: Browse) = JSONArray(listOf(b.at!!.id) + b.path)

    private fun ask(j: JSONObject, ms: Long = waitMs, then: (JSONObject?) -> Unit) {
        val link = way(browse?.peer) ?: return then(null)
        val w = Waiting(++number, link, j.has("g"), then)
        waiting = w
        link.passFinds(j.put("q", w.id).toString().toByteArray())
        later(ms) { answered(w, null) }
    }

    private fun answered(w: Waiting, j: JSONObject?) {
        if (waiting !== w) return
        waiting = null
        if (browse != null) w.then(j)
    }

    // --- Messages --------------------------------------------------------------------------

    fun onMessage(link: Link, data: ByteArray) {
        val j = runCatching { JSONObject(String(data)) }.getOrNull() ?: return
        val peer = link.peerId ?: return
        when {
            j.has("s") -> {
                if (links[link] != peer) return
                val all = j.optJSONArray("s") ?: return
                offers[link] = List(all.length().coerceAtMost(MOST_SHARED)) { all.optJSONObject(it) }.filterNotNull()
                    .map { Shared(it.optString("i").take(40), Protocol.safeName(it.optString("n")).take(60)) }.filter { it.id.isNotEmpty() }
                offered()
            }
            j.has("r") -> waiting?.takeIf { it.link === link && it.id == j.optInt("r") }?.let { w ->
                // From here on it's welcome, also from someone who usually has to ask.
                if (w.gets) j.optString("p").takeIf { it.matches(PARCEL) }?.let(link::expect)
                runCatching { answered(w, j) }.onFailure { browse = browse?.copy(entries = emptyList(), getting = false, problem = GONE) }
            }
            j.has("l") -> answer(link, peer, j, j.optJSONArray("l")) { id, path ->
                val all = shelves.list(id, path).filter { fine(it.name) }.sortedWith(compareBy({ !it.folder }, { it.name.lowercase() }))
                val list = JSONArray()
                var room = MOST_BYTES
                var shown = 0
                for (e in all) {
                    val one = JSONArray(listOf(e.name, e.size, e.time, if (e.folder) 1 else 0))
                    room -= one.toString().toByteArray().size + 1
                    if (room < 0 || shown == MOST_SHOWN) break
                    list.put(one)
                    shown++
                }
                JSONObject().put("e", list).put("x", shown < all.size) to null
            }
            j.has("g") -> answer(link, peer, j, j.optJSONArray("g")) { id, path ->
                val names = j.getJSONArray("w").let { w -> List(w.length()) { w.getString(it) } }.filter(::fine).toSet()
                val to = j.optJSONObject("to")
                val files = (if (names.isEmpty()) emptyList() else shelves.collect(id, path, names)).map { f -> f.copy(place = to?.optString(top(f.dir).ifEmpty { f.name }).orEmpty().take(40)) }
                if (files.isEmpty() || files.size > MOST_FILES_AT_ONCE) JSONObject().put("no", if (files.isEmpty()) GONE else MANY) to null
                else Protocol.hex(Handshake.random(8)).let { p -> JSONObject().put("p", p).put("c", files.size) to { give(peer, p, files) } }
            }
        }
    }

    /** Whether [peer] may do this is looked up afresh each time, before and after. */
    private fun answer(link: Link, peer: String, j: JSONObject, way: JSONArray?, find: (id: String, path: List<String>) -> Pair<JSONObject, (() -> Unit)?>) {
        val r = j.optInt("q")
        fun may() = way != null && shelves.shared(peer).any { it.id == way.optString(0) }
        fun say(what: JSONObject) = link.passFinds(what.put("r", r).toString().toByteArray())
        val no = JSONObject().put("no", GONE)
        if (!may() || way!!.length() > DEEPEST || (asked[link] ?: 0) >= AT_ONCE) return say(no)
        val path = List(way.length() - 1) { way.optString(it + 1) }
        if (!path.all(::fine)) return say(no)
        asked[link] = (asked[link] ?: 0) + 1
        io.execute {
            val found = runCatching { find(way.optString(0), path) }.getOrNull()
            main {
                asked[link]?.let { asked[link] = it - 1 }
                if (found == null || link.peerId != peer || !may()) return@main say(no)
                say(found.first)
                found.second?.invoke()
            }
        }
    }

    companion object {
        private const val MOST_SHARED = 30
        const val MOST_SHOWN = 5_000
        private const val MOST_BYTES = 700_000
        private const val AT_ONCE = 3
        private const val DEEPEST = 60
        private const val GONE = "It can't be opened"
        private const val MANY = "many"
        private const val SILENT = "It didn't answer"
        private val PARCEL = Regex("[0-9a-f]{16}")

        /** One step of a way, and nothing that goes anywhere else. */
        fun fine(name: String) = name.isNotEmpty() && name.length <= 255 && name != "." && name != ".." && name.none { it == '/' || it == '\\' || it.isISOControl() }
    }
}

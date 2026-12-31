package app.filex.core

import java.io.File
import java.io.IOException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * A folder here whose new files go to one of the other devices. Nothing ever comes back this way, and what's deleted
 * here stays there. [folder] is however this device calls it. Nobody gets anything until there's a [peer].
 */
data class Watch(
    val id: String, val name: String, val folder: String, val peer: String = "", val spot: String = "",
    /** Also over the internet, when it isn't nearby. */
    val far: Boolean = false, val on: Boolean = true,
) {
    companion object {
        const val MOST = 20
        fun write(all: List<Watch>) = all.joinToString("\n") { w -> listOf(w.id, w.name, w.folder, w.peer, w.spot, w.far, w.on).joinToString("\t") }
        fun read(text: String?) = text.orEmpty().split('\n').mapNotNull { line ->
            line.split('\t').takeIf { it.size == 7 }?.let { Watch(it[0], it[1], it[2], it[3], it[4], it[5] == "true", it[6] == "true") }
        }
    }
}

/** A file in a watched folder. [mark] changes when the file does. */
class Found(val file: OutFile, val path: String, val time: Long) {
    val mark get() = "$path|${file.size}|$time"
}

/** How a watched folder is doing. */
data class Watched(val waiting: Int = 0, val sending: Boolean = false, val sent: Int = 0, val missing: Boolean = false)

/** The folders on this device. */
interface Grounds {
    /** Everything in there, or null when it can't be read, even if that's only a part of it. */
    fun look(folder: String): List<Found>?
    /** Whether no program is still writing it. */
    fun free(file: OutFile): Boolean = true
    /** Says when something changes in there. Null when it can't, and then it's looked at now and then. */
    fun listen(folder: String, change: () -> Unit): AutoCloseable? = null
}

/**
 * Sends what's new in the watched folders. What has arrived is written down, and only that, so whatever is cut short goes
 * again, also after a restart. [io] does all the work, one thing at a time.
 */
class Watcher(
    private val book: File,
    private val io: ScheduledExecutorService,
    private val main: (() -> Unit) -> Unit,
    private val grounds: Grounds,
    /** Whether the other device can take something right now. Asked on the main thread. */
    private val ready: (Watch) -> Boolean,
    /** Sends them, and says which ones didn't get there. Called on the main thread. False when it can't after all. */
    private val give: (Watch, List<OutFile>, over: (List<OutFile>) -> Unit) -> Boolean,
    private val onChange: (Map<String, Watched>) -> Unit,
    private val roundMs: Long = 15_000,
    /** How often to look in a folder that doesn't say when something changes. */
    private val pollMs: Long = 300_000,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private inner class One(var watch: Watch) {
        val file get() = File(book, watch.id)
        /** What's there, or was there before it was watched. */
        val done: HashSet<String> by lazy { runCatching { file.readLines().filterTo(HashSet(), String::isNotEmpty) }.getOrDefault(HashSet()) }
        var bell: AutoCloseable? = null
        @Volatile var dirty = true
        var lookedAt = -DAY
        /** What had the same mark the last time, so nobody was still writing it. */
        var still = emptySet<String>()
        val tries = HashMap<String, Pair<Int, Long>>()
        var flight = 0
        var state = Watched()
    }

    private val all = LinkedHashMap<String, One>()
    private var told: Map<String, Watched> = emptyMap()
    private var flights = 0
    private val cameFile = File(book, "came")
    private val came: HashSet<String> by lazy { runCatching { cameFile.readLines().toHashSet() }.getOrDefault(HashSet()) }

    init {
        io.scheduleWithFixedDelay({ runCatching(::round) }, roundMs, roundMs, TimeUnit.MILLISECONDS)
    }

    /** These are the ones to watch now. */
    fun set(watches: List<Watch>) = io.execute {
        book.mkdirs()
        for (gone in all.keys - watches.mapTo(HashSet()) { it.id }) all.remove(gone)!!.run { runCatching { bell?.close() }; file.delete() }
        for (w in watches) {
            val one = all[w.id]
            if (one == null) all[w.id] = One(w).also { if (!it.file.isFile) skip(it); listen(it) }
            else if (one.watch != w) {
                if (one.watch.peer != w.peer) one.flight = 0
                one.watch = w
                one.tries.clear()
                one.dirty = true
            }
        }
        tell()
        runCatching(::round)
    }

    /** What's there when it's first watched was there for a reason, and stays where it is. */
    private fun skip(one: One) {
        grounds.look(one.watch.folder)?.let { write(one, it.map(Found::mark)) }
    }

    /** Sends what was left out at first too. */
    fun everything(id: String) = io.execute {
        val one = all[id] ?: return@execute
        one.done.clear()
        runCatching { one.file.writeText("") }
        one.tries.clear()
        one.dirty = true
        round()
    }

    /** Something may be possible now that wasn't before, like when a device has come back. */
    fun hurry() = io.execute {
        all.values.forEach { it.tries.clear() }
        runCatching(::round)
    }

    /** A file came in from [peer]. If it ends up in a folder that's watched for the same device, it doesn't go back there. */
    fun came(peer: String, name: String, size: Long) = io.execute {
        if (all.values.none { it.watch.peer == peer }) return@execute
        val line = "$peer|${plain(name)}|$size"
        if (!came.add(line)) return@execute
        runCatching {
            if (came.size > MOST_CAME) { came.clear(); came += line; cameFile.writeText("$line\n") } else cameFile.appendText("$line\n")
        }
    }

    private fun plain(name: String) = name.replace(NUMBER, "$1").lowercase()

    private fun listen(one: One) {
        one.bell = runCatching { grounds.listen(one.watch.folder) { one.dirty = true } }.getOrNull()
    }

    internal fun round() {
        for (one in all.values.toList()) if (one.flight == 0) runCatching { round(one) }
        tell()
    }

    private fun round(one: One) {
        val w = one.watch
        val t = now()
        // A folder that says when it changes is left in peace, so that its drive can rest.
        val due = one.dirty && (one.bell != null || t - one.lookedAt >= minOf(pollMs, roundMs)) || t - one.lookedAt >= if (one.bell != null) HOUR else pollMs
        val waits = one.state.waiting > 0 && w.on && w.peer.isNotEmpty() && one.still.any { (one.tries[it]?.second ?: 0) <= t }
        if (!due && !waits) return
        if (!due) return ask(w) { ok -> if (ok) look(one) }
        look(one)
    }

    private fun look(one: One) {
        val w = one.watch
        one.dirty = false
        one.lookedAt = now()
        if (one.bell == null) listen(one)
        val found = grounds.look(w.folder)
        if (found == null) {
            one.state = one.state.copy(missing = true)
            one.bell?.let { runCatching { it.close() } }
            one.bell = null
            return
        }
        if (!one.file.isFile) return write(one, found.map(Found::mark))
        val fresh = found.filter { !known(one, it) }
        one.state = one.state.copy(missing = false, waiting = fresh.size)
        // It would only ever grow otherwise.
        if (one.done.size > 2 * found.size + 1_000) found.mapTo(HashSet(), Found::mark).let { there ->
            one.done.retainAll(there)
            runCatching { one.file.writeText(one.done.joinToString("") { "$it\n" }) }
        }
        val before = one.still
        one.still = fresh.mapTo(HashSet(), Found::mark)
        // Once more soon, to see whether they've stopped changing.
        if (one.still.any { it !in before }) one.dirty = true
        if (!w.on || w.peer.isEmpty()) return
        val go = fresh.filter { it.mark in before && (one.tries[it.mark]?.second ?: 0) <= now() && grounds.free(it.file) }.take(AT_ONCE)
        if (go.isEmpty()) return
        val mine = ++flights
        one.flight = mine
        val files = go.map { it.file.copy(place = w.spot) }
        main {
            val given = runCatching { ready(w) && give(w, files) { left -> io.execute { over(one, mine, go, left) } } }.getOrDefault(false)
            if (!given) io.execute { if (one.flight == mine) one.flight = 0 }
        }
    }

    private fun known(one: One, f: Found): Boolean {
        if (f.mark in one.done) return true
        // Some drives, like most USB sticks, are an hour off in the other half of the year.
        val same = listOf(f.time - HOUR, f.time + HOUR).any { "${f.path}|${f.file.size}|$it" in one.done } ||
            "${one.watch.peer}|${plain(f.file.name)}|${f.file.size}" in came
        if (same) write(one, listOf(f.mark))
        return same
    }

    private fun over(one: One, mine: Int, went: List<Found>, left: List<OutFile>) {
        if (all[one.watch.id] !== one) return
        val not = left.mapTo(HashSet(), OutFile::ref)
        val (failed, there) = went.partition { it.file.ref in not }
        write(one, there.map(Found::mark))
        if (one.flight == mine) one.flight = 0
        for (f in failed) one.tries[f.mark] = ((one.tries[f.mark]?.first ?: 0) + 1).let { n -> n to now() + minOf(HOUR, 30_000L shl minOf(n, 7)) }
        there.forEach { one.tries -= it.mark }
        one.state = one.state.copy(sent = one.state.sent + there.size, waiting = (one.state.waiting - there.size).coerceAtLeast(0))
        one.dirty = true
        tell()
        if (failed.isEmpty()) runCatching(::round)
    }

    private fun write(one: One, marks: List<String>) {
        one.done += marks
        try {
            one.file.appendText(marks.joinToString("") { "$it\n" })
        } catch (_: IOException) {
            // It's known for as long as Filex is open. After that, the other device sees that it has them.
        }
    }

    private fun ask(w: Watch, then: (Boolean) -> Unit) = main {
        val ok = runCatching { ready(w) }.getOrDefault(false)
        if (ok) io.execute { all[w.id]?.takeIf { it.watch == w && it.flight == 0 }?.let { runCatching { then(true) }; tell() } }
    }

    private fun tell() {
        val new = all.values.associate { it.watch.id to it.state.copy(sending = it.flight != 0) }
        if (new == told) return
        told = new
        main { onChange(new) }
    }

    private companion object {
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR
        const val AT_ONCE = 5_000
        const val MOST_CAME = 100_000
        val NUMBER = Regex(" \\(\\d+\\)(\\.[^.]*)?$")
    }
}

/** Marks what's in a folder of music, so that it's kept with the music where nothing else was picked. */
fun withAlbums(all: List<Found>): List<Found> {
    val albums = all.map { it.file }.filter { it.dir.isNotEmpty() }.groupBy { top(it.dir) }.filterValues { it.asFolder(emptyList())[0].album }.keys
    return if (albums.isEmpty()) all else all.map { f -> if (f.file.dir.isNotEmpty() && top(f.file.dir) in albums) Found(f.file.copy(album = true), f.path, f.time) else f }
}

/** Files that something is still writing. They get their own name once they're whole. */
val UNFINISHED = setOf("crdownload", "part", "partial", "tmp", "download", "opdownload", "!ut", "aria2")

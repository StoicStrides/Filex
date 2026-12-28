package app.filex.core

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.BitSet
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import java.nio.file.StandardCopyOption
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * Sends files over several connections at once. One route through Tor carries very little, and over Wi-Fi, one
 * connection slows down a lot each time that something gets lost. A file is cut into pieces, and every connection
 * takes the next one as soon as it has room, so a fast route carries more than a slow one. The other phone confirms
 * each piece. When a connection breaks, whatever it hadn't confirmed goes over the others.
 */
internal class Lanes(
    private val frame: Int,
    /** How big the pieces are, and how much one connection can have on its way. */
    private val piece: Int,
    private val most: Int,
    /** So many bytes of a file have been confirmed. Called on any thread. */
    private val onConfirmed: (id: Long, bytes: Long) -> Unit,
) {
    /** Shared by the two copies of a piece that went out twice, because the first one took long. */
    private class Fate(var confirmed: Boolean = false, var twice: Boolean = false)

    private class Piece(val id: Long, val offset: Long, val data: ByteArray, val length: Int, val fate: Fate = Fate()) {
        var sentAt = 0L
    }

    private inner class Lane(val pipe: Pipe, val main: Boolean) {
        /** On their way and not confirmed, in the order that they went. */
        val flying = ArrayDeque<Piece>()
        var bytes = 0
        var window = piece * 4
        var slowedAt = 0L
        var quickest = Long.MAX_VALUE
        var confirmed = 0L
        var open = true
    }

    private val lock = ReentrantLock()
    private val change = lock.newCondition()
    private val waiting = ArrayDeque<Piece>()
    private val lanes = LinkedHashMap<Pipe, Lane>()
    private val confirmed = HashMap<Long, Long>()
    private var closed = false

    val count get() = lock.withLock { lanes.size }
    operator fun contains(pipe: Pipe) = lock.withLock { pipe in lanes }

    /** How many pieces [pipe] has brought to the other phone. */
    fun carried(pipe: Pipe) = lock.withLock { lanes[pipe]?.confirmed ?: 0 }

    /** [main] also carries everything that isn't a file, which shouldn't have to wait behind one. */
    fun add(pipe: Pipe, main: Boolean = false) {
        val lane = Lane(pipe, main)
        lock.withLock {
            if (closed || lanes.put(pipe, lane) != null) return
        }
        thread(name = "filex-lane", isDaemon = true) { run(lane) }
    }

    /** That one is gone. False when it wasn't one of these. */
    fun remove(pipe: Pipe): Boolean = lock.withLock {
        val lane = lanes.remove(pipe) ?: return false
        lane.open = false
        lane.flying.asReversed().forEach { if (!it.fate.confirmed) waiting.addFirst(it) }
        change.signalAll()
        true
    }

    fun close() = lock.withLock {
        closed = true
        lanes.clear()
        waiting.clear()
        change.signalAll()
    }

    /** Takes a piece when there is room for it. False when there is no point any more. */
    fun put(id: Long, offset: Long, data: ByteArray, length: Int, wanted: () -> Boolean): Boolean = lock.withLock {
        while (!closed && wanted() && waiting.size >= maxOf(4, lanes.size * 2)) change.await(200, TimeUnit.MILLISECONDS)
        if (closed || !wanted()) return false
        waiting += Piece(id, offset, data, length)
        change.signalAll()
        true
    }

    /** The rest of this file isn't needed. */
    fun forget(id: Long) = lock.withLock {
        waiting.removeAll { it.id == id }
        lanes.values.forEach { l -> l.flying.forEach { if (it.id == id) it.fate.confirmed = true } }
        confirmed -= id
        change.signalAll()
    }

    /** The other phone has so many pieces from [pipe] by now. */
    fun onConfirm(pipe: Pipe, total: Long) {
        val news = HashMap<Long, Long>()
        lock.withLock {
            val lane = lanes[pipe] ?: return
            val now = System.nanoTime()
            while (lane.confirmed < total && lane.flying.isNotEmpty()) {
                val p = lane.flying.removeFirst()
                lane.confirmed++
                lane.bytes -= p.length
                // Enough to keep it busy, however far away the other phone is. More would only wait in line inside
                // Tor, which shows when it takes longer than it has to.
                val took = now - p.sentAt
                lane.quickest = minOf(lane.quickest, took)
                if (took - lane.quickest < 1_000_000_000) {
                    lane.window = (lane.window + p.length).coerceAtMost(most)
                } else if (took - lane.quickest > 2_000_000_000 && now - lane.slowedAt > 1_000_000_000) {
                    lane.window = (lane.window * 2 / 3).coerceAtLeast(piece * 2)
                    lane.slowedAt = now
                }
                if (!p.fate.confirmed) {
                    p.fate.confirmed = true
                    news[p.id] = (confirmed[p.id] ?: 0L).plus(p.length).also { confirmed[p.id] = it }
                }
            }
            change.signalAll()
        }
        news.forEach { (id, bytes) -> onConfirmed(id, bytes) }
    }

    private fun run(lane: Lane) {
        while (true) {
            val p = lock.withLock {
                var next: Piece? = null
                while (next == null) {
                    if (closed || !lane.open) return
                    val most = if (lane.main && lanes.size > 2) piece * 2 else lane.window
                    if (lane.bytes < most) next = next(lane)
                    if (next == null) change.await(300, TimeUnit.MILLISECONDS)
                }
                next.sentAt = System.nanoTime()
                lane.flying += next
                lane.bytes += next.length
                // There may be room for another one in line now.
                change.signalAll()
                next
            }
            try {
                lane.pipe.write(frame, ByteBuffer.allocate(16).putLong(p.id).putLong(p.offset).array(), p.data, p.length)
            } catch (_: IOException) {
                lane.pipe.close()
                return
            }
        }
    }

    private fun next(lane: Lane): Piece? {
        // A route that got stuck leaves a hole in the file, and what comes after a hole is lost with the connection.
        stuck(lane, 5_000)?.let { return it }
        while (true) {
            val p = waiting.removeFirstOrNull() ?: break
            if (!p.fate.confirmed) return p
        }
        // Nothing left to do, so help out with what is slow.
        return stuck(lane, 1_500)
    }

    /** What has been on its way the longest over another route, to send it over this one too. */
    private fun stuck(lane: Lane, ms: Long): Piece? {
        val late = System.nanoTime() - ms * 1_000_000
        return lanes.values.filter { it !== lane }.mapNotNull { l -> l.flying.firstOrNull { !it.fate.confirmed && !it.fate.twice } }
            .filter { it.sentAt < late }.minByOrNull { it.sentAt }
            ?.let { it.fate.twice = true; Piece(it.id, it.offset, it.data, it.length, it.fate) }
    }

    companion object {
        /** From far away. */
        const val PIECE = 64 * 1024
        const val WINDOW = PIECE * 48
        /** Over Wi-Fi. */
        const val NEAR_PIECE = 256 * 1024
        const val NEAR_WINDOW = NEAR_PIECE * 4
    }
}

/**
 * Puts the pieces of a file together. They can come in any order, and more than once. With [marks], it also keeps track
 * of how much of the file can be relied on if Filex ends before all of it is there.
 */
internal class Basket(private val file: File, private val from: Long, private val size: Long, private val piece: Int = Lanes.PIECE, private val marks: Boolean = true) {
    private val out = RandomAccessFile(file, "rw").apply { setLength(from) }
    private val there = BitSet()
    private val mark = File(file.path + MARK)
    private var marked = from
    private var closed = false

    /** Everything before this has arrived. */
    private var front = from
    private var gap = 0
    @Volatile var bytes = from
        private set
    @Volatile var total = -1L

    init {
        if (marks) mark.writeText("$from")
    }

    val complete get() = total >= 0 && bytes == total

    @Synchronized
    fun put(offset: Long, data: ByteBuffer) {
        val n = data.remaining()
        val at = offset - from
        if (closed) return
        if (at < 0 || at % piece != 0L || n > piece || size >= 0 && offset + n > size) throw IOException("doesn't belong here")
        val i = (at / piece).toInt()
        if (there[i]) return
        out.seek(offset)
        out.write(data.array(), data.arrayOffset() + data.position(), n)
        there.set(i)
        bytes += n
        gap = there.nextClearBit(gap)
        front = if (gap == there.length()) bytes else from + gap.toLong() * piece
        // In case Android stops Filex without a warning. The file itself can have holes at that moment.
        if (marks && front - marked > MARK_EVERY) {
            marked = front
            note(front)
        }
    }

    /** In one step, or it would say nothing for a moment. If Filex was stopped right then, everything would start over. */
    private fun note(at: Long) = runCatching {
        val next = File(mark.path + NEXT).apply { writeText("$at") }
        Files.move(next.toPath(), mark.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    /** Ends it. What's cut short keeps only the part without holes. */
    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        runCatching { if (!complete) out.setLength(front) }
        runCatching { out.close() }
        mark.delete()
        File(mark.path + NEXT).delete()
    }

    companion object {
        private const val MARK = ".at"
        private const val NEXT = "~"
        private const val MARK_EVERY = 2_000_000L

        /** How much of a file that was cut short can be relied on. */
        fun sound(file: File): Long {
            val mark = File(file.path + MARK)
            return if (mark.exists()) minOf(mark.readText().toLongOrNull() ?: 0, file.length()) else file.length()
        }

        fun isMark(file: File) = file.name.endsWith(MARK)
        fun clean(file: File) = File(file.path + MARK).delete()
    }
}

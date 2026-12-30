package app.filex.core

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Which files have been saved, by the number that every sending of a file has. When a connection drops, the other device may
 * not have heard that one was saved, and sends it again. All connections share this, because the next one can be another.
 */
class Saves {
    private val done = LinkedHashSet<Long>()
    private val going = HashSet<Long>()
    private val lock = ReentrantLock()
    private val over = lock.newCondition()

    val all: List<Long> get() = lock.withLock { done.toList() }
    operator fun contains(tag: Long) = lock.withLock { tag in done }
    operator fun plusAssign(tags: Collection<Long>) = lock.withLock { tags.forEach(::keep) }

    /** Saves a file, unless that has been done already. When it's still being done, this waits to see if that works. */
    fun once(tag: Long, save: () -> Boolean): Boolean {
        if (tag == 0L) return save()
        lock.withLock {
            while (tag in going) over.await()
            if (tag in done) return true
            going += tag
        }
        var ok = false
        try {
            ok = save()
        } finally {
            lock.withLock {
                going -= tag
                if (ok) keep(tag)
                over.signalAll()
            }
        }
        return ok
    }

    private fun keep(tag: Long) {
        done += tag
        if (done.size > MOST) done.iterator().run { next(); remove() }
    }

    companion object {
        const val MOST = 5_000
    }
}

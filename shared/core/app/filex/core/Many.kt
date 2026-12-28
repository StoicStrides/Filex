package app.filex.core

/** How many files can go at once. The other device doesn't take any more than that either. */
const val MOST_FILES_AT_ONCE = 100_000

/** What to say when there were more. */
val TOO_MANY get() = "That's a lot, so only the first ${"%,d".format(java.util.Locale.UK, MOST_FILES_AT_ONCE)} files are here"

/** Files on their own that come one after the other are one part, so that thousands of them aren't looked at one by one. */
fun List<List<OutFile>>.together(): List<List<OutFile>> {
    val all = ArrayList<List<OutFile>>()
    var loose: ArrayList<OutFile>? = null
    for (part in this) {
        if (part.firstOrNull()?.dir?.isNotEmpty() == true) { all += part; loose = null }
        else if (part.isNotEmpty()) (loose ?: ArrayList<OutFile>().also { loose = it; all += it }) += part
    }
    return all
}

/** What has to be known about the chosen files all the time. That takes a while to find out when there are lots of them. */
class Chosen private constructor(private val files: List<OutFile>) {
    val bundles by lazy { files.bundles() }
    val bytes by lazy { files.sumOf { it.size.coerceAtLeast(0) } }

    companion object {
        @Volatile private var last = Chosen(emptyList())

        /** The same one again for as long as it's about the very same list. */
        fun of(files: List<OutFile>): Chosen = last.takeIf { it.files === files } ?: Chosen(files).also { last = it }
    }
}

/** A list that only gets longer. The ones before share what's in it, so adding to it doesn't copy everything that's there. */
class Growing<T> private constructor(private val all: ArrayList<T>, override val size: Int) : AbstractList<T>() {
    constructor() : this(ArrayList(), 0)

    override fun get(index: Int): T {
        if (index !in 0 until size) throw IndexOutOfBoundsException("$index of $size")
        return synchronized(all) { all[index] }
    }

    /** With [more] at the end. */
    fun with(more: T): Growing<T> = synchronized(all) {
        // Somebody else has added something else to the same one already.
        val mine = if (all.size == size) all else ArrayList(all.subList(0, size))
        mine += more
        Growing(mine, size + 1)
    }

    companion object {
        fun <T> List<T>.with(more: T): List<T> = ((this as? Growing<T>) ?: fold(Growing()) { all, one -> all.with(one) }).with(more)
    }
}

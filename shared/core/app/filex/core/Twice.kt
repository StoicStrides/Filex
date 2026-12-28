package app.filex.core

/** What happens when something with the same name is there already. Everything but [BOTH] leaves out what's exactly the same. */
enum class Twice { BOTH, REPLACE, SKIP }

/** What one transfer has saved. Two files in it can have the same name, and then the second one never replaces the first. */
class Fresh {
    private var parcel = ""
    private val saved = HashSet<Any>()

    /** A transfer from far away that was cut short goes on with the same [parcel]. */
    @Synchronized
    fun begins(parcel: String) {
        if (parcel.isEmpty() || parcel != this.parcel) saved.clear()
        this.parcel = parcel
    }

    @Synchronized
    operator fun plusAssign(file: Any) { saved += file }

    @Synchronized
    operator fun contains(file: Any) = file in saved
}

/** What a file can be called, in the order that's tried when others have that name already. */
fun numbered(name: String): Sequence<String> {
    val dot = name.lastIndexOf('.').takeIf { it in 1 until name.lastIndex } ?: name.length
    return generateSequence(0) { it + 1 }.map { if (it == 0) name else "${name.take(dot)} ($it)${name.drop(dot)}" }
}

/** Files on their own, ready to go along with [others]: those with the same name get a number, so that every one of them arrives. */
fun List<OutFile>.asFiles(others: List<OutFile>): List<OutFile> {
    val taken = others.filter { it.dir.isEmpty() }.mapTo(HashSet()) { it.name.lowercase() }
    return distinctBy(OutFile::ref).map { f -> numbered(f.name).first { taken.add(it.lowercase()) }.let { if (it == f.name) f else f.copy(name = it) } }
}

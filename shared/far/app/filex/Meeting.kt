package app.filex

import app.filex.core.Ask
import app.filex.core.Handshake
import app.filex.core.LinkState
import app.filex.core.OutFile
import app.filex.core.Pipe
import app.filex.core.Progress
import app.filex.core.Stage
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * A code that brings two devices together once, wherever they are. Both work out the same private address from
 * it. It has 75 random bits, so nobody can guess it, and a last letter that shows most typing mistakes.
 */
class MeetCode private constructor(private val letters: String) : Comparable<MeetCode> {
    val text = letters.chunked(4).joinToString("-")
    internal val seed get() = Onion.seed(letters.toByteArray(), "code")
    override fun compareTo(other: MeetCode) = letters.compareTo(other.letters)
    override fun equals(other: Any?) = other is MeetCode && other.letters == letters
    override fun hashCode() = letters.hashCode()

    companion object {
        /** None that look like another one. */
        private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        private const val LENGTH = 16
        private val SHAPE = Regex("(?=((?:[0-9A-Z]{4}[\\s\\p{Pd}]*){3}[0-9A-Z]{4}))")
        /** The way that Filex shows it. In a message, the words before it can look like a part of it otherwise. */
        private val WHOLE = Regex("(?<![0-9A-Z])((?:[0-9A-Z]{4}\\s*\\p{Pd}\\s*){3}[0-9A-Z]{4})(?![0-9A-Z])")

        fun make() = Handshake.random(LENGTH - 1).map { ALPHABET[it.toInt() and 31] }.joinToString("").let { MeetCode(it + check(it)) }

        /** Finds the code in what somebody typed or pasted, which may be a whole message. */
        fun read(typed: String): MeetCode? = typed.uppercase().replace('O', '0').replace('I', '1').replace('L', '1').let { WHOLE.findAll(it) + SHAPE.findAll(it) }
            .map { m -> m.groupValues[1].filter(Char::isLetterOrDigit) }
            .firstOrNull { it.length == LENGTH && it.all(ALPHABET::contains) && it.last() == check(it.dropLast(1)) }?.let(::MeetCode)

        private fun check(letters: String) =
            ALPHABET[MessageDigest.getInstance("SHA-256").digest("filex code $letters".toByteArray())[0].toInt() and 31]
    }
}

/** How pairing with someone far away is going. */
data class Meet(
    /** The code to give to them, and whether theirs was typed in here. */
    val code: String,
    val calling: Boolean = false,
    /** Has the number that both should see, once they've found each other. */
    val link: LinkState = LinkState.Searching,
    /** The code doesn't work any more. */
    val over: Boolean = false,
)

/**
 * Pairs with a device far away that has never been near this one. One of the two gives the other a code. Once
 * they've found each other with it, both see the same number, as whenever two devices are paired. Whoever got
 * hold of the code on its way could be the one at the other end, and then the numbers are different.
 *
 * Runs on the thread behind [main].
 */
class Meeting(
    private val far: () -> Far,
    private val main: (() -> Unit) -> Unit,
    private val name: (peer: String) -> String?,
    private val show: (Meet?) -> Unit,
    /** They're paired now. Comes before the last [show]. */
    private val onPaired: (peer: String) -> Unit,
    private val onDone: (name: String) -> Unit,
    private val lastsMs: Long = 600_000,
    private val settleMs: Long = 5_000,
) {
    private var now: Meet? = null
    private var mine: MeetCode? = null
    /** Which of the two ways has led to someone, and who that is. */
    private var way = 0
    private var peer: String? = null
    private var round = 0

    /** Shows a new code, and waits for whoever comes with it. */
    fun start() {
        stop()
        val code = MeetCode.make().also { mine = it }
        far().meet(code, null)
        set(Meet(code.text))
        val here = round
        later(lastsMs) { if (here == round) runOut(here) }
    }

    /** Not while they're comparing numbers. */
    private fun runOut(here: Int) {
        if (now?.link is LinkState.Code) return later(5_000) { if (here == round) runOut(here) }
        if (peer != null) return
        far().meet(null, null)
        set(now?.copy(over = true, link = LinkState.Off))
    }

    /** Goes to whoever has the code in [typed]. False if there's none in there. */
    fun enter(typed: String): Boolean {
        val theirs = MeetCode.read(typed)?.takeIf { it != mine } ?: return false
        if (now?.over != false) return false
        // Theirs may be typed in over there at the same time, so this one still counts.
        far().meet(mine, theirs)
        set(now?.copy(calling = true))
        return true
    }

    fun answer(same: Boolean) {
        far().meeting(way)?.link?.answerCode(same)
        if (!same) stop()
    }

    fun stop() {
        round++
        way = 0
        peer = null
        mine = null
        far().meet(null, null)
        if (now != null) set(null)
    }

    private fun set(m: Meet?) {
        now = m
        show(m)
    }

    /** What the connections have to say. */
    fun events(id: Int): FarEvents = object : FarEvents {
        override fun onLink(state: LinkState) {
            val m = now ?: return
            if (state is LinkState.Code) {
                way = id
                far().keep(id)
                set(m.copy(link = state))
            } else if (state is LinkState.Ready) {
                val who = far().meeting(id)?.link?.peerId ?: return
                val here = round
                if (peer == null) {
                    peer = who
                    far().keep(id)
                    onPaired(who)
                    // Their name follows at once, unless the connection is gone just now.
                    later(settleMs) { if (here == round) done(who) }
                }
                if (name(who) != null) done(who)
            } else if (id == way && peer == null) {
                set(m.copy(link = LinkState.Searching))
            }
        }

        override fun onWaiting(parcels: List<Parcel>) = Unit
        override fun onRefused(parcel: Parcel) = Unit
        override fun onAsked(ask: Ask?) = Unit
        override fun onBump() = Unit
        override fun onProgress(progress: Progress) = Unit
        override fun onUnsent(unsent: List<OutFile>) = Unit
        override fun onPeerStage(stage: Stage?) = Unit
        override fun onPeerPreview(index: Int, image: ByteArray) = Unit
        override fun onPeerDrag(position: Float) = Unit
    }

    private fun done(who: String) {
        if (now == null) return
        set(null)
        onDone(name(who) ?: "them")
        // The last words may still be on their way.
        val here = round
        later(settleMs) { if (here == round) stop() }
    }

    private fun later(ms: Long, block: () -> Unit) {
        Pipe.timer.schedule({ main(block) }, ms, TimeUnit.MILLISECONDS)
    }
}

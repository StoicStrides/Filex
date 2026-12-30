package app.filex

import androidx.compose.ui.graphics.ImageBitmap
import app.filex.core.Ask
import app.filex.core.LinkState
import app.filex.core.Outcome
import app.filex.core.Progress
import app.filex.core.Stage

/** Someone whose phone is paired with this device, or a computer that is, and what's going on with them from far away. */
data class Person(
    val peer: String, val name: String,
    /** Their connection's number, which is below zero, or 0 while they're not turned on. */
    val id: Int = 0,
    val link: LinkState = LinkState.Off,
    /** How many files are waiting to go to them, and whether they're looking at the question. */
    val waiting: Int = 0, val asked: Boolean = false,
    val computer: Boolean = false,
    /** Whether their files are saved without asking. */
    val noAsk: Boolean = false,
    /** Why what's waiting didn't get there. It goes once more when the person says so. */
    val stuck: Progress? = null,
    /** Whether what's copied on this computer goes there too. */
    val getsClips: Boolean = true,
    /** Whether they can pick one of the places on this computer for what they send. */
    val mayPick: Boolean = false,
    /** Whether they can get files from the shared folders here. */
    val mayGet: Boolean = false,
    /** Whether files can be sent to them from the right-click menu of Windows. */
    val onMenu: Boolean = true,
    /** Whether files may go straight there instead of through Tor, and whether they're doing that right now. */
    val mayStraight: Boolean = false, val straight: Boolean = false,
) {
    val on get() = id != 0

    /** What it says below the files that are waiting. */
    fun waitingWords(standing: String) = when {
        stuck?.outcome == Outcome.NO_ROOM -> "Not enough room there"
        stuck != null -> if (stuck.unread == stuck.failedFiles) "Couldn't be read" else "Didn't get there"
        asked -> "Waiting for a yes"
        link is LinkState.Ready -> "Getting ready"
        else -> standing
    }
}

/** What to do about files that didn't make it. [again] is whether they wait for another try, or are still chosen. */
fun Progress.advice(again: Boolean): String {
    val one = failedFiles == 1
    return if (unread == failedFiles) (if (one) "It couldn't be read. Make sure it's still there." else "They couldn't be read. Make sure they're still there.")
    else (if (again) "Try again" else "Send again") + " and only " + (if (one) "that one goes." else "those go.")
}

/** What someone far away would like to send. */
data class Guest(val ask: Ask? = null, val stage: Stage? = null, val images: Map<Int, ImageBitmap> = emptyMap())

/** "Desktop", "Desktop and Laptop", or "Desktop, Laptop and Work". */
fun List<String>.list() = if (size < 2) firstOrNull().orEmpty() else dropLast(1).joinToString(", ") + " and " + last()

/** What to add when some of it was there before. */
fun Progress.others() = if (already == 0) "" else if (already == 1) " 1 more was already there." else " $already more were already there."

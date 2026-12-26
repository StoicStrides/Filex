package app.filex

import androidx.compose.ui.graphics.ImageBitmap
import app.filex.core.Ask
import app.filex.core.LinkState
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
) {
    val on get() = id != 0
}

/** What someone far away would like to send. */
data class Guest(val ask: Ask? = null, val stage: Stage? = null, val images: Map<Int, ImageBitmap> = emptyMap())

/** "Desktop", "Desktop and Laptop", or "Desktop, Laptop and Work". */
fun List<String>.list() = if (size < 2) firstOrNull().orEmpty() else dropLast(1).joinToString(", ") + " and " + last()

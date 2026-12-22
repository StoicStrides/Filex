package app.filex

import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import app.filex.core.BumpDetector
import app.filex.core.Link
import app.filex.core.LinkState
import app.filex.core.OutFile
import app.filex.core.Outcome
import app.filex.core.Progress
import app.filex.core.Stage

enum class Scene {
    PERMISSION, PROBLEM, SEARCHING, CODE, IDLE,
    /** Files are chosen, and the phones haven't bumped. */
    CHOSEN,
    /** Bumped: the files are on show and can be swiped over. */
    ARMED,
    /** The other person can swipe files over to this phone. */
    PEER_ARMED,
    SENDING, GETTING, SENT, GOT, TROUBLE,
}

data class Received(val uri: Uri, val name: String, val mime: String)

data class UiState(
    val allowed: Boolean = true,
    val link: LinkState = LinkState.Off,
    val pairing: Boolean = false,
    val files: List<OutFile> = emptyList(),
    val images: Map<Any, ImageBitmap> = emptyMap(),
    val adding: Boolean = false,
    val armed: Boolean = false,
    /** Bumped with nothing chosen yet, so choosing something goes straight on. */
    val waitingForFiles: Boolean = false,
    val progress: Progress? = null,
    /** Bytes per second, or 0 while that isn't known. */
    val speed: Long = 0,
    val peer: Stage? = null,
    val peerImages: Map<Int, ImageBitmap> = emptyMap(),
    val received: List<Received> = emptyList(),
    /** Goes up by one with every bump, to set off the glow. */
    val bumps: Int = 0,
    val threshold: Float = BumpDetector.NORMAL,
    val look: Look = Look(),
    val notice: String? = null,
    val version: String = "",
) {
    val scene: Scene
        get() = when {
            !allowed -> Scene.PERMISSION
            link is LinkState.Code -> Scene.CODE
            progress != null -> when {
                !progress.finished -> if (progress.sending) Scene.SENDING else Scene.GETTING
                progress.sending && progress.outcome == Outcome.DONE && progress.failedFiles == 0 -> Scene.SENT
                !progress.sending && progress.doneFiles > 0 -> Scene.GOT
                else -> Scene.TROUBLE
            }
            link is LinkState.Problem || link is LinkState.Outdated -> Scene.PROBLEM
            link !is LinkState.Ready -> Scene.SEARCHING
            armed -> Scene.ARMED
            peer != null -> Scene.PEER_ARMED
            files.isNotEmpty() -> Scene.CHOSEN
            else -> Scene.IDLE
        }

    private val theirs get() = scene == Scene.PEER_ARMED || scene == Scene.GETTING || scene == Scene.GOT

    val peerGlow get() = peer?.glow.orEmpty()

    val cards: List<Card>
        get() = when {
            !theirs -> files.take(Link.MAX_ITEMS).map { Card(it.name, it.mime, images[it.ref]) }
            peer != null && peer.items.isNotEmpty() -> peer.items.mapIndexed { i, f -> Card(f.name, f.mime, peerImages[i]) }
            // The files came without previews.
            else -> List((progress?.count ?: 1).coerceAtMost(3)) { Card("File", "", null) }
        }

    /** Changes when a different pile appears, so that it makes an entrance. */
    val cardsKey get() = if (theirs) "theirs" else "mine"

    val stats: String
        get() = when {
            scene == Scene.GOT -> "${files(progress!!.doneFiles)} · ${size(progress.doneBytes)}"
            theirs && progress != null -> "${files(progress.count)} · ${size(progress.totalBytes)}"
            theirs -> "${files(peer?.count ?: 0)} · ${size(peer?.bytes ?: 0)}"
            else -> "${files(files.size)} · ${size(files.sumOf { it.size.coerceAtLeast(0) })}"
        }

    /** What the screen says: a headline, and a line below it. */
    fun words(): Pair<String, String> {
        val other = (link as? LinkState.Ready)?.name ?: "the other phone"
        val p = progress
        return when (scene) {
            Scene.PERMISSION -> "Let Filex find the other phone" to
                "Android calls this permission Nearby devices. Nothing goes through the internet."
            Scene.PROBLEM -> if (link is LinkState.Outdated) {
                "Update the other phone" to "It has a different version of Filex. Install the same one on both phones."
            } else {
                "Can't connect yet" to (link as LinkState.Problem).text
            }
            Scene.CODE -> (link as LinkState.Code).let {
                "${it.code.take(3)} ${it.code.drop(3)}" to
                    if (it.waiting) "Now tap Yes on the other phone." else "Does the other phone show the same code?"
            }
            Scene.SEARCHING -> if (pairing) {
                "Pair your phones" to "Open Filex on the other phone and hold them close together. You only do this once."
            } else {
                "Looking for your other phone" to "Open Filex on it too, and keep it nearby."
            }
            Scene.IDLE -> when {
                adding -> "Opening your files" to "This takes a moment for big ones."
                waitingForFiles -> "Connected" to "Now choose what to send to $other."
                else -> "Ready to bump" to "Choose something to send, or wait for $other to bump you."
            }
            Scene.CHOSEN -> "Bump to send" to "Touch the top edges of the phones together."
            Scene.ARMED -> "To $other" to if (files.size == 1) files[0].name else "All ${files.size} go in one swipe."
            Scene.PEER_ARMED -> "Something's coming" to "$other has ${files(peer?.count ?: 0)} for you."
            Scene.SENDING, Scene.GETTING -> {
                val left = p!!.totalBytes - p.doneBytes
                val pace = if (speed > 0) "${size(speed)}/s, ${time(left / speed)} left" else "Starting"
                val which = if (p.count > 1) "\n${(p.doneFiles + p.failedFiles + 1).coerceAtMost(p.count)} of ${files(p.count)}" else "\n1 file"
                (if (p.sending) "Sending" else "Getting") to pace + which
            }
            Scene.SENT -> "Sent" to "$other has ${if (p!!.count == 1) "it" else "all ${files(p.count)}"}."
            Scene.GOT -> when {
                p!!.outcome == Outcome.CANCELLED -> "Stopped" to "${files(p.doneFiles)} of ${p.count} arrived first."
                p.outcome == Outcome.LOST -> "Connection lost" to "${files(p.doneFiles)} of ${p.count} arrived first."
                p.failedFiles > 0 -> "Got ${files(p.doneFiles)}" to "${files(p.failedFiles)} didn't make it. Bump again to get the rest."
                else -> "All yours" to "Saved on this phone, in the Filex folder."
            }
            Scene.TROUBLE -> when (p!!.outcome) {
                Outcome.NO_ROOM -> if (p.sending) {
                    "$other is too full" to "It needs ${size(p.needed)} of free space for this."
                } else {
                    "Not enough space" to "Free up space until you have ${size(p.needed)}, then try again."
                }
                Outcome.CANCELLED -> "Stopped" to if (p.sending) arrived(p) + " Your files are still chosen." else "Nothing was saved."
                Outcome.LOST -> "Connection lost" to if (p.sending) arrived(p) + " Bump again to send the rest." else "Ask the other person to bump again."
                else -> if (p.sending) {
                    "${files(p.failedFiles)} didn't make it" to "Bump again to send just ${if (p.failedFiles == 1) "that one" else "those"}."
                } else {
                    "That didn't work" to "Ask the other person to bump again."
                }
            }
        }
    }

    private fun arrived(p: Progress) = if (p.doneFiles == 0) "Nothing arrived." else "${files(p.doneFiles)} of ${p.count} arrived."
}

fun files(n: Int) = if (n == 1) "1 file" else "$n files"

fun size(bytes: Long) = when {
    bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
    bytes >= 10_000_000 -> "%.0f MB".format(bytes / 1e6)
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1e6)
    else -> "%.0f KB".format(bytes / 1e3)
}

private fun time(seconds: Long) = when {
    seconds <= 1 -> "1 second"
    seconds < 60 -> "$seconds seconds"
    seconds < 90 -> "1 minute"
    seconds < 3600 -> "${(seconds + 30) / 60} minutes"
    else -> "%.1f hours".format(seconds / 3600.0)
}

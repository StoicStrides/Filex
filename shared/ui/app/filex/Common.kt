package app.filex

enum class Scene {
    PERMISSION, PROBLEM, SEARCHING, CODE, IDLE,
    /** Files are chosen, and the phones haven't bumped. */
    CHOSEN,
    /** Bumped: the files are on show and can be swiped over. */
    ARMED,
    /** The other person can swipe files over to this phone. */
    PEER_ARMED, ASKED,
    SENDING, GETTING, SENT, GOT, TROUBLE,
    /** Waiting for a computer to show up. */
    PAIR_PC,
    /** Pairing with someone far away. */
    MEET,
    /** Several phones nearby: choosing who gets the files, sending to all of them, and how that went. */
    GATHERING, SHARING, SHARED,
}

/** Small touches that the screen asks for while a finger is on it. */
interface Feel {
    fun press() = Unit
    /** A card lands on the pile, or the pile moves another step. [strength] is from 0 to 1. */
    fun tick(strength: Float) = Unit
    /** The swipe is far enough: letting go now sends. */
    fun edge() = Unit
    fun launch() = Unit
}

/** How far this device is with getting online for long distance, or what's in the way. */
fun torWords(percent: Int, trouble: Trouble?) = when (trouble) {
    Trouble.CLOCK -> "Check the date and time here"
    Trouble.BLOCKED -> "Can't reach Tor on this network"
    null -> "Connecting to Tor, $percent%"
}

fun files(n: Int) = if (n == 1) "1 file" else "$n files"

fun size(bytes: Long) = when {
    bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
    bytes >= 10_000_000 -> "%.0f MB".format(bytes / 1e6)
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1e6)
    else -> "%.0f KB".format(bytes / 1e3)
}

fun time(seconds: Long) = when {
    seconds <= 1 -> "1 second"
    seconds < 60 -> "$seconds seconds"
    seconds < 90 -> "1 minute"
    seconds < 3600 -> "${(seconds + 30) / 60} minutes"
    else -> "%.1f hours".format(seconds / 3600.0)
}

package app.filex

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.flow.first

/**
 * Keeps time for everything that moves by itself. When nothing has happened for a while, it slows down and stops, and with
 * that the screen isn't drawn any more at all. Otherwise it would keep the device warm for as long as Filex is open.
 */
@Stable
class Clock {
    var nanos by mutableLongStateOf(0)
        private set
    /** 1 while it runs, and 0 when it has stopped. */
    var pace by mutableFloatStateOf(1f)
        private set
    private var awake by mutableStateOf(true)
    private var stirred = true

    /** Something has happened, like a touch. */
    fun stir() {
        stirred = true
        if (!awake) awake = true
    }

    /** How far along something is that takes [ms] and then starts again, from 0 to 1. */
    fun turn(ms: Int) = (nanos / 1_000 % (ms * 1_000L)) / (ms * 1_000f)

    internal suspend fun run(busy: () -> Boolean) {
        var last = 0L
        var since = 0L
        var held = 0L
        while (true) {
            if (!awake && pace == 0f) {
                snapshotFlow { awake }.first { it }
                last = 0
            }
            withInfiniteAnimationFrameNanos frame@{ now ->
                val step = if (last == 0L) 0 else (now - last).coerceIn(0, 100_000_000)
                last = now
                if (stirred || busy()) since = now
                stirred = false
                if (awake && now - since > REST) awake = false
                if (awake && pace < 1f) pace = (pace + step / 0.4e9f).coerceAtMost(1f)
                if (!awake && pace > 0f) pace = (pace - step / 1.6e9f).coerceAtLeast(0f)
                // When nobody has touched it for a moment, half the frames of a fast screen are plenty.
                held += step
                if (now - since > CALM && held < 15_000_000) return@frame
                nanos += (held * pace.toDouble()).toLong()
                held = 0
            }
        }
    }

    companion object {
        /** How long it takes until everything comes to rest. */
        const val REST = 30_000_000_000L
        private const val CALM = 5_000_000_000L
    }
}

val LocalClock = staticCompositionLocalOf { Clock() }

/** The clock for a whole window. It doesn't stop while it's [busy], and whenever one of the [news] changes, it goes on. */
@Composable
fun rememberClock(busy: Boolean, vararg news: Any?): Clock {
    val clock = remember { Clock() }
    val now by rememberUpdatedState(busy)
    LaunchedEffect(clock) { clock.run { now } }
    LaunchedEffect(*news) { clock.stir() }
    return clock
}

/** Every touch in here keeps things moving, whatever it's for. */
fun Modifier.stirs(clock: Clock) = pointerInput(clock) { awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); clock.stir() } } }

/** Goes from 0 to 1 over and over. */
@Composable
fun rememberLoop(ms: Int): State<Float> {
    val clock = LocalClock.current
    return remember(clock, ms) { object : State<Float> { override val value get() = clock.turn(ms) } }
}

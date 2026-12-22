package app.filex

import android.content.Context
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.VibrationEffect.Composition
import android.os.VibratorManager

/** Small touches that the screen asks for while a finger is on it. */
interface Feel {
    fun press() = Unit
    /** A card lands on the pile, or the pile moves another step. [strength] is from 0 to 1. */
    fun tick(strength: Float) = Unit
    /** The swipe is far enough: letting go now sends. */
    fun edge() = Unit
    fun launch() = Unit
}

/** Everything that Filex does with the vibration motor. */
class Haptics(context: Context) : Feel {
    /** 0 is off, 1 is soft and 2 is strong. */
    var level = 2

    /** The motor shakes the motion sensor too, so bumps don't count until this time. */
    @Volatile var quietUntil = 0L
        private set

    private val motor = context.getSystemService(VibratorManager::class.java).defaultVibrator
    private val rich = motor.areAllPrimitivesSupported(
        Composition.PRIMITIVE_CLICK, Composition.PRIMITIVE_TICK, Composition.PRIMITIVE_LOW_TICK,
        Composition.PRIMITIVE_THUD, Composition.PRIMITIVE_QUICK_RISE, Composition.PRIMITIVE_QUICK_FALL,
    )

    private class Beat(val primitive: Int, val strength: Float, val delay: Int = 0)

    /** [plain] is for motors without the finer effects: pairs of pause and strength, 18 ms each. */
    private fun play(ms: Long, beats: List<Beat>, vararg plain: Pair<Long, Float>) {
        if (level == 0 || !motor.hasVibrator()) return
        val scale = if (level == 1) 0.5f else 1f
        quietUntil = SystemClock.elapsedRealtime() + ms + 120
        val effect = if (rich) {
            VibrationEffect.startComposition().apply {
                beats.forEach { addPrimitive(it.primitive, (it.strength * scale).coerceIn(0f, 1f), it.delay) }
            }.compose()
        } else {
            VibrationEffect.createWaveform(
                plain.flatMap { (pause, _) -> listOf(pause, 18L) }.toLongArray(),
                plain.flatMap { (_, s) -> listOf(0, (s * scale * 255).toInt().coerceIn(1, 255)) }.toIntArray(),
                -1,
            )
        }
        motor.vibrate(effect)
    }

    /** A thud, then lighter and lighter ticks that follow the glow around the screen. */
    fun bump() = play(
        850,
        listOf(Beat(Composition.PRIMITIVE_THUD, 1f)) +
            listOf(0.75f, 0.62f, 0.5f, 0.4f, 0.32f, 0.25f).map { Beat(Composition.PRIMITIVE_TICK, it, 70) } +
            Beat(Composition.PRIMITIVE_CLICK, 0.6f, 60),
        0L to 1f, 70L to 0.6f, 70L to 0.5f, 70L to 0.4f, 70L to 0.3f, 70L to 0.2f, 80L to 0.5f,
    )

    override fun press() = play(20, listOf(Beat(Composition.PRIMITIVE_TICK, 0.5f)), 0L to 0.25f)

    override fun tick(strength: Float) =
        play(15, listOf(Beat(Composition.PRIMITIVE_LOW_TICK, 0.25f + 0.6f * strength)), 0L to 0.1f + 0.25f * strength)

    override fun edge() = play(25, listOf(Beat(Composition.PRIMITIVE_CLICK, 0.8f)), 0L to 0.6f)

    override fun launch() = play(
        220, listOf(Beat(Composition.PRIMITIVE_QUICK_RISE, 0.9f), Beat(Composition.PRIMITIVE_TICK, 0.5f)),
        0L to 0.3f, 25L to 0.55f, 20L to 0.85f,
    )

    /** The files drop in from the other phone. */
    fun land() = play(
        320, listOf(Beat(Composition.PRIMITIVE_QUICK_FALL, 0.7f), Beat(Composition.PRIMITIVE_THUD, 0.8f)),
        0L to 0.4f, 60L to 0.9f,
    )

    fun fileDone() = play(20, listOf(Beat(Composition.PRIMITIVE_TICK, 0.6f)), 0L to 0.3f)

    fun done() = play(
        260, listOf(Beat(Composition.PRIMITIVE_CLICK, 0.6f), Beat(Composition.PRIMITIVE_CLICK, 1f, 110)),
        0L to 0.5f, 110L to 1f,
    )

    fun trouble() = play(
        420, List(3) { Beat(Composition.PRIMITIVE_LOW_TICK, 1f, if (it == 0) 0 else 90) },
        0L to 0.7f, 90L to 0.7f, 90L to 0.7f,
    )
}

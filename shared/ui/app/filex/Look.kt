package app.filex

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

enum class Mode { AUTO, LIGHT, DARK }

/** Everything that can be made your own. */
@Immutable
data class Look(
    /** A key of [Glows], or [OWN] for a colour made from [hue]. */
    val glow: String = "Ember",
    val hue: Float = 200f,
    val thickness: Float = 1f,
    /** 0 is off, 1 is soft and 2 is strong. */
    val haptics: Int = 2,
    val mode: Mode = Mode.AUTO,
    /** Whether buttons and cards are glass. */
    val glass: Boolean = true,
) {
    val colors: List<Color>
        get() = if (glow == OWN) own(hue) else Glows[glow] ?: Glows.getValue("Ember")

    companion object {
        const val OWN = "Your own"
        const val SLIM = 0.55f
        const val NORMAL = 1f
        const val THICK = 1.6f

        fun own(hue: Float) = listOf(0f, 28f, -22f, 52f).mapIndexed { i, d ->
            Color.hsv((hue + d + 360f) % 360f, if (i == 1) 0.62f else 0.82f, 1f)
        }
    }
}

/** Four colours each, which drift around the edge of the screen. */
val Glows = linkedMapOf(
    "Ember" to listOf(Color(0xFFFF6A3D), Color(0xFFFFC163), Color(0xFFFF3F7F), Color(0xFFB04CFF)),
    "Ocean" to listOf(Color(0xFF2F8BFF), Color(0xFF4FE3FF), Color(0xFF3B5BFF), Color(0xFF35F0C0)),
    "Aurora" to listOf(Color(0xFF3DF58C), Color(0xFF4FE0FF), Color(0xFFA7FF5C), Color(0xFF7A6BFF)),
    "Grape" to listOf(Color(0xFF8B4DFF), Color(0xFFE05CFF), Color(0xFF5566FF), Color(0xFFFF6FD0)),
    "Candy" to listOf(Color(0xFFFF5FA8), Color(0xFFFFB3D9), Color(0xFFFF7A6B), Color(0xFF8FD3FF)),
    "Gold" to listOf(Color(0xFFFFB52E), Color(0xFFFFE28A), Color(0xFFFF8A2B), Color(0xFFFFD04F)),
)

@Immutable
data class Tone(val back: Color, val ink: Color, val soft: Color, val card: Color, val dark: Boolean)

val Light = Tone(Color(0xFFF2EFF7), Color(0xFF17121F), Color(0xFF5B5468), Color(0xFFFFFFFF), false)
val Dark = Tone(Color(0xFF0C0911), Color(0xFFF5F1FA), Color(0xFFB2AABF), Color(0xFF211B2B), true)

val LocalTone = staticCompositionLocalOf { Light }

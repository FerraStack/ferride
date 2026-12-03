package dev.ferride.editor

import kotlin.math.pow
import kotlin.math.roundToInt

/** WCAG contrast of text colors (`0xAARRGGBB` ints; alpha is ignored). */
internal object Contrast {
    /** WCAG AA for normal text. */
    const val MIN_TEXT = 4.5

    private fun channel(c: Int): Double {
        val v = c / 255.0
        return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    fun luminance(argb: Int): Double =
        0.2126 * channel((argb shr 16) and 0xFF) + 0.7152 * channel((argb shr 8) and 0xFF) + 0.0722 * channel(argb and 0xFF)

    fun ratio(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /**
     * [fg] itself when it reads on [bg] at [MIN_TEXT], else the nearest color of its hue that does: [fg]
     * mixed toward black on a light fill, toward white on a dark one.
     */
    fun readable(fg: Int, bg: Int): Int {
        if (ratio(fg, bg) >= MIN_TEXT) return fg
        val end = if (ratio(WHITE, bg) >= ratio(BLACK, bg)) WHITE else BLACK
        var best = end
        for (step in 1..20) {
            val candidate = mix(fg, end, step / 20.0)
            if (ratio(candidate, bg) >= MIN_TEXT) {
                best = candidate
                break
            }
        }
        return best
    }

    private fun mix(from: Int, to: Int, t: Double): Int {
        fun part(shift: Int): Int {
            val a = (from shr shift) and 0xFF
            val b = (to shr shift) and 0xFF
            return (a + (b - a) * t).roundToInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (part(16) shl 16) or (part(8) shl 8) or part(0)
    }

    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val BLACK = 0xFF000000.toInt()
}

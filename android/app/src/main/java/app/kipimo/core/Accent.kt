package app.kipimo.core

import kotlin.math.pow

/**
 * The accent colour the person picks on the colour wheel. Only the hue is stored. Saturation and brightness are chosen here so that white text on a
 * filled button and the accent as text on the page background both stay readable, in light and in dark mode.
 */
object Accent {
    fun lum(rgb: Int): Double {
        fun ch(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * ch((rgb shr 16) and 255) + 0.7152 * ch((rgb shr 8) and 255) + 0.0722 * ch(rgb and 255)
    }
    fun contrast(a: Int, b: Int): Double { val x = lum(a); val y = lum(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }

    fun hsv(h: Double, s: Double, v: Double): Int {
        val hh = ((h % 360) + 360) % 360 / 60; val c = v * s; val x = c * (1 - kotlin.math.abs(hh % 2 - 1)); val m = v - c
        val (r, g, b) = when (hh.toInt()) { 0 -> Triple(c, x, 0.0); 1 -> Triple(x, c, 0.0); 2 -> Triple(0.0, c, x); 3 -> Triple(0.0, x, c); 4 -> Triple(x, 0.0, c); else -> Triple(c, 0.0, x) }
        fun q(d: Double) = Math.round((d + m) * 255).toInt().coerceIn(0, 255)
        return (q(r) shl 16) or (q(g) shl 8) or q(b)
    }

    /** Opaque RGB for a hue (0 to 359). Light mode aims for 4.5:1 against white; dark mode aims for 4.5:1 against black. Ties go to the more vivid colour. */
    fun rgb(hue: Int, dark: Boolean): Int {
        val bg = if (dark) 0x000000 else 0xFFFFFF
        var best = hsv(hue.toDouble(), 0.4, if (dark) 1.0 else 0.4); var found = false
        for (s in listOf(0.85, 0.75, 0.65, 0.55, 0.45)) {
            var v = if (dark) 1.0 else 0.95
            while (v >= 0.2 && v <= 1.0) {
                val c = hsv(hue.toDouble(), s, v)
                if (contrast(c, bg) >= 4.5) { best = c; found = true; break }
                v += if (dark) -0.02 else -0.02
                if (dark && v < 0.5) break
            }
            if (found) break
        }
        return best
    }
}

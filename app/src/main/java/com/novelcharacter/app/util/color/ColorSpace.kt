package com.novelcharacter.app.util.color

import kotlin.math.*

/** Perceptual coordinates for matching, classification and gamut-safe adjustments. */
object ColorSpace {
    data class Lab(val l: Double, val a: Double, val b: Double) {
        fun distanceSquared(other: Lab): Double =
            (l - other.l).pow(2) + (a - other.a).pow(2) + (b - other.b).pow(2)

        fun toLch(): Lch = Lch(l, hypot(a, b), normalizeHue(Math.toDegrees(atan2(b, a))))
    }

    data class Lch(val l: Double, val c: Double, val h: Double) {
        fun toLab(): Lab {
            val angle = Math.toRadians(h)
            return Lab(l, c * cos(angle), c * sin(angle))
        }
    }

    fun rgb(red: Int, green: Int, blue: Int): Int = (red shl 16) or (green shl 8) or blue

    fun fromHsv(hue: Float, saturation: Float, value: Float): Int {
        val angle = normalizeHue(hue.toDouble()) / 60.0
        val sector = angle.toInt()
        val fraction = angle - sector
        val chroma = value * saturation
        val lower = value - chroma
        val falling = channel(lower + chroma * (1.0 - fraction))
        val rising = channel(lower + chroma * fraction)
        val low = channel(lower.toDouble())
        val high = channel(value.toDouble())
        return when (sector) {
            0 -> rgb(high, rising, low)
            1 -> rgb(falling, high, low)
            2 -> rgb(low, high, rising)
            3 -> rgb(low, falling, high)
            4 -> rgb(rising, low, high)
            else -> rgb(high, low, falling)
        }
    }

    private fun channel(value: Double): Int = (value * 255).roundToInt().coerceIn(0, 255)

    fun toLab(rgb: Int): Lab {
        val r = linear((rgb shr 16) and 255)
        val g = linear((rgb shr 8) and 255)
        val b = linear(rgb and 255)
        val l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return Lab(
            0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
        )
    }

    fun toLch(rgb: Int): Lch = toLab(rgb).toLch()

    fun toRgb(lch: Lch): Int {
        val target = lch.copy(l = lch.l.coerceIn(0.0, 1.0), c = lch.c.coerceAtLeast(0.0))
        val channels = linearChannels(target.toLab())
        if (inGamut(channels)) return encode(channels)

        // Reduce chroma while holding lightness and hue at the requested values.
        var low = 0.0
        var high = target.c
        repeat(18) {
            val mid = (low + high) / 2
            if (inGamut(linearChannels(target.copy(c = mid).toLab()))) low = mid else high = mid
        }
        return encode(linearChannels(target.copy(c = low).toLab()))
    }

    fun normalizeHue(hue: Double): Double = ((hue % 360.0) + 360.0) % 360.0

    private fun linear(channel: Int): Double {
        val value = channel / 255.0
        return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
    }

    private fun linearChannels(lab: Lab): DoubleArray {
        val (lightness, a, b) = lab
        val l = (lightness + 0.3963377774 * a + 0.2158037573 * b).pow(3)
        val m = (lightness - 0.1055613458 * a - 0.0638541728 * b).pow(3)
        val s = (lightness - 0.0894841775 * a - 1.2914855480 * b).pow(3)
        return doubleArrayOf(
            4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
            -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
            -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s
        )
    }

    private fun inGamut(channels: DoubleArray): Boolean = channels.all { it in -0.000001..1.000001 }

    private fun encode(channels: DoubleArray): Int {
        fun channel(linear: Double): Int {
            val value = linear.coerceIn(0.0, 1.0)
            val encoded = if (value <= 0.0031308) value * 12.92 else 1.055 * value.pow(1.0 / 2.4) - 0.055
            return (encoded * 255).roundToInt()
        }
        return rgb(channel(channels[0]), channel(channels[1]), channel(channels[2]))
    }
}

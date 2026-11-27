package ru.tinyops.deepreader.ui.theme

import kotlin.math.pow

/** WCAG 2.1 relative luminance and contrast ratio for opaque ARGB values. */
internal object ContrastRatio {
    fun of(foreground: Long, background: Long): Double {
        val first = luminance(foreground)
        val second = luminance(background)
        val lighter = maxOf(first, second)
        val darker = minOf(first, second)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun luminance(color: Long): Double {
        val red = linearChannel((color shr 16) and 0xFF)
        val green = linearChannel((color shr 8) and 0xFF)
        val blue = linearChannel(color and 0xFF)
        return 0.2126 * red + 0.7152 * green + 0.0722 * blue
    }

    private fun linearChannel(value: Long): Double {
        val channel = value / 255.0
        return if (channel <= 0.03928) {
            channel / 12.92
        } else {
            ((channel + 0.055) / 1.055).pow(2.4)
        }
    }
}

package ru.tinyops.deepreader.core.text

/** Returns [input] with every code point mapped through a one-to-one lowercase mapping. */
internal fun lowercaseCodePoints(input: String): String {
    val out = StringBuilder(input.length)
    var index = 0
    while (index < input.length) {
        val codePoint = input.codePointAt(index)
        out.appendCodePoint(Character.toLowerCase(codePoint))
        index += Character.charCount(codePoint)
    }
    return out.toString()
}

/** Trims leading and trailing Unicode whitespace using the server's definition. */
internal fun trimSpace(input: String): String {
    var start = 0
    var end = input.length
    while (start < end) {
        val codePoint = input.codePointAt(start)
        if (!isSpace(codePoint)) break
        start += Character.charCount(codePoint)
    }
    while (end > start) {
        val codePoint = input.codePointBefore(end)
        if (!isSpace(codePoint)) break
        end -= Character.charCount(codePoint)
    }
    return input.substring(start, end)
}

private fun isSpace(codePoint: Int): Boolean = when (codePoint) {
    0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x85 -> true
    else -> Character.isSpaceChar(codePoint)
}

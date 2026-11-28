package ru.tinyops.deepreader.core.reader

import ru.tinyops.deepreader.core.model.Token

/**
 * Bridges UTF-8 byte offsets, which the server tokenizer emits, to UTF-16
 * indices, which Kotlin strings use.
 *
 * Token `start` and `end` are byte offsets into the UTF-8 encoding of the
 * article text. Once the text contains any non-ASCII character (an accented
 * letter, a Cyrillic word, typographic punctuation, an emoji) those offsets no
 * longer match string indices, so every slice has to translate through the map
 * built here.
 */
object Utf8OffsetMapper {
    /**
     * Builds a map from every UTF-8 byte offset to the UTF-16 index of the
     * character that byte belongs to.
     *
     * The array has `utf8ByteLength(text) + 1` entries, so the exclusive end
     * offset of a token maps to the string length. Build it once per article:
     * that keeps per-token slicing independent of the text length.
     */
    fun buildByteToCharIndexMap(text: String): IntArray {
        val map = IntArray(utf8ByteLength(text) + 1)
        var byte = 0
        var charIndex = 0
        while (charIndex < text.length) {
            val codePoint = text.codePointAt(charIndex)
            val byteCount = utf8Length(codePoint)
            for (offset in 0 until byteCount) map[byte + offset] = charIndex
            byte += byteCount
            charIndex += Character.charCount(codePoint)
        }
        map[byte] = text.length
        return map
    }

    /**
     * Resolves a byte offset to a string index, clamping offsets outside the
     * map to the text bounds instead of failing.
     */
    fun charIndex(byteToCharIndex: IntArray, byteOffset: Int): Int = when {
        byteToCharIndex.isEmpty() || byteOffset <= 0 -> 0
        byteOffset >= byteToCharIndex.size -> byteToCharIndex.last()
        else -> byteToCharIndex[byteOffset]
    }

    /**
     * Reconstructs the display text for the inclusive token range
     * [startIdx]..[endIdx], keeping the exact whitespace and punctuation that
     * sits between the tokens in [originalText].
     *
     * Returns an empty string when the range does not address two tokens, or
     * when the resolved offsets do not form a valid substring.
     */
    fun sliceText(
        tokens: List<Token>,
        startIdx: Int,
        endIdx: Int,
        originalText: String,
        byteToCharIndex: IntArray = buildByteToCharIndexMap(originalText)
    ): String {
        val first = tokens.getOrNull(startIdx) ?: return ""
        val last = tokens.getOrNull(endIdx) ?: return ""
        val start = charIndex(byteToCharIndex, first.start)
        val end = charIndex(byteToCharIndex, last.end)
        if (start >= end) return ""
        return originalText.substring(start, end)
    }

    /** UTF-8 byte length of [text], as the server counts it. */
    fun utf8ByteLength(text: String): Int {
        var bytes = 0
        var charIndex = 0
        while (charIndex < text.length) {
            val codePoint = text.codePointAt(charIndex)
            bytes += utf8Length(codePoint)
            charIndex += Character.charCount(codePoint)
        }
        return bytes
    }

    /**
     * UTF-8 byte length of one code point.
     *
     * An unpaired surrogate has no UTF-8 form and is replaced by a single byte
     * when encoded, so it counts as one.
     */
    private fun utf8Length(codePoint: Int): Int = when {
        codePoint < 0x80 -> 1
        codePoint < 0x800 -> 2
        codePoint < 0x10000 -> if (codePoint in 0xD800..0xDFFF) 1 else 3
        else -> 4
    }
}

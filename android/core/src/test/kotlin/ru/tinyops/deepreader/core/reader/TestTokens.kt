package ru.tinyops.deepreader.core.reader

import ru.tinyops.deepreader.core.model.Token

/**
 * Builds the word tokens the server emits: runs of letters and digits, with
 * UTF-8 byte offsets so every other character is a split boundary.
 */
fun wordTokens(text: String): List<Token> {
    val tokens = mutableListOf<Token>()
    var index = 0
    var byte = 0
    var startByte = -1
    val buffer = StringBuilder()
    var position = 0
    while (position < text.length) {
        val codePoint = text.codePointAt(position)
        if (Character.isLetterOrDigit(codePoint)) {
            if (startByte < 0) startByte = byte
            buffer.appendCodePoint(codePoint)
        } else if (startByte >= 0) {
            tokens += Token(index++, buffer.toString(), startByte, byte)
            startByte = -1
            buffer.setLength(0)
        }
        byte += utf8Length(codePoint)
        position += Character.charCount(codePoint)
    }
    if (startByte >= 0) tokens += Token(index, buffer.toString(), startByte, byte)
    return tokens
}

/** Builds one token per space-separated word, keeping UTF-8 byte offsets. */
fun spaceTokens(text: String): List<Token> {
    val tokens = mutableListOf<Token>()
    var cursor = 0
    text.split(' ').forEachIndexed { index, word ->
        val start = cursor
        val end = start + word.toByteArray(Charsets.UTF_8).size
        tokens += Token(index, word, start, end)
        cursor = end + 1
    }
    return tokens
}

private fun utf8Length(codePoint: Int): Int = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8).size

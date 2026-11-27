package ru.tinyops.deepreader.ui.reader

import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.reader.InlineSegment

/**
 * Builds the word tokens the server emits: runs of letters and digits with
 * UTF-8 byte offsets, so every other character is a split boundary.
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
        byte += String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8).size
        position += Character.charCount(codePoint)
    }
    if (startByte >= 0) tokens += Token(index, buffer.toString(), startByte, byte)
    return tokens
}

/** The visible text of an inline run. */
fun inlineText(inline: List<InlineSegment>): String = buildString {
    for (segment in inline) {
        when (segment) {
            is InlineSegment.Word -> append(segment.text)
            is InlineSegment.Gap -> append(segment.text)
            is InlineSegment.Link -> append(segment.text)
            is InlineSegment.Image -> append(segment.alt)
        }
    }
}

/** A header with every optional fact empty, for flattening tests. */
fun testHeader(isRead: Boolean = false): ReaderHeader = ReaderHeader(
    title = "Article",
    author = "Writer",
    sourceDomain = "example.com",
    sourceUrl = "https://example.com/post",
    publicUrl = "",
    coverage = null,
    model = "",
    isRead = isRead
)

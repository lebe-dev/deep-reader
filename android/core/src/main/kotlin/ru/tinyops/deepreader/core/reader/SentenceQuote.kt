package ru.tinyops.deepreader.core.reader

import ru.tinyops.deepreader.core.model.SentenceTranslation
import ru.tinyops.deepreader.core.model.Token

private const val MAX_FALLBACK_QUOTE_TOKENS = 50
private val SENTENCE_PUNCTUATION = charArrayOf('.', '!', '?')
private const val TRAILING_QUOTE_CHARS = ".!?\"')]\u201D\u2019"
private val WHITESPACE_REGEX = Regex("\\s+")

/**
 * Extracts a sentence passage covering [tokenIndex]. Prefers an exact sentence
 * span from [sentences] and falls back to surrounding tokens bounded by line
 * breaks or sentence-ending punctuation when no annotation covers the token.
 */
fun extractSentenceQuote(
    tokenIndex: Int,
    tokens: List<Token>,
    originalText: String,
    sentences: List<SentenceTranslation>,
    byteToCharIndex: IntArray = Utf8OffsetMapper.buildByteToCharIndexMap(originalText)
): String {
    val covering = findCoveringSentence(tokenIndex, sentences)
    if (covering != null) {
        return Utf8OffsetMapper.sliceText(
            tokens,
            covering.startIndex,
            covering.endIndex,
            originalText,
            byteToCharIndex
        ).trim()
    }
    if (tokenIndex !in tokens.indices) return ""

    val startIdx = findSentenceStartToken(tokenIndex, tokens, originalText, byteToCharIndex)
    val endIdx = findSentenceEndToken(tokenIndex, tokens, originalText, byteToCharIndex)

    val startChar = Utf8OffsetMapper.charIndex(byteToCharIndex, tokens[startIdx].start)
    var endChar = Utf8OffsetMapper.charIndex(byteToCharIndex, tokens[endIdx].end)
    while (endChar < originalText.length && originalText[endChar] in TRAILING_QUOTE_CHARS) {
        endChar++
    }
    if (startChar >= endChar) return ""
    return originalText.substring(startChar, endChar).replace(WHITESPACE_REGEX, " ").trim()
}

private fun findSentenceStartToken(
    tokenIndex: Int,
    tokens: List<Token>,
    originalText: String,
    byteToCharIndex: IntArray
): Int {
    var idx = tokenIndex
    while (idx > 0 && tokenIndex - idx < MAX_FALLBACK_QUOTE_TOKENS) {
        if (isSentenceBoundaryBetween(tokens[idx - 1], tokens[idx], originalText, byteToCharIndex)) break
        idx--
    }
    return idx
}

private fun findSentenceEndToken(
    tokenIndex: Int,
    tokens: List<Token>,
    originalText: String,
    byteToCharIndex: IntArray
): Int {
    var idx = tokenIndex
    while (idx < tokens.lastIndex && idx - tokenIndex < MAX_FALLBACK_QUOTE_TOKENS) {
        if (isSentenceBoundaryBetween(tokens[idx], tokens[idx + 1], originalText, byteToCharIndex)) break
        idx++
    }
    return idx
}

private fun isSentenceBoundaryBetween(
    left: Token,
    right: Token,
    originalText: String,
    byteToCharIndex: IntArray
): Boolean {
    val gapStart = Utf8OffsetMapper.charIndex(byteToCharIndex, left.end)
    val gapEnd = Utf8OffsetMapper.charIndex(byteToCharIndex, right.start)
    if (gapStart >= gapEnd) return false
    val gap = originalText.substring(gapStart, gapEnd)
    return '\n' in gap || gap.any { it in SENTENCE_PUNCTUATION }
}

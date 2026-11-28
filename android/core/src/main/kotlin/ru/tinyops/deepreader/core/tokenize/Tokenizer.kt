package ru.tinyops.deepreader.core.tokenize

import ru.tinyops.deepreader.core.model.Token

/**
 * Splits text into word tokens with exact UTF-8 byte offsets.
 *
 * Only word tokens are emitted: a contiguous run of letters or digits, plus an
 * embedded apostrophe in a contraction, a hyphen in a compound word, or a
 * period in a decimal number. Pure punctuation acts as a split boundary and is
 * never part of a token.
 */
object Tokenizer {
    private const val TYPOGRAPHIC_APOSTROPHE = '\u2019'
    private const val HYPHEN = '-'
    private const val PERIOD = '.'

    /** Returns the word tokens of [text] in reading order. */
    fun tokenize(text: String): List<Token> {
        if (text.isEmpty()) return emptyList()
        val scanner = Scanner(text)
        scanner.scan()
        return scanner.tokens
    }

    private class PendingJoin(val codePoint: Int)

    private class Scanner(private val text: String) {
        val tokens = ArrayList<Token>((text.length / 6).coerceAtLeast(8))

        private var charIndex = 0
        private var byteOffset = 0
        private var inToken = false
        private var tokenStart = 0
        private var tokenStartChar = 0
        private var tokenEnd = 0
        private var tokenEndChar = 0
        private var pending: PendingJoin? = null
        private var previousWasDigit = false

        fun scan() {
            while (charIndex < text.length) {
                val codePoint = text.codePointAt(charIndex)
                val charStart = charIndex
                val byteStart = byteOffset
                byteOffset += utf8Length(codePoint)
                charIndex += Character.charCount(codePoint)

                when {
                    isWordCodePoint(codePoint) -> onWord(codePoint, byteStart, charStart)
                    isJoinCodePoint(codePoint) -> if (inToken) pending = PendingJoin(codePoint)
                    else -> flush()
                }
            }
            flush()
        }

        private fun onWord(codePoint: Int, byteStart: Int, charStart: Int) {
            if (!inToken) {
                beginToken(byteStart, charStart)
            } else {
                val join = pending
                if (join != null && !joins(join.codePoint, codePoint)) {
                    flush()
                    beginToken(byteStart, charStart)
                } else {
                    pending = null
                }
            }
            tokenEnd = byteOffset
            tokenEndChar = charIndex
            previousWasDigit = Character.isDigit(codePoint)
        }

        private fun beginToken(byteStart: Int, charStart: Int) {
            inToken = true
            tokenStart = byteStart
            tokenStartChar = charStart
        }

        private fun joins(joinCodePoint: Int, nextCodePoint: Int): Boolean = when {
            isApostrophe(joinCodePoint) -> Character.isLetter(nextCodePoint)
            joinCodePoint == HYPHEN.code -> Character.isLetter(nextCodePoint)
            joinCodePoint == PERIOD.code -> Character.isDigit(nextCodePoint) && previousWasDigit
            else -> false
        }

        private fun flush() {
            if (inToken) {
                tokens.add(
                    Token(
                        index = tokens.size,
                        text = text.substring(tokenStartChar, tokenEndChar),
                        start = tokenStart,
                        end = tokenEnd
                    )
                )
            }
            inToken = false
            pending = null
            previousWasDigit = false
        }
    }

    private fun isWordCodePoint(codePoint: Int): Boolean = Character.isLetter(codePoint) || Character.isDigit(codePoint)

    private fun isApostrophe(codePoint: Int): Boolean =
        codePoint == '\''.code || codePoint == TYPOGRAPHIC_APOSTROPHE.code

    private fun isJoinCodePoint(codePoint: Int): Boolean =
        isApostrophe(codePoint) || codePoint == HYPHEN.code || codePoint == PERIOD.code

    /** UTF-8 byte length of one code point, counting an unpaired surrogate as one byte. */
    private fun utf8Length(codePoint: Int): Int = when {
        codePoint < 0x80 -> 1
        codePoint < 0x800 -> 2
        codePoint < 0x10000 -> if (codePoint in 0xD800..0xDFFF) 1 else 3
        else -> 4
    }
}

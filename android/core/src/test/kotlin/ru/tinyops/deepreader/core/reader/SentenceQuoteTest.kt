package ru.tinyops.deepreader.core.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.SentenceTranslation

class SentenceQuoteTest {
    @Test
    fun usesTheAnnotatedSpanThatCoversTheToken() {
        val text = "First sentence. Second sentence. Third one."
        val quote = extractSentenceQuote(
            tokenIndex = 1,
            tokens = wordTokens(text),
            originalText = text,
            sentences = listOf(SentenceTranslation(startIndex = 0, endIndex = 1, translation = "x"))
        )

        assertEquals("First sentence", quote)
    }

    @Test
    fun ignoresAnAnnotationThatDoesNotCoverTheToken() {
        val text = "First sentence. Second sentence. Third one."
        val quote = extractSentenceQuote(
            tokenIndex = 4,
            tokens = wordTokens(text),
            originalText = text,
            sentences = listOf(SentenceTranslation(startIndex = 0, endIndex = 1, translation = "x"))
        )

        assertEquals("Third one.", quote)
    }

    @Test
    fun fallsBackToSentencePunctuationWhenNothingIsAnnotated() {
        val text = "Café culture thrives. Next one follows!"
        val tokens = wordTokens(text)

        assertEquals(
            "Café culture thrives.",
            extractSentenceQuote(1, tokens, text, emptyList())
        )
        assertEquals(
            "Next one follows!",
            extractSentenceQuote(3, tokens, text, emptyList())
        )
    }

    @Test
    fun fallsBackToLineBreaksWhenTheTextHasNoPunctuation() {
        val text = "first line words\nsecond line words\nthird line"
        val tokens = wordTokens(text)

        assertEquals(
            "second line words",
            extractSentenceQuote(4, tokens, text, emptyList())
        )
    }

    @Test
    fun keepsTheClosingPunctuationAndQuoteOfTheSentence() {
        val text = "He said \"stop.\" Then he left."
        val tokens = wordTokens(text)

        assertEquals(
            "He said \"stop.\"",
            extractSentenceQuote(1, tokens, text, emptyList())
        )
    }

    @Test
    fun collapsesWhitespaceRunsInsideTheQuote() {
        val text = "First     part of it. Next."
        val tokens = wordTokens(text)

        assertEquals(
            "First part of it.",
            extractSentenceQuote(2, tokens, text, emptyList())
        )
    }

    @Test
    fun mapsUtf8ByteOffsetsForNonAsciiText() {
        val text = "Жизнь прекрасна. Второе предложение."
        val tokens = wordTokens(text)

        assertEquals(
            "Жизнь прекрасна.",
            extractSentenceQuote(1, tokens, text, emptyList())
        )
    }

    @Test
    fun boundsTheFallbackWindowToFiftyTokensEachWay() {
        val words = (0 until 120).map { "w$it" }
        val text = words.joinToString(" ")
        val tokens = wordTokens(text)

        val quote = extractSentenceQuote(60, tokens, text, emptyList())

        val quoted = quote.split(' ')
        assertEquals(101, quoted.size)
        assertEquals("w10", quoted.first())
        assertEquals("w110", quoted.last())
    }

    @Test
    fun returnsEmptyWhenTheIndexHasNoToken() {
        val text = "Short text here."
        val tokens = wordTokens(text)

        assertEquals("", extractSentenceQuote(99, tokens, text, emptyList()))
        assertEquals("", extractSentenceQuote(0, emptyList(), text, emptyList()))
        assertEquals("", extractSentenceQuote(0, tokens, "", emptyList()))
    }

    @Test
    fun fallsBackWhenTheAnnotationIsOutOfBounds() {
        val text = "Only one sentence here."
        val tokens = wordTokens(text)
        val sentence = SentenceTranslation(startIndex = 40, endIndex = 42, translation = "x")

        assertEquals("Only one sentence here.", extractSentenceQuote(1, tokens, text, listOf(sentence)))
    }

    @Test
    fun annotatedSpanKeepsTheOriginalInteriorWhitespace() {
        val text = "A  wide   spaced   sentence. Next."
        val quote = extractSentenceQuote(
            tokenIndex = 1,
            tokens = wordTokens(text),
            originalText = text,
            sentences = listOf(SentenceTranslation(startIndex = 0, endIndex = 3, translation = "x"))
        )

        assertTrue(quote.startsWith("A  wide"))
        assertEquals("A  wide   spaced   sentence", quote)
    }
}

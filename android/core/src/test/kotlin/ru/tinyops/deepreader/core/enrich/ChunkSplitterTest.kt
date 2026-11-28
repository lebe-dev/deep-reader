package ru.tinyops.deepreader.core.enrich

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.reader.wordTokens

class ChunkSplitterTest {
    @Test
    fun returnsNoSpansWithoutTokens() {
        assertTrue(chunkSpans("", emptyList(), 10).isEmpty())
    }

    @Test
    fun keepsAShortTextInOneChunk() {
        val text = "The quick brown fox jumps."
        val tokens = wordTokens(text)
        val spans = chunkSpans(text, tokens, 100)
        assertEquals(listOf(TokenSpan(0, tokens.size - 1)), spans)
    }

    @Test
    fun coversEveryTokenContiguously() {
        val text = "Alpha beta gamma. Delta epsilon zeta. Eta theta iota. " +
            "Kappa lambda mu. Nu xi omicron. Pi rho sigma. Tau upsilon phi."
        val tokens = wordTokens(text)
        val spans = chunkSpans(text, tokens, 5)
        assertTrue(spans.size >= 2, "expected multiple chunks, got $spans")

        var expected = 0
        for (span in spans) {
            assertEquals(expected, span.startIndex)
            assertTrue(span.endIndex >= span.startIndex)
            expected = span.endIndex + 1
        }
        assertEquals(tokens.size, expected)
    }

    @Test
    fun snapsBoundariesToSentenceEnds() {
        val text = "one two three. four five six. seven eight nine. ten eleven twelve."
        val tokens = wordTokens(text)
        val spans = chunkSpans(text, tokens, 4)
        for (span in spans.dropLast(1)) {
            val gap = byteGap(text, tokens, span.endIndex)
            assertTrue(gap.any { it == '.' || it == '!' || it == '?' }, "not a sentence boundary: $gap")
        }
    }

    @Test
    fun cutsAtTheHardCapWithoutSentencePunctuation() {
        val text = "a b c d e f g h i j k l m n o p q r s t"
        val tokens = wordTokens(text)
        val spans = chunkSpans(text, tokens, 4)
        val hardCap = 4 + 4 / 2
        assertTrue(spans.size >= 2, "expected the hard cap to force several chunks, got $spans")
        assertTrue(spans.all { it.length <= hardCap }, "a chunk exceeded the hard cap: $spans")
    }

    @Test
    fun treatsANonPositiveLimitAsOneToken() {
        val text = "one two three. four five."
        val tokens = wordTokens(text)
        val spans = chunkSpans(text, tokens, 0)
        assertEquals(tokens.size, spans.size)
        assertTrue(spans.all { it.length == 1 })
    }

    @Test
    fun flattenedSpansCoverTheFullRange() {
        val text = "First sentence here. Second one follows. Third and final."
        val tokens = wordTokens(text)
        val flattened = chunkSpans(text, tokens, 3).flatMap { it.startIndex..it.endIndex }
        assertEquals(tokens.indices.toList(), flattened)
    }

    @Test
    fun expandsAMidSentenceGapToTheWholeSentence() {
        val text = "one two three. four five six. seven eight nine."
        val tokens = wordTokens(text)
        assertEquals(listOf(TokenSpan(3, 5)), expandSpansToSentences(text, tokens, listOf(TokenSpan(4, 4))))
    }

    @Test
    fun coalescesAdjacentExpandedSentences() {
        val text = "one two three. four five six. seven eight nine."
        val tokens = wordTokens(text)
        val spans = listOf(TokenSpan(1, 1), TokenSpan(4, 4))
        assertEquals(listOf(TokenSpan(0, 5)), expandSpansToSentences(text, tokens, spans))
    }

    @Test
    fun returnsSpansUnchangedWithoutSourceText() {
        val tokens = wordTokens("one two three four five")
        val spans = listOf(TokenSpan(1, 2))
        assertEquals(spans, expandSpansToSentences("", tokens, spans))
    }

    @Test
    fun coalescesOverlappingAndAdjacentSpans() {
        assertEquals(listOf(TokenSpan(0, 7)), coalesceSpans(listOf(TokenSpan(5, 7), TokenSpan(0, 2), TokenSpan(3, 4))))
        assertEquals(listOf(TokenSpan(0, 6)), coalesceSpans(listOf(TokenSpan(0, 4), TokenSpan(2, 6))))
        assertEquals(listOf(TokenSpan(0, 2), TokenSpan(4, 5)), coalesceSpans(listOf(TokenSpan(4, 5), TokenSpan(0, 2))))
    }

    @Test
    fun rejectsAnInvertedSpan() {
        assertFailsWith<IllegalArgumentException> { TokenSpan(3, 1) }
    }

    private fun byteGap(text: String, tokens: List<Token>, index: Int): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val from = tokens[index].end.coerceIn(0, bytes.size)
        val to = tokens[index + 1].start.coerceIn(from, bytes.size)
        return String(bytes.copyOfRange(from, to), Charsets.UTF_8)
    }
}

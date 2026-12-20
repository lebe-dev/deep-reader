package ru.tinyops.deepreader.ui.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.SentenceTranslation
import ru.tinyops.deepreader.core.vocab.emptyVocabIndex

class ReaderInteractionTest {
    @Test
    fun attachTheCoveringSentenceTokenRangeToTheMenu() {
        val payload = payload(
            sentences = listOf(
                SentenceTranslation(0, 1, "Первое"),
                SentenceTranslation(2, 3, "Второе")
            )
        )

        val first = assertNotNull(buildReaderSentenceMenu(payload, emptyVocabIndex(), 0))
        val second = assertNotNull(buildReaderSentenceMenu(payload, emptyVocabIndex(), 3))

        assertEquals(0..1, first.sentenceRange)
        assertEquals("First sentence", first.original)
        assertEquals("Первое", first.translation)
        assertTrue(first.hasSentence)

        assertEquals(2..3, second.sentenceRange)
        assertEquals("Second sentence", second.original)
        assertEquals("Второе", second.translation)
    }

    @Test
    fun leavesTheSentenceRangeEmptyWhenNoSentenceCoversTheToken() {
        val payload = payload(
            sentences = listOf(SentenceTranslation(0, 1, "Первое"))
        )

        val menu = assertNotNull(buildReaderSentenceMenu(payload, emptyVocabIndex(), 3))

        assertNull(menu.sentenceRange)
        assertEquals("", menu.original)
        assertEquals("", menu.translation)
        assertFalse(menu.hasSentence)
        assertTrue(menu.hasQuote)
    }

    @Test
    fun opensNoMenuForAMissingToken() {
        val payload = payload(sentences = emptyList())

        assertNull(buildReaderSentenceMenu(payload, emptyVocabIndex(), 99))
    }

    private fun payload(sentences: List<SentenceTranslation>): ArticlePayload {
        val text = "First sentence. Second sentence."
        return ArticlePayload(
            id = "a1",
            status = ArticleStatus.ENRICHED,
            title = "A test",
            author = "",
            lang = "en",
            originalText = text,
            tokens = wordTokens(text),
            enrichment = Enrichment(sentences = sentences),
            enrichmentVersion = 1,
            enrichmentCoverage = 1.0
        )
    }
}

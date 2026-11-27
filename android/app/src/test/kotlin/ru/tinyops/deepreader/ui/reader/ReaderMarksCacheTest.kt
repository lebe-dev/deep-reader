package ru.tinyops.deepreader.ui.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.DifficultWord
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.vocab.buildVocabIndex
import ru.tinyops.deepreader.core.vocab.emptyVocabIndex

class ReaderMarksCacheTest {
    @Test
    fun reusesMarksUntilThePayloadOrVocabularyChanges() {
        val payload = payload()
        val index = emptyVocabIndex()
        val cache = ReaderMarksCache()

        val first = cache.of(payload, index)
        assertSame(first, cache.of(payload, index))

        val newIndex = buildVocabIndex(emptyList())
        val second = cache.of(payload, newIndex)
        assertNotSame(first, second)
        assertSame(second, cache.of(payload, newIndex))

        val third = cache.of(payload.copy(id = "b"), newIndex)
        assertNotSame(second, third)
        assertEquals(setOf(1), third.difficult)
    }

    private fun payload() = ArticlePayload(
        id = "a",
        status = ArticleStatus.ENRICHED,
        title = "A fox",
        author = "Writer",
        lang = "en",
        originalText = "The resilient fox.",
        tokens = wordTokens("The resilient fox."),
        enrichment = Enrichment(
            difficultWords = listOf(
                DifficultWord(tokenIndex = 1, lemma = "resilient", translation = "устойчивый", cefrLevel = "B2")
            )
        ),
        enrichmentVersion = 1,
        enrichmentCoverage = 1.0
    )
}

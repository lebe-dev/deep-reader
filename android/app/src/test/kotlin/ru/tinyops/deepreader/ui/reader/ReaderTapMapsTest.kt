package ru.tinyops.deepreader.ui.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.DifficultWord
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.Phrase
import ru.tinyops.deepreader.core.model.PhraseType

class ReaderTapMapsTest {
    @Test
    fun buildsTheLookupMapsFromTheEnrichment() {
        val text = "The resilient fox."
        val maps = ReaderTapMaps.build(payload(text))

        assertEquals("устойчивый", maps.difficultWords[1]?.translation)
        assertEquals(3..4, maps.phrases[3]?.let { it.startIndex..it.endIndex })
        assertEquals(text.length, maps.byteToCharIndex.last())
    }

    @Test
    fun reusesTheMapsOfTheSamePayloadInstance() {
        val cache = ReaderTapMapsCache()
        val payload = payload("The resilient fox.")

        val first = cache.of(payload)
        assertSame(first, cache.of(payload))

        val copy = payload.copy(id = "b")
        val second = cache.of(copy)
        assertNotSame(first, second)
        assertSame(second, cache.of(copy))

        val third = cache.of(payload)
        assertNotSame(second, third)
        assertEquals(first.difficultWords, third.difficultWords)
    }

    private fun payload(text: String) = ArticlePayload(
        id = "a",
        status = ArticleStatus.ENRICHED,
        title = "A fox",
        author = "Writer",
        lang = "en",
        originalText = text,
        tokens = wordTokens(text),
        enrichment = Enrichment(
            difficultWords = listOf(
                DifficultWord(
                    tokenIndex = 1,
                    lemma = "resilient",
                    translation = "устойчивый",
                    cefrLevel = "B2"
                )
            ),
            phrases = listOf(
                Phrase(
                    startIndex = 3,
                    endIndex = 4,
                    type = PhraseType.PHRASAL_VERB,
                    text = "over the",
                    translation = "через"
                )
            )
        ),
        enrichmentVersion = 1,
        enrichmentCoverage = 1.0
    )
}

package ru.tinyops.deepreader.core.enrich

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.CefrLevel
import ru.tinyops.deepreader.core.model.DifficultWord
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.GlossaryEntry
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.Phrase
import ru.tinyops.deepreader.core.model.PhraseType
import ru.tinyops.deepreader.core.model.SentenceTranslation
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.TranslationSource
import ru.tinyops.deepreader.core.model.VocabEntry

class EnrichmentSanitizerTest {
    @Test
    fun dropsInvalidAnnotationsAndKeepsValidOnes() {
        val tokens = listOf(
            token(0, "counting"),
            token(1, "semaphores", lemma = "semaphore"),
            token(2, "are"),
            token(3, "useful")
        )
        val input = Enrichment(
            difficultWords = listOf(
                word(1, "семафор"),
                word(1, "  "),
                word(99, "y"),
                word(-1, "z")
            ),
            phrases = listOf(
                phrase(0, 1, "counting semaphores"),
                phrase(0, 1, "semaphore"),
                phrase(3, 1, "x"),
                phrase(0, 1, "counting semaphores", translation = " "),
                phrase(0, 1, "  ")
            ),
            sentences = listOf(
                sentence(0, 3, "Семафоры полезны"),
                sentence(2, 0, "x"),
                sentence(0, 3, "   "),
                sentence(0, 99, "x")
            ),
            glossary = listOf(GlossaryEntry("semaphore", "a sync primitive"))
        )

        val clean = sanitizeEnrichment(input, tokens)

        assertEquals(listOf(word(1, "семафор")), clean.difficultWords)
        assertEquals(listOf(phrase(0, 1, "counting semaphores"), phrase(0, 1, "counting semaphores")), clean.phrases)
        assertEquals(listOf(sentence(0, 3, "Семафоры полезны")), clean.sentences)
        assertEquals(input.glossary, clean.glossary)
    }

    @Test
    fun recoversAnEchoedTranslationFromTheGlossary() {
        val tokens = listOf(token(0, "semaphore"), token(1, "mutex"), token(2, "useful"))
        val input = Enrichment(
            difficultWords = listOf(
                word(0, "Semaphore"),
                word(1, "mutex"),
                word(2, "полезный")
            ),
            glossary = listOf(GlossaryEntry("semaphore", " примитив синхронизации "))
        )

        val clean = sanitizeEnrichment(input, tokens)

        assertEquals(2, clean.difficultWords.size)
        assertEquals("примитив синхронизации", clean.difficultWords[0].translation)
        assertEquals(TranslationSource.GLOSSARY, clean.difficultWords[0].source)
        assertEquals(2, clean.difficultWords[1].tokenIndex)
        assertEquals("", clean.difficultWords[1].source)
    }

    @Test
    fun recoversAnEchoedTranslationThroughTheGlossaryLemma() {
        val tokens = listOf(token(0, "ran", lemma = "run"))
        val input = Enrichment(
            difficultWords = listOf(word(0, "ran", lemma = "run")),
            glossary = listOf(GlossaryEntry("Run", "бежать"))
        )

        val clean = sanitizeEnrichment(input, tokens)

        assertEquals("бежать", clean.difficultWords.single().translation)
        assertEquals(TranslationSource.GLOSSARY, clean.difficultWords.single().source)
    }

    @Test
    fun doesNotMutateTheInput() {
        val input = Enrichment(difficultWords = listOf(word(0, "слово"), word(50, "x")))
        sanitizeEnrichment(input, wordTokens(3))
        assertEquals(2, input.difficultWords.size)
    }

    @Test
    fun dropsAKnownWordInAnyInflection() {
        val tokens = listOf(token(0, "proved"), token(1, "resilience", lemma = "resilient"), token(2, "throughout"))
        val input = Enrichment(
            difficultWords = listOf(
                word(1, "устойчивость", lemma = "resilience"),
                word(2, "на протяжении", lemma = "throughout")
            )
        )
        val vocabulary = KnownVocabulary(listOf(vocabWord("resilient", 3)))

        val clean = sanitizeEnrichment(input, tokens, vocabulary)

        assertEquals(1, clean.difficultWords.size)
        assertEquals(2, clean.difficultWords.single().tokenIndex)
    }

    @Test
    fun keepsSentencesThatContainKnownWords() {
        val tokens = listOf(token(0, "resilience", lemma = "resilient"), token(1, "matters"))
        val input = Enrichment(
            difficultWords = listOf(word(0, "устойчивость", lemma = "resilience")),
            sentences = listOf(sentence(0, 1, "Устойчивость важна."))
        )

        val clean = sanitizeEnrichment(input, tokens, KnownVocabulary(listOf(vocabWord("resilient", 3))))

        assertTrue(clean.difficultWords.isEmpty())
        assertEquals(1, clean.sentences.size)
    }

    @Test
    fun dropsAKnownPhraseInAnyInflection() {
        val tokens = listOf(
            token(0, "He"),
            token(1, "spilling", lemma = "spill"),
            token(2, "the"),
            token(3, "beans", lemma = "bean")
        )
        val input = Enrichment(
            phrases = listOf(phrase(1, 3, "spilling the beans", PhraseType.IDIOM, "выдал секрет"))
        )
        val vocabulary = KnownVocabulary(listOf(vocabPhrase("spill the bean", 4)))

        assertTrue(sanitizeEnrichment(input, tokens, vocabulary).phrases.isEmpty())
    }

    @Test
    fun keepsEverythingWithoutAVocabulary() {
        val tokens = listOf(token(0, "resilience", lemma = "resilient"))
        val input = Enrichment(difficultWords = listOf(word(0, "устойчивость", lemma = "resilience")))

        assertEquals(1, sanitizeEnrichment(input, tokens).difficultWords.size)
        assertEquals(1, sanitizeEnrichment(input, tokens, KnownVocabulary(emptyList())).difficultWords.size)
    }

    @Test
    fun acceptsAPhraseWhoseTextDiffersOnlyInCaseAndPunctuation() {
        val tokens = listOf(token(0, "Take"), token(1, "off"))
        val input = Enrichment(phrases = listOf(phrase(0, 1, "take off!")))

        assertEquals(1, sanitizeEnrichment(input, tokens).phrases.size)
    }

    @Test
    fun realignsNearbyPhraseAndBackfillsBlankText() {
        val tokens = listOf(token(0, "before"), token(1, "second"), token(2, "chunk"), token(3, "starts"))
        val input = Enrichment(
            phrases = listOf(
                phrase(2, 2, "second chunk"),
                phrase(3, 3, " ")
            )
        )

        val clean = sanitizeEnrichment(input, tokens)

        assertEquals(1, clean.phrases[0].startIndex)
        assertEquals(2, clean.phrases[0].endIndex)
        assertEquals("starts", clean.phrases[1].text)
    }

    @Test
    fun clampsExclusiveSentenceEndAtArticleBoundary() {
        val tokens = listOf(token(0, "one"), token(1, "two"))
        val clean = sanitizeEnrichment(Enrichment(sentences = listOf(sentence(0, 2, "раз два"))), tokens)
        assertEquals(1, clean.sentences.single().endIndex)
    }

    @Test
    fun mergesIdempotentlyAndKeepsExistingData() {
        val existing = Enrichment(
            difficultWords = listOf(word(0, "x")),
            phrases = listOf(phrase(0, 1, "word word")),
            sentences = listOf(sentence(0, 2, "x")),
            glossary = listOf(GlossaryEntry("alpha", "a"))
        )
        val addition = Enrichment(
            difficultWords = listOf(word(0, "dup"), word(4, "new")),
            phrases = listOf(phrase(0, 1, "word word", translation = "dup"), phrase(3, 4, "word word")),
            sentences = listOf(sentence(1, 3, "overlap"), sentence(3, 5, "clean")),
            glossary = listOf(GlossaryEntry("alpha", "dup"), GlossaryEntry("beta", "b"))
        )

        val merged = mergeEnrichment(existing, addition)

        assertEquals(2, merged.difficultWords.size)
        assertEquals(2, merged.phrases.size)
        assertEquals(2, merged.sentences.size)
        assertEquals(2, merged.glossary.size)
        assertEquals(merged, mergeEnrichment(merged, addition))
        assertEquals(1, existing.sentences.size)
    }

    @Test
    fun uncoveredSpansReportsTheComplementOfTheSentences() {
        assertEquals(emptyList(), uncoveredSpans(Enrichment(sentences = listOf(sentence(0, 4))), 5))
        assertEquals(listOf(TokenSpan(0, 2)), uncoveredSpans(Enrichment(), 3))
        assertEquals(listOf(TokenSpan(3, 5)), uncoveredSpans(Enrichment(sentences = listOf(sentence(0, 2))), 6))
        assertEquals(
            listOf(TokenSpan(2, 4)),
            uncoveredSpans(Enrichment(sentences = listOf(sentence(0, 1), sentence(5, 7))), 8)
        )
        assertEquals(
            listOf(TokenSpan(0, 2), TokenSpan(5, 7)),
            uncoveredSpans(Enrichment(sentences = listOf(sentence(3, 4))), 8)
        )
        assertEquals(emptyList(), uncoveredSpans(Enrichment(), 0))
        assertEquals(
            emptyList(),
            uncoveredSpans(Enrichment(sentences = listOf(sentence(0, 3), sentence(2, 5))), 6)
        )
        assertEquals(
            listOf(TokenSpan(2, 3)),
            uncoveredSpans(Enrichment(sentences = listOf(sentence(-5, 1))), 4)
        )
    }

    @Test
    fun spanCoveredRequiresEveryTokenInTheSpan() {
        val enrichment = Enrichment(sentences = listOf(sentence(0, 2)))
        assertTrue(spanCovered(enrichment, TokenSpan(0, 2)))
        assertFalse(spanCovered(enrichment, TokenSpan(0, 3)))
        assertFalse(spanCovered(enrichment, TokenSpan(5, 6)))
    }

    @Test
    fun sentenceCoverageIsTheCoveredFraction() {
        val half = Enrichment(sentences = listOf(sentence(0, 1)))
        assertEquals(0.5, sentenceCoverage(half, 4))
        assertEquals(0.0, sentenceCoverage(Enrichment(), 0))
        assertEquals(1.0, sentenceCoverage(Enrichment(sentences = listOf(sentence(0, 9))), 4))
        assertEquals(0.0, sentenceCoverage(Enrichment(), 4))
    }

    private fun wordTokens(count: Int): List<Token> = (0 until count).map { token(it, "word") }

    private fun token(index: Int, text: String, lemma: String? = null): Token = Token(
        index = index,
        text = text,
        start = index * 10,
        end = index * 10 + text.length,
        lemma = lemma
    )

    private fun word(tokenIndex: Int, translation: String, lemma: String = "word"): DifficultWord = DifficultWord(
        tokenIndex = tokenIndex,
        lemma = lemma,
        translation = translation,
        cefrLevel = CefrLevel.B2
    )

    private fun phrase(
        start: Int,
        end: Int,
        text: String,
        type: String = PhraseType.TERM,
        translation: String = "перевод"
    ): Phrase = Phrase(startIndex = start, endIndex = end, type = type, text = text, translation = translation)

    private fun sentence(start: Int, end: Int, translation: String = "x"): SentenceTranslation =
        SentenceTranslation(startIndex = start, endIndex = end, translation = translation)

    private fun vocabWord(lemma: String, count: Int): VocabEntry = VocabEntry(
        entryKey = "word:ru:$lemma",
        kind = LookupKind.WORD,
        lemma = lemma,
        targetLang = "ru",
        surfaceForms = emptyList(),
        count = count,
        firstSeen = "",
        lastSeen = "",
        latestTranslation = "перевод",
        latestContext = "",
        latestArticleId = "",
        latestArticleTitle = "",
        updatedAt = ""
    )

    private fun vocabPhrase(base: String, count: Int): VocabEntry = VocabEntry(
        entryKey = "phrase:ru:$base",
        kind = LookupKind.PHRASE,
        lemma = base,
        targetLang = "ru",
        surfaceForms = emptyList(),
        count = count,
        firstSeen = "",
        lastSeen = "",
        latestTranslation = "перевод",
        latestContext = "",
        latestArticleId = "",
        latestArticleTitle = "",
        updatedAt = ""
    )
}

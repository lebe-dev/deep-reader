package ru.tinyops.deepreader.core.enrich

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.VocabEntry

class KnownVocabularyTest {
    @Test
    fun matchesAWordInAnyInflectionThroughItsLemma() {
        val vocabulary = KnownVocabulary(listOf(vocabWord("resilient", 3)))
        assertTrue(vocabulary.knowsWord(token(1, "resilience", lemma = "resilient")))
        assertFalse(vocabulary.knowsWord(token(2, "throughout")))
    }

    @Test
    fun fallsBackToTheNormalizedSurfaceForm() {
        val entry = VocabEntry(
            entryKey = "word:ru:k8s",
            kind = LookupKind.WORD,
            lemma = "k8s",
            targetLang = "ru",
            surfaceForms = listOf("kubernetes"),
            count = 1,
            firstSeen = "",
            lastSeen = "",
            latestTranslation = "кубернетес",
            latestContext = "",
            latestArticleId = "",
            latestArticleTitle = "",
            updatedAt = ""
        )
        val vocabulary = KnownVocabulary(listOf(entry))
        assertTrue(vocabulary.knowsWord(token(0, "Kubernetes")))
    }

    @Test
    fun aPhraseEntryDoesNotAnswerForASingleWord() {
        val entry = vocabPhrase("spill the bean", 2)
            .copy(surfaceForms = listOf("spill"))
        val vocabulary = KnownVocabulary(listOf(entry))
        assertFalse(vocabulary.knowsWord(token(0, "spill")))
    }

    @Test
    fun matchesAPhraseThroughItsLemmaSequence() {
        val tokens = listOf(
            token(0, "He"),
            token(1, "spilling", lemma = "spill"),
            token(2, "the"),
            token(3, "beans", lemma = "bean")
        )
        val vocabulary = KnownVocabulary(listOf(vocabPhrase("spill the bean", 4)))
        assertTrue(vocabulary.knowsPhrase(tokens, 1, 3))
        assertFalse(vocabulary.knowsPhrase(tokens, 0, 2))
        assertFalse(vocabulary.knowsPhrase(tokens, 1, 9))
    }

    @Test
    fun anEmptyVocabularyKnowsNothing() {
        val vocabulary = KnownVocabulary(emptyList())
        assertTrue(vocabulary.isEmpty())
        assertFalse(vocabulary.knowsWord(token(0, "resilience", lemma = "resilient")))
        assertFalse(vocabulary.knowsPhrase(listOf(token(0, "spill")), 0, 0))
        assertTrue(vocabulary.narrowForTokens(listOf(token(0, "word"))).isEmpty())
    }

    @Test
    fun narrowsThePromptToTheTokensBeingSent() {
        val entries = listOf(vocabWord("resilient", 5), vocabWord("ubiquitous", 9))
        val tokens = listOf(token(0, "resilience", lemma = "resilient"), token(1, "matters"))
        assertEquals(listOf("resilient"), KnownVocabulary(entries).narrowForTokens(tokens))
    }

    @Test
    fun narrowsInflectedOccurrences() {
        val entries = listOf(vocabWord("run", 3))
        assertEquals(listOf("run"), KnownVocabulary(entries).narrowForTokens(listOf(token(0, "ran", lemma = "run"))))
    }

    @Test
    fun narrowsPhrasesWhoseFirstLemmaAppears() {
        val entries = listOf(vocabPhrase("spill the bean", 4))
        val tokens = listOf(token(0, "spilling", lemma = "spill"), token(1, "secrets"))
        assertEquals(listOf("spill the bean"), KnownVocabulary(entries).narrowForTokens(tokens))
    }

    @Test
    fun ranksByCountAndCapsTheList() {
        val entries = mutableListOf<VocabEntry>()
        val tokens = mutableListOf<Token>()
        repeat(MAX_KNOWN_TERMS_IN_PROMPT + 50) { index ->
            val lemma = "term%03d".format(index)
            entries += vocabWord(lemma, index)
            tokens += token(index, lemma)
        }

        val narrowed = KnownVocabulary(entries).narrowForTokens(tokens)

        assertEquals(MAX_KNOWN_TERMS_IN_PROMPT, narrowed.size)
        assertEquals("term%03d".format(MAX_KNOWN_TERMS_IN_PROMPT + 49), narrowed.first())
    }

    @Test
    fun narrowsNothingWithoutTokens() {
        val vocabulary = KnownVocabulary(listOf(vocabWord("resilient", 1)))
        assertTrue(vocabulary.narrowForTokens(emptyList()).isEmpty())
    }

    @Test
    fun skipsEntriesWithoutAKeyOrSurfaceForms() {
        val broken = vocabWord("ignored", 1).copy(entryKey = "", surfaceForms = listOf(""))
        val vocabulary = KnownVocabulary(listOf(broken))
        assertTrue(vocabulary.isEmpty())
    }

    private fun vocabWord(lemma: String, count: Int, vararg surfaceForms: String): VocabEntry = VocabEntry(
        entryKey = "word:ru:$lemma",
        kind = LookupKind.WORD,
        lemma = lemma,
        targetLang = "ru",
        surfaceForms = surfaceForms.toList(),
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

    private fun token(index: Int, text: String, lemma: String? = null): Token = Token(
        index = index,
        text = text,
        start = index * 10,
        end = index * 10 + text.length,
        lemma = lemma
    )
}

package ru.tinyops.deepreader.core.vocab

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.VocabEntry

class VocabOverlayTest {
    @Test
    fun matchesACollectedWordInAnyInflectionViaTheTokenLemma() {
        val index = buildVocabIndex(listOf(wordEntry()))
        // The article says "resilience"; the vocabulary holds "resilient".
        assertEquals("word:ru:resilient", matchWord(index, tokenAt("resilience", lemma = "resilient"))?.entryKey)
    }

    @Test
    fun matchesTheUninflectedFormWithNoLemmaOnTheToken() {
        val index = buildVocabIndex(listOf(wordEntry()))
        assertEquals("word:ru:resilient", matchWord(index, tokenAt("Resilient"))?.entryKey)
    }

    @Test
    fun fallsBackToObservedSurfaceFormsForOutOfVocabularyEntries() {
        // The lemmatizer never recognized this, so the key came from elsewhere.
        val index =
            buildVocabIndex(
                listOf(wordEntry(entryKey = "word:ru:k8s", lemma = "k8s", surfaceForms = listOf("kubernetes")))
            )
        assertEquals("word:ru:k8s", matchWord(index, tokenAt("Kubernetes"))?.entryKey)
    }

    @Test
    fun doesNotMatchAnUnrelatedWord() {
        val index = buildVocabIndex(listOf(wordEntry()))
        assertNull(matchWord(index, tokenAt("markets", lemma = "market")))
    }

    @Test
    fun ignoresTombstonedEntriesSoADeletedWordLeavesTheOverlayAtOnce() {
        val index = buildVocabIndex(listOf(wordEntry(deletedAt = "2026-06-11T00:00:00Z")))
        assertNull(matchWord(index, tokenAt("resilient")))
        assertTrue(index.words.isEmpty())
    }

    @Test
    fun matchesAPhraseSequenceInAnyInflection() {
        val index = buildVocabIndex(listOf(phraseEntry()))
        val match = matchPhraseAt(index, phraseTokens(), 1)
        assertEquals(1, match?.startIndex)
        assertEquals(3, match?.endIndex)
        assertEquals("phrase:ru:spill the bean", match?.entry?.entryKey)
    }

    @Test
    fun matchesFromAnyTokenInsideThePhraseNotOnlyItsFirst() {
        val index = buildVocabIndex(listOf(phraseEntry()))
        val match = matchPhraseAt(index, phraseTokens(), 3)
        assertEquals(1, match?.startIndex)
        assertEquals(3, match?.endIndex)
    }

    @Test
    fun prefersTheLongestCandidate() {
        val index =
            buildVocabIndex(
                listOf(
                    phraseEntry(),
                    phraseEntry(entryKey = "phrase:ru:spill the", lemma = "spill the")
                )
            )
        assertEquals("phrase:ru:spill the bean", matchPhraseAt(index, phraseTokens(), 1)?.entry?.entryKey)
        assertEquals(3, index.longestPhrase)
    }

    @Test
    fun recordsTheLongestPhraseOnceAtBuildTime() {
        val index = buildVocabIndex(listOf(phraseEntry()))
        assertEquals(3, index.longestPhrase)
        assertEquals(0, emptyVocabIndex().longestPhrase)
    }

    @Test
    fun doesNotMatchAPartialOrBrokenSequence() {
        val index = buildVocabIndex(listOf(phraseEntry()))
        val other = listOf(tokenAt("spilling", index = 0, lemma = "spill"), tokenAt("coffee", index = 1))
        assertNull(matchPhraseAt(index, other, 0))
    }

    @Test
    fun returnsNullForAnEmptyIndex() {
        assertNull(matchPhraseAt(emptyVocabIndex(), phraseTokens(), 1))
    }

    @Test
    fun marksEveryOccurrenceOfAKnownLemmaInAnyInflection() {
        val index = buildVocabIndex(listOf(wordEntry()))
        val marked = buildOverlayIndices(index, overlayTokens(), annotated = { false })
        assertEquals(listOf(1, 3), marked.sorted())
    }

    @Test
    fun neverMarksTokensTheEnrichmentAlreadyAnnotated() {
        // Enrichment outranks the overlay; decorating both would mislead.
        val index = buildVocabIndex(listOf(wordEntry()))
        val marked = buildOverlayIndices(index, overlayTokens(), annotated = { it == 1 })
        assertEquals(listOf(3), marked.sorted())
    }

    @Test
    fun marksEveryTokenOfAMatchedPhrase() {
        val index = buildVocabIndex(listOf(phraseEntry()))
        val tokens =
            listOf(
                tokenAt("He", index = 0),
                tokenAt("spilled", index = 1, lemma = "spill"),
                tokenAt("the", index = 2),
                tokenAt("beans", index = 3, lemma = "bean")
            )
        assertEquals(listOf(1, 2, 3), buildOverlayIndices(index, tokens, annotated = { false }).sorted())
    }

    @Test
    fun marksNothingForAnEmptyVocabulary() {
        assertTrue(buildOverlayIndices(emptyVocabIndex(), overlayTokens(), annotated = { false }).isEmpty())
    }

    @Test
    fun resolvesAPhraseBeforeAWordForTheSameToken() {
        val index =
            buildVocabIndex(
                listOf(
                    wordEntry(entryKey = "word:ru:spill", lemma = "spill"),
                    phraseEntry()
                )
            )
        val match = matchVocabAt(index, phraseTokens(), 1)
        assertTrue(match is VocabMatch.Phrase)
        assertEquals(1, match.startIndex)
        assertEquals(3, match.endIndex)
    }

    @Test
    fun resolvesAVocabularyWordWhenNoPhraseCoversTheToken() {
        val index = buildVocabIndex(listOf(wordEntry()))
        val match = matchVocabAt(index, overlayTokens(), 1)
        assertTrue(match is VocabMatch.Word)
        assertEquals("word:ru:resilient", match.entry.entryKey)
    }

    @Test
    fun matchesPhrasesContainingContractionsAndHyphens() {
        val index = buildVocabIndex(
            listOf(
                phraseEntry(entryKey = "phrase:ru:don t worry", lemma = "don't worry"),
                phraseEntry(entryKey = "phrase:ru:well known fact", lemma = "well-known fact")
            )
        )
        val tokens = listOf(
            tokenAt("don't", index = 0),
            tokenAt("worry", index = 1),
            tokenAt("well-known", index = 2),
            tokenAt("fact", index = 3)
        )
        val contraction = matchPhraseAt(index, tokens, 1)
        assertEquals("phrase:ru:don t worry", contraction?.entry?.entryKey)
        assertEquals(0, contraction?.startIndex)
        assertEquals(1, contraction?.endIndex)

        val hyphenated = matchPhraseAt(index, tokens, 3)
        assertEquals("phrase:ru:well known fact", hyphenated?.entry?.entryKey)
        assertEquals(2, hyphenated?.startIndex)
        assertEquals(3, hyphenated?.endIndex)
    }

    @Test
    fun prefersLongerEncompassingPhraseOverShorterSuffix() {
        val index = buildVocabIndex(
            listOf(
                phraseEntry(entryKey = "phrase:ru:in the long run", lemma = "in the long run"),
                phraseEntry(entryKey = "phrase:ru:long run", lemma = "long run")
            )
        )
        val tokens = listOf(
            tokenAt("in", index = 0),
            tokenAt("the", index = 1),
            tokenAt("long", index = 2),
            tokenAt("run", index = 3)
        )
        val match = matchPhraseAt(index, tokens, 3)
        assertEquals("phrase:ru:in the long run", match?.entry?.entryKey)
        assertEquals(0, match?.startIndex)
        assertEquals(3, match?.endIndex)
    }

    private fun phraseTokens() = listOf(
        tokenAt("He", index = 0),
        tokenAt("spilling", index = 1, lemma = "spill"),
        tokenAt("the", index = 2),
        tokenAt("beans", index = 3, lemma = "bean"),
        tokenAt("again", index = 4)
    )

    private fun overlayTokens() = listOf(
        tokenAt("The", index = 0),
        tokenAt("resilience", index = 1, lemma = "resilient"),
        tokenAt("of", index = 2),
        tokenAt("resilient", index = 3)
    )
}

private fun tokenAt(text: String, index: Int = 0, lemma: String? = null): Token =
    Token(index = index, text = text, start = index * 10, end = index * 10 + text.length, lemma = lemma)

private fun wordEntry(
    entryKey: String = "word:ru:resilient",
    kind: String = LookupKind.WORD,
    lemma: String = "resilient",
    surfaceForms: List<String> = listOf("resilient"),
    deletedAt: String? = null
): VocabEntry = VocabEntry(
    entryKey = entryKey,
    kind = kind,
    lemma = lemma,
    targetLang = "ru",
    surfaceForms = surfaceForms,
    count = 3,
    firstSeen = "",
    lastSeen = "",
    latestTranslation = "устойчивый",
    latestContext = "",
    latestArticleId = "",
    latestArticleTitle = "",
    updatedAt = "",
    deletedAt = deletedAt
)

private fun phraseEntry(
    entryKey: String = "phrase:ru:spill the bean",
    lemma: String = "spilled the beans"
): VocabEntry = wordEntry(entryKey = entryKey, kind = LookupKind.PHRASE, lemma = lemma, surfaceForms = emptyList())
    .copy(latestTranslation = "выдать секрет", latestPhraseType = "idiom")

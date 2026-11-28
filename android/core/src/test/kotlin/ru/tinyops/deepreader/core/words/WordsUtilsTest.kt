package ru.tinyops.deepreader.core.words

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.VocabEntry

class WordsUtilsTest {
    @Test
    fun acceptsTheValidFilterAndSortValues() {
        assertEquals(WordsFilter.WORD, WordsFilter.parse("word"))
        assertEquals(WordsFilter.PHRASE, WordsFilter.parse("phrase"))
        assertEquals(WordsSort.RECENT, WordsSort.parse("recent"))
        assertEquals(WordsSort.ALPHA, WordsSort.parse("alpha"))
    }

    @Test
    fun fallsBackToTheDefaultsForAnythingElse() {
        // The values may come from persisted UI state, so garbage must not break.
        assertEquals(WordsFilter.ALL, WordsFilter.parse("nonsense"))
        assertEquals(WordsFilter.ALL, WordsFilter.parse(null))
        assertEquals(WordsSort.FREQUENCY, WordsSort.parse(null))
        assertEquals(WordsSort.FREQUENCY, WordsSort.parse(""))
    }

    @Test
    fun matchesTheLemmaAndTheTranslation() {
        assertTrue(matchesQuery(entry(), "resil"))
        assertTrue(matchesQuery(entry(), "устойч"))
    }

    @Test
    fun matchesAnObservedInflectionSoTypingASurfaceFormFindsItsEntry() {
        assertTrue(matchesQuery(entry().copy(surfaceForms = listOf("resilient", "resiliency")), "resiliency"))
    }

    @Test
    fun isCaseInsensitiveAndTreatsAnEmptyQueryAsEverything() {
        assertTrue(matchesQuery(entry(), "RESIL"))
        assertTrue(matchesQuery(entry(), "   "))
    }

    @Test
    fun rejectsANonMatch() {
        assertFalse(matchesQuery(entry(), "zzz"))
    }

    @Test
    fun filtersByKind() {
        assertTrue(matchesFilter(entry(), WordsFilter.ALL))
        assertTrue(matchesFilter(entry(), WordsFilter.WORD))
        assertFalse(matchesFilter(entry(), WordsFilter.PHRASE))
        assertTrue(matchesFilter(entry().copy(kind = LookupKind.PHRASE), WordsFilter.PHRASE))
    }

    @Test
    fun ordersByCountDescendingForFrequency() {
        val a = entry().copy(entryKey = "a", count = 2)
        val b = entry().copy(entryKey = "b", count = 9)
        assertTrue(compareWords(a, b, WordsSort.FREQUENCY) > 0)
    }

    @Test
    fun ordersByLastSeenDescendingForRecent() {
        val older = entry().copy(entryKey = "a", lastSeen = "2026-06-01T00:00:00Z")
        val newer = entry().copy(entryKey = "b", lastSeen = "2026-06-20T00:00:00Z")
        assertTrue(compareWords(older, newer, WordsSort.RECENT) > 0)
    }

    @Test
    fun ordersByFirstSeenAscendingForOldest() {
        val first = entry().copy(entryKey = "a", firstSeen = "2026-01-01T00:00:00Z")
        val later = entry().copy(entryKey = "b", firstSeen = "2026-06-01T00:00:00Z")
        assertTrue(compareWords(first, later, WordsSort.OLDEST) < 0)
    }

    @Test
    fun ordersAlphabeticallyForAlpha() {
        val a = entry().copy(entryKey = "a", lemma = "apple")
        val z = entry().copy(entryKey = "z", lemma = "zebra")
        assertTrue(compareWords(a, z, WordsSort.ALPHA) < 0)
    }

    @Test
    fun breaksTiesOnTheEntryKeySoTheOrderIsStable() {
        val a = entry().copy(entryKey = "word:ru:aaa", count = 5)
        val b = entry().copy(entryKey = "word:ru:bbb", count = 5)
        assertTrue(compareWords(a, b, WordsSort.FREQUENCY) < 0)
        assertTrue(compareWords(b, a, WordsSort.FREQUENCY) > 0)
    }

    @Test
    fun ordersByFrequencyByDefault() {
        assertEquals(
            listOf("ubiquitous", "take off", "mitigate"),
            selectWords(sampleEntries()).map { it.lemma }
        )
    }

    @Test
    fun appliesTheKindFilter() {
        assertEquals(listOf("take off"), selectWords(sampleEntries(), filter = WordsFilter.PHRASE).map { it.lemma })
    }

    @Test
    fun appliesTheSearchQuery() {
        assertEquals(listOf("take off"), selectWords(sampleEntries(), query = "взлет").map { it.lemma })
    }

    @Test
    fun excludesTombstonedEntries() {
        val entries = sampleEntries() + entry().copy(entryKey = "gone", deletedAt = "2026-06-11")
        assertFalse(selectWords(entries).any { it.entryKey == "gone" })
    }

    @Test
    fun ordersByTheDisplayedCountIncludingUnflushedTaps() {
        // "mitigate" has three pending lookups, so it must outrank
        // "ubiquitous" exactly as it does in the numbers on screen.
        val countOf = { candidate: VocabEntry -> candidate.count + if (candidate.lemma == "mitigate") 6 else 0 }
        assertEquals(
            listOf("mitigate", "ubiquitous", "take off"),
            selectWords(sampleEntries(), countOf = countOf).map { it.lemma }
        )
    }

    @Test
    fun doesNotMutateTheInput() {
        val input = sampleEntries()
        val ordered = selectWords(input, sort = WordsSort.ALPHA)
        assertNotSame(input, ordered)
        assertEquals(sampleEntries().map { it.lemma }, input.map { it.lemma })
    }

    @Test
    fun hidesTheOnlySurfaceFormWhenItIsTheLemmaItself() {
        assertEquals(emptyList(), displayableSurfaceForms(entry().copy(surfaceForms = listOf("resilient"))))
    }

    @Test
    fun hidesSurfaceFormsWhenThereAreNone() {
        assertEquals(emptyList(), displayableSurfaceForms(entry().copy(surfaceForms = emptyList())))
    }

    @Test
    fun keepsSurfaceFormsThatAddSomething() {
        assertEquals(
            listOf("resilient", "resiliency"),
            displayableSurfaceForms(entry().copy(surfaceForms = listOf("resilient", "resiliency")))
        )
    }

    @Test
    fun splitsHighlightsAroundEachMatchCaseInsensitively() {
        assertEquals(
            listOf(
                HighlightSegment("Resil", match = true),
                HighlightSegment("ient ", match = false),
                HighlightSegment("resil", match = true),
                HighlightSegment("ience", match = false)
            ),
            highlightSegments("Resilient resilience", "resil")
        )
    }

    @Test
    fun returnsTheWholeTextUnmatchedForAnEmptyQuery() {
        assertEquals(listOf(HighlightSegment("resilient", match = false)), highlightSegments("resilient", ""))
    }

    @Test
    fun returnsTheWholeTextUnmatchedWhenNothingMatches() {
        assertEquals(listOf(HighlightSegment("resilient", match = false)), highlightSegments("resilient", "zzz"))
    }

    @Test
    fun preservesTheOriginalTextWhenTheSegmentsAreRejoined() {
        val text = "The resilient market"
        assertEquals(text, highlightSegments(text, "resilient").joinToString("") { it.text })
    }

    @Test
    fun highlightsSafelyWhenLowercaseExpandsCharacterLength() {
        val segments = highlightSegments("\u0130stanbul", "bul")
        assertEquals(
            listOf(
                HighlightSegment("\u0130stan", match = false),
                HighlightSegment("bul", match = true)
            ),
            segments
        )
    }

    @Test
    fun sortsMixedPrecisionTimestampsByInstant() {
        val older = entry().copy(entryKey = "word:ru:a", lastSeen = "2026-07-31T12:00:00Z")
        val newer = entry().copy(entryKey = "word:ru:b", lastSeen = "2026-07-31T12:00:00.500Z")
        assertEquals(
            listOf("word:ru:b", "word:ru:a"),
            selectWords(listOf(older, newer), sort = WordsSort.RECENT).map { it.entryKey }
        )
    }

    private fun sampleEntries() = listOf(
        entry().copy(entryKey = "word:ru:mitigate", lemma = "mitigate", count = 3),
        entry().copy(entryKey = "word:ru:ubiquitous", lemma = "ubiquitous", count = 7),
        entry().copy(
            entryKey = "phrase:ru:take off",
            kind = LookupKind.PHRASE,
            lemma = "take off",
            count = 4,
            latestTranslation = "взлетать"
        )
    )
}

private fun entry(): VocabEntry = VocabEntry(
    entryKey = "word:ru:resilient",
    kind = LookupKind.WORD,
    lemma = "resilient",
    targetLang = "ru",
    surfaceForms = listOf("resilient"),
    count = 3,
    firstSeen = "2026-06-01T00:00:00Z",
    lastSeen = "2026-06-10T00:00:00Z",
    latestTranslation = "устойчивый",
    latestContext = "",
    latestArticleId = "a1",
    latestArticleTitle = "The Economist",
    updatedAt = "2026-06-10T00:00:00Z"
)

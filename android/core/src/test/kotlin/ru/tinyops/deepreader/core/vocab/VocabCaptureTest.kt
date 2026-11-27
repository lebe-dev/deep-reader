package ru.tinyops.deepreader.core.vocab

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.DifficultWord
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.LookupSource
import ru.tinyops.deepreader.core.model.Phrase
import ru.tinyops.deepreader.core.model.SentenceTranslation
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.VocabEntry

class VocabCaptureTest {
    // Word lookups

    @Test
    fun recordsTheTappedPositionAsTheOccurrenceIdentity() {
        val event = assertNotNull(buildLookupEvent(input(wordTarget())))
        assertEquals(LookupKind.WORD, event.kind)
        assertEquals(4, event.spanStart)
        assertEquals(4, event.spanEnd)
        assertEquals("a1", event.articleId)
        assertEquals("The Economist", event.articleTitle)
    }

    @Test
    fun keysOnTheTokenLemmaSoAnInflectionFoldsOntoTheBaseEntry() {
        val inflected =
            CaptureTarget.Word(tokenIndex = 3, surface = "remarkably", translation = "удивительно")
        val event = assertNotNull(buildLookupEvent(input(inflected)))
        assertEquals("word:ru:remarkable", event.entryKey)
        assertEquals("remarkable", event.lemma)
        // The exact article text is preserved separately.
        assertEquals("remarkably", event.surface)
    }

    @Test
    fun fallsBackToTheLowercasedTextWhenTheTokenCarriesNoLemma() {
        assertEquals("word:ru:resilient", buildLookupEvent(input(wordTarget()))?.entryKey)
    }

    @Test
    fun bakesTheTargetLanguageIntoTheKey() {
        val event = buildLookupEvent(input(wordTarget(), targetLang = "de"))
        assertEquals("word:de:resilient", event?.entryKey)
    }

    @Test
    fun carriesTheCefrLevelButNoPhraseType() {
        val event = assertNotNull(buildLookupEvent(input(wordTarget())))
        assertEquals("B2", event.cefrLevel)
        assertNull(event.phraseType)
    }

    // Phrase lookups

    @Test
    fun keysAPhraseOnTheJoinedLemmasOfTheRange() {
        val event = assertNotNull(buildLookupEvent(input(phraseTarget())))
        assertEquals("phrase:ru:prove remarkable", event.entryKey)
        assertEquals(LookupKind.PHRASE, event.kind)
        assertEquals(2, event.spanStart)
        assertEquals(3, event.spanEnd)
    }

    @Test
    fun carriesThePhraseTypeButNoCefrLevel() {
        val event = assertNotNull(buildLookupEvent(input(phraseTarget())))
        assertEquals("idiom", event.phraseType)
        assertNull(event.cefrLevel)
    }

    @Test
    fun recordsTheVerbatimPhraseTextAsTheSurfaceForm() {
        assertEquals("proved remarkably", buildLookupEvent(input(phraseTarget()))?.surface)
    }

    // Edge cases

    @Test
    fun returnsNullForAnOutOfRangeTokenIndex() {
        assertNull(buildLookupEvent(input(CaptureTarget.Word(99, "resilient", "устойчивый"))))
    }

    @Test
    fun returnsNullWhenTheBaseNormalizesToNothing() {
        val punctuationOnly = listOf(Token(index = 0, text = "-", start = 0, end = 1))
        val content = CaptureTarget.Word(tokenIndex = 0, surface = "-", translation = "")
        assertNull(buildLookupEvent(input(content, tokens = punctuationOnly, originalText = "-")))
    }

    @Test
    fun stampsOccurredAtFromTheSuppliedClock() {
        val whenCaptured = Instant.parse("2026-06-10T12:00:00Z")
        assertEquals(
            "2026-06-10T12:00:00.000Z",
            buildLookupEvent(input(wordTarget()), now = whenCaptured)?.occurredAt
        )
    }

    // Context

    @Test
    fun returnsTheCoveringSentence() {
        assertEquals(
            "The market proved remarkably resilient",
            contextFor(4, tokens, ORIGINAL_TEXT, enrichment)
        )
    }

    @Test
    fun picksTheSentenceThatActuallyCoversTheToken() {
        assertEquals("Everyone noticed", contextFor(6, tokens, ORIGINAL_TEXT, enrichment))
    }

    @Test
    fun returnsAnEmptyContextWhenNoSentenceCoversTheToken() {
        assertEquals("", contextFor(4, tokens, ORIGINAL_TEXT, Enrichment()))
    }

    @Test
    fun leavesShortTextUntouched() {
        assertEquals("short", truncateOnWordBoundary("short", MAX_CONTEXT_LEN))
    }

    @Test
    fun cutsOnAWordBoundaryAndMarksTheElision() {
        val truncated = truncateOnWordBoundary("alpha beta gamma delta", 14)
        assertEquals("alpha beta\u2026", truncated)
        assertTrue(truncated.length <= 15)
    }

    @Test
    fun hardCutsASingleVeryLongWordRatherThanTruncatingToNothing() {
        assertEquals("a".repeat(10) + "\u2026", truncateOnWordBoundary("a".repeat(50), 10))
    }

    @Test
    fun respectsTheMaximumContextLength() {
        val long = "word ".repeat(200).trim()
        val longTokens = listOf(Token(index = 0, text = "word", start = 0, end = long.length))
        val longEnrichment = Enrichment(sentences = listOf(SentenceTranslation(0, 0, "")))
        val context = contextFor(0, longTokens, long, longEnrichment)
        assertTrue(context.length <= MAX_CONTEXT_LEN + 1)
        assertTrue(context.endsWith("\u2026"))
    }

    // Session deduplication

    @Test
    fun queuesTheEventAndSeedsALocalAggregateRow() {
        val event = assertNotNull(buildLookupEvent(input(wordTarget())))
        val row = mergeLookupEntry(null, event)

        // The local row mirrors server state, so a new entry starts at 0: the
        // pending outbox row supplies the +1 the UI displays.
        assertEquals(0, row.count)
        assertEquals("", row.updatedAt)
        assertEquals("устойчивый", row.latestTranslation)
        assertEquals(listOf("resilient"), row.surfaceForms)
        assertEquals("a1", row.latestArticleId)
    }

    @Test
    fun doesNotQueueASecondRowForTheSamePosition() {
        val session = CaptureSession()
        val event = assertNotNull(buildLookupEvent(input(wordTarget())))

        assertTrue(session.tryClaim(event))
        assertFalse(session.tryClaim(event))
    }

    @Test
    fun treatsTheSameLemmaAtADifferentPositionAsANewOccurrence() {
        val session = CaptureSession()
        val first = assertNotNull(buildLookupEvent(input(wordTarget())))
        val other =
            assertNotNull(
                buildLookupEvent(input(CaptureTarget.Word(tokenIndex = 1, surface = "market", translation = "")))
            )

        assertTrue(session.tryClaim(first))
        assertTrue(session.tryClaim(other))
    }

    @Test
    fun clearsTheDeduplicationSetBetweenArticles() {
        val session = CaptureSession()
        val event = assertNotNull(buildLookupEvent(input(wordTarget())))

        assertTrue(session.tryClaim(event))
        session.reset()
        assertTrue(session.tryClaim(event))
    }

    @Test
    fun releasesAClaimWhenACaptureFailsSoALaterTapCanRetry() {
        val session = CaptureSession()
        val event = assertNotNull(buildLookupEvent(input(wordTarget())))

        assertTrue(session.tryClaim(event))
        session.release(event)
        assertTrue(session.tryClaim(event))
    }

    @Test
    fun refreshesOnlyTheLatestFacetsOfAnExistingRow() {
        val existing =
            VocabEntry(
                entryKey = "word:ru:resilient",
                kind = LookupKind.WORD,
                lemma = "resilient",
                targetLang = "ru",
                surfaceForms = listOf("resilient"),
                count = 7,
                firstSeen = "f",
                lastSeen = "l",
                latestTranslation = "старый перевод",
                latestContext = "",
                latestArticleId = "old",
                latestArticleTitle = "Old",
                updatedAt = "srv"
            )
        val event = assertNotNull(buildLookupEvent(input(wordTarget())))
        val row = mergeLookupEntry(existing, event)

        assertEquals(7, row.count)
        assertEquals("srv", row.updatedAt)
        assertEquals("устойчивый", row.latestTranslation)
        assertEquals("The Economist", row.latestArticleTitle)
    }

    @Test
    fun clearsATombstoneWhenTheEntryIsCapturedAgain() {
        val existing =
            VocabEntry(
                entryKey = "word:ru:resilient",
                kind = LookupKind.WORD,
                lemma = "resilient",
                targetLang = "ru",
                surfaceForms = listOf("resilient"),
                count = 3,
                firstSeen = "f",
                lastSeen = "l",
                latestTranslation = "устойчивый",
                latestContext = "",
                latestArticleId = "a1",
                latestArticleTitle = "The Economist",
                deletedAt = "2026-06-11T00:00:00Z",
                updatedAt = "srv"
            )
        val event = assertNotNull(buildLookupEvent(input(wordTarget())))
        assertNull(mergeLookupEntry(existing, event).deletedAt)
    }

    // Manual saving

    @Test
    fun keysAManuallySavedWordOnItsLemmaAndLeavesTheTranslationEmpty() {
        val event = assertNotNull(buildManualEvent(manualInput(startIndex = 3, endIndex = 3)))

        assertEquals("word:ru:remarkable", event.entryKey)
        assertEquals("remarkably", event.surface)
        assertEquals("remarkable", event.lemma)
        // Nothing annotated this word, so the outbox fetches a translation.
        assertEquals("", event.translation)
        assertEquals(LookupSource.MANUAL, event.source)
    }

    @Test
    fun keysAManuallySavedPhraseOnTheJoinedLemmasOfTheRange() {
        val event = assertNotNull(buildManualEvent(manualInput(kind = LookupKind.PHRASE, startIndex = 2, endIndex = 3)))

        assertEquals("phrase:ru:prove remarkable", event.entryKey)
        assertEquals("proved remarkably", event.surface)
        assertEquals(2, event.spanStart)
        assertEquals(3, event.spanEnd)
    }

    @Test
    fun carriesTheCoveringSentenceAsContextForTheTranslationCall() {
        assertEquals("The market proved remarkably resilient", buildManualEvent(manualInput())?.context)
    }

    @Test
    fun reusesAnExistingEnrichmentTranslationInsteadOfAskingAgain() {
        val annotated =
            enrichment.copy(
                difficultWords =
                listOf(
                    DifficultWord(
                        tokenIndex = 4,
                        lemma = "resilient",
                        translation = "устойчивый",
                        cefrLevel = "B2"
                    )
                )
            )
        val event = assertNotNull(buildManualEvent(manualInput(enrichment = annotated)))

        assertEquals("устойчивый", event.translation)
        assertEquals("B2", event.cefrLevel)
    }

    @Test
    fun reusesAnEnrichmentPhraseTranslationForTheExactSameRange() {
        val annotated =
            enrichment.copy(
                phrases =
                listOf(
                    Phrase(
                        startIndex = 2,
                        endIndex = 3,
                        type = "idiom",
                        text = "proved remarkably",
                        translation = "оказался удивительно"
                    )
                )
            )
        val event =
            assertNotNull(
                buildManualEvent(
                    manualInput(kind = LookupKind.PHRASE, startIndex = 2, endIndex = 3, enrichment = annotated)
                )
            )

        assertEquals("оказался удивительно", event.translation)
        assertEquals("idiom", event.phraseType)
    }

    @Test
    fun returnsNullForAnUnkeyableSpan() {
        assertNull(buildManualEvent(manualInput(startIndex = 99, endIndex = 99)))
        assertNull(buildManualEvent(manualInput(kind = LookupKind.PHRASE, startIndex = 3, endIndex = 2)))
        assertNull(buildManualEvent(manualInput(kind = LookupKind.PHRASE, startIndex = 2, endIndex = 99)))
    }

    @Test
    fun anUntranslatedSaveIsResolvedByTheOutboxAfterQueueing() {
        val event = assertNotNull(buildManualEvent(manualInput()))
        assertTrue(event.translation.isEmpty())

        // The word joins the vocabulary immediately, so the overlay lights up
        // its other occurrences before any network round trip.
        assertNotNull(mergeLookupEntry(null, event))
    }

    @Test
    fun anAlreadyTranslatedSaveNeedsNoTranslationCall() {
        val annotated =
            enrichment.copy(
                difficultWords =
                listOf(
                    DifficultWord(
                        tokenIndex = 4,
                        lemma = "resilient",
                        translation = "устойчивый",
                        cefrLevel = "B2"
                    )
                )
            )
        assertEquals("устойчивый", buildManualEvent(manualInput(enrichment = annotated))?.translation)
    }

    @Test
    fun doesNotBlankAnExistingTranslationWhenTheSameLemmaIsSavedAgain() {
        val existing =
            VocabEntry(
                entryKey = "word:ru:resilient",
                kind = LookupKind.WORD,
                lemma = "resilient",
                targetLang = "ru",
                surfaceForms = listOf("resilient"),
                count = 3,
                firstSeen = "2026-01-01T00:00:00Z",
                lastSeen = "2026-01-02T00:00:00Z",
                latestTranslation = "устойчивый",
                latestContext = "old context",
                latestArticleId = "a0",
                latestArticleTitle = "Old",
                updatedAt = "2026-01-02T00:00:00Z"
            )
        val event = assertNotNull(buildManualEvent(manualInput()))
        assertEquals("устойчивый", mergeLookupEntry(existing, event).latestTranslation)
    }

    // Arriving translations

    @Test
    fun writesAnArrivingTranslationOntoTheLocalEntry() {
        val pending =
            VocabEntry(
                entryKey = "word:ru:resilient",
                kind = LookupKind.WORD,
                lemma = "resilient",
                targetLang = "ru",
                surfaceForms = listOf("resilient"),
                count = 0,
                firstSeen = "",
                lastSeen = "",
                latestTranslation = "",
                latestContext = "",
                latestArticleId = "a1",
                latestArticleTitle = "The Economist",
                updatedAt = ""
            )
        val event =
            assertNotNull(
                buildLookupEvent(
                    input(wordTarget(translation = "устойчивый", cefrLevel = "B2"))
                )
            )

        val row = applyTranslationToEntry(pending, event)
        assertEquals("устойчивый", row.latestTranslation)
        assertEquals("B2", row.latestCefrLevel)
        // A translation update never touches the server-owned count.
        assertEquals(0, row.count)
    }

    @Test
    fun keepsTheStoredLevelsWhenTheEventCarriesNone() {
        val existing =
            VocabEntry(
                entryKey = "word:ru:resilient",
                kind = LookupKind.WORD,
                lemma = "resilient",
                targetLang = "ru",
                surfaceForms = listOf("resilient"),
                count = 2,
                firstSeen = "",
                lastSeen = "",
                latestTranslation = "",
                latestCefrLevel = "C1",
                latestPhraseType = "term",
                latestContext = "",
                latestArticleId = "a1",
                latestArticleTitle = "The Economist",
                updatedAt = ""
            )
        val event = assertNotNull(buildLookupEvent(input(wordTarget(cefrLevel = null))))
        val row = applyTranslationToEntry(existing, event)

        assertEquals("C1", row.latestCefrLevel)
        assertEquals("term", row.latestPhraseType)
    }

    // Pending copy

    @Test
    fun labelsAPendingTranslationByConnectivity() {
        assertEquals("Translating\u2026", pendingTranslationLabel(online = true))
        assertEquals("Offline \u2014 will translate when you reconnect", pendingTranslationLabel(online = false))
        assertEquals("Translating\u2026", pendingTranslationShortLabel(online = true))
        assertEquals("Waiting for connection", pendingTranslationShortLabel(online = false))
    }

    @Test
    fun announcesASavedTermAndItsTranslationState() {
        assertEquals("Saved \u201Cresilient\u201D.", savedTermMessage("resilient", translated = true, online = true))
        assertEquals(
            "Saved \u201Cresilient\u201D \u2014 translating\u2026",
            savedTermMessage("resilient", translated = false, online = true)
        )
        assertEquals(
            "Saved \u201Cresilient\u201D \u2014 will translate when you're back online.",
            savedTermMessage("resilient", translated = false, online = false)
        )
    }

    private fun wordTarget(translation: String = "устойчивый", cefrLevel: String? = "B2") =
        CaptureTarget.Word(tokenIndex = 4, surface = "resilient", translation = translation, cefrLevel = cefrLevel)

    private fun phraseTarget() = CaptureTarget.Phrase(
        startIndex = 2,
        endIndex = 3,
        surface = "proved remarkably",
        translation = "оказался удивительно",
        phraseType = "idiom"
    )

    private fun input(
        target: CaptureTarget,
        tokens: List<Token> = VocabCaptureTest.tokens,
        originalText: String = ORIGINAL_TEXT,
        targetLang: String = "ru"
    ) = CaptureInput(
        articleId = "a1",
        articleTitle = "The Economist",
        target = target,
        tokens = tokens,
        originalText = originalText,
        enrichment = enrichment,
        targetLang = targetLang
    )

    private fun manualInput(
        kind: String = LookupKind.WORD,
        startIndex: Int = 4,
        endIndex: Int = 4,
        enrichment: Enrichment = VocabCaptureTest.enrichment
    ) = ManualSaveInput(
        articleId = "a1",
        articleTitle = "The Economist",
        kind = kind,
        startIndex = startIndex,
        endIndex = endIndex,
        tokens = tokens,
        originalText = ORIGINAL_TEXT,
        enrichment = enrichment,
        targetLang = "ru"
    )

    private companion object {
        const val ORIGINAL_TEXT = "The market proved remarkably resilient. Everyone noticed."

        val tokens: List<Token> =
            listOf(
                Token(index = 0, text = "The", start = 0, end = 3),
                Token(index = 1, text = "market", start = 4, end = 10),
                Token(index = 2, text = "proved", start = 11, end = 17, lemma = "prove"),
                Token(index = 3, text = "remarkably", start = 18, end = 28, lemma = "remarkable"),
                Token(index = 4, text = "resilient", start = 29, end = 38),
                Token(index = 5, text = "Everyone", start = 40, end = 48),
                Token(index = 6, text = "noticed", start = 49, end = 56, lemma = "notice")
            )

        val enrichment: Enrichment =
            Enrichment(
                sentences =
                listOf(
                    SentenceTranslation(startIndex = 0, endIndex = 4, translation = "Рынок оказался устойчивым."),
                    SentenceTranslation(startIndex = 5, endIndex = 6, translation = "Все заметили.")
                )
            )
    }
}

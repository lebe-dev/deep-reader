package ru.tinyops.deepreader.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.core.model.DifficultWord
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.GlossaryEntry
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.Phrase
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.SentenceTranslation
import ru.tinyops.deepreader.core.model.ThreadCollapse
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.VocabEntry

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeepReaderDatabaseTest {
    private lateinit var database: DeepReaderDatabase

    private val metaDao get() = database.articleMetaDao()
    private val payloadDao get() = database.articlePayloadDao()
    private val progressDao get() = database.progressDao()
    private val collapseDao get() = database.threadCollapseDao()
    private val vocabDao get() = database.vocabDao()
    private val outboxDao get() = database.outboxDao()
    private val syncStateDao get() = database.syncStateDao()
    private val localStoreDao get() = database.localStoreDao()
    private val localProviderDao get() = database.localProviderDao()
    private val markdownUsageDao get() = database.markdownUsageDao()
    private val pendingTranslationDao get() = database.pendingTranslationDao()
    private val dedupeDao get() = database.localLookupDedupeDao()

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            DeepReaderDatabase::class.java
        )
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun articleMetaUpsertIsIdempotent() = runBlocking {
        val meta = meta("a1")
        metaDao.upsert(meta)
        metaDao.upsert(meta.copy(title = "Updated title"))

        assertEquals(1, metaDao.count())
        assertEquals("Updated title", metaDao.getById("a1")?.title)
    }

    @Test
    fun articleMetaUpsertAllToleratesRepeatedRows() = runBlocking {
        val rows = listOf(meta("a1"), meta("a2"))
        metaDao.upsertAll(rows)
        metaDao.upsertAll(rows)

        assertEquals(2, metaDao.count())
    }

    @Test
    fun payloadUpsertIsIdempotentAndRoundTripsJson() = runBlocking {
        val payload = payload("a1")
        payloadDao.upsert(payload)
        payloadDao.upsert(payload)

        assertEquals(1, payloadDao.count())
        val stored = payloadDao.getById("a1")
        assertEquals(payload.tokens, stored?.tokens)
        assertEquals(payload.enrichment, stored?.enrichment)
        assertEquals(TIMESTAMP, stored?.syncedUpdatedAt)
    }

    @Test
    fun progressUpsertIfNewerKeepsTheNewestRow() = runBlocking {
        progressDao.upsert(progress("a1", position = 10, updatedAt = "2026-01-02T00:00:00Z"))
        progressDao.upsert(progress("a1", position = 10, updatedAt = "2026-01-02T00:00:00Z"))
        assertEquals(1, progressDao.getAll().size)

        progressDao.upsertIfNewer(progress("a1", position = 5, updatedAt = "2026-01-01T00:00:00Z"))
        assertEquals(10, progressDao.getById("a1")?.position)

        // An equal instant keeps the stored row: LWW ties resolve locally.
        progressDao.upsertIfNewer(progress("a1", position = 12, updatedAt = "2026-01-02T00:00:00Z"))
        assertEquals(10, progressDao.getById("a1")?.position)

        progressDao.upsertIfNewer(progress("a1", position = 12, updatedAt = "2026-01-02T00:00:01Z"))
        assertEquals(12, progressDao.getById("a1")?.position)
        assertEquals(1, progressDao.getAll().size)
    }

    @Test
    fun progressComparisonUsesParsedInstants() = runBlocking {
        progressDao.upsertIfNewer(progress("a1", position = 1, updatedAt = "2026-01-02T00:00:00.123456789Z"))
        progressDao.upsertIfNewer(progress("a1", position = 2, updatedAt = "2026-01-02T00:00:00.123Z"))

        assertEquals(1, progressDao.getById("a1")?.position)
    }

    @Test
    fun collapseUpsertIfNewerReplaysTheWholeSet() = runBlocking {
        collapseDao.upsertIfNewer(collapse("a1", listOf(1, 2), "2026-01-02T00:00:00Z"))
        collapseDao.upsertIfNewer(collapse("a1", listOf(1), "2026-01-01T00:00:00Z"))
        assertEquals(listOf(1, 2), collapseDao.getById("a1")?.collapsed)

        collapseDao.upsertIfNewer(collapse("a1", listOf(1, 2, 3), "2026-01-03T00:00:00Z"))
        assertEquals(listOf(1, 2, 3), collapseDao.getById("a1")?.collapsed)
    }

    @Test
    fun vocabUpsertIsIdempotentAndTombstonesDeleteRows() = runBlocking {
        val entry = vocab("hello")
        vocabDao.upsertAll(listOf(entry))
        vocabDao.upsertAll(listOf(entry))
        assertEquals(1, vocabDao.count())
        assertEquals(listOf("hello", "hellos"), vocabDao.getByKey("hello")?.surfaceForms)

        vocabDao.deleteByKeys(listOf("hello"))
        assertEquals(0, vocabDao.count())
    }

    @Test
    fun outboxReturnsEntriesInInsertionOrder() = runBlocking {
        outboxDao.insert(entry(OutboxKind.ADD_ARTICLE, OutboxPayload.AddArticle("https://example.com")))
        outboxDao.insert(entry(OutboxKind.RETRY, OutboxPayload.Retry("a1")))
        outboxDao.insert(entry(OutboxKind.PIN, OutboxPayload.Pin("a1", pinned = true)))

        val stored = outboxDao.getAll()
        assertEquals(
            listOf(OutboxKind.ADD_ARTICLE, OutboxKind.RETRY, OutboxKind.PIN),
            stored.map { it.kind }
        )
        assertTrue(stored[0].id < stored[1].id && stored[1].id < stored[2].id)
    }

    @Test
    fun outboxBatchesLookupsAheadOfOtherKinds() = runBlocking {
        repeat(3) { outboxDao.insert(entry(OutboxKind.LOOKUP, OutboxPayload.Lookup(lookupEvent("hello")))) }
        outboxDao.insert(entry(OutboxKind.PROGRESS, progressState("a1", position = 1)))

        val batch = outboxDao.getByKindLimited(OutboxKind.LOOKUP, 2)
        assertEquals(2, batch.size)
        assertEquals(4, outboxDao.count())

        outboxDao.deleteByIds(batch.map { it.id })
        assertEquals(2, outboxDao.count())
    }

    @Test
    fun deletingAnArticleCascadesToItsDependentRows() = runBlocking {
        metaDao.upsert(meta("a1"))
        metaDao.upsert(meta("a2"))
        payloadDao.upsert(payload("a1"))
        payloadDao.upsert(payload("a2"))
        progressDao.upsert(progress("a1", 3, TIMESTAMP))
        progressDao.upsert(progress("a2", 3, TIMESTAMP))
        collapseDao.upsert(collapse("a1", listOf(1), TIMESTAMP))
        collapseDao.upsert(collapse("a2", listOf(1), TIMESTAMP))

        localStoreDao.deleteCascade(listOf("a1"))

        assertNull(metaDao.getById("a1"))
        assertNull(payloadDao.getById("a1"))
        assertNull(progressDao.getById("a1"))
        assertNull(collapseDao.getById("a1"))
        assertEquals(1, metaDao.count())
        assertEquals(1, payloadDao.count())
    }

    @Test
    fun deleteMissingArticlesRemovesServerDeletedRows() = runBlocking {
        listOf("a1", "a2", "a3").forEach { id ->
            metaDao.upsert(meta(id))
            payloadDao.upsert(payload(id))
            progressDao.upsert(progress(id, 1, TIMESTAMP))
        }

        localStoreDao.deleteMissingArticles(listOf("a2"))

        assertEquals(listOf("a2"), metaDao.getAll().map { it.id })
        assertEquals(1, payloadDao.count())
        assertEquals(1, progressDao.getAll().size)
    }

    @Test
    fun clearCachedPayloadsKeepsMetadataAndQueuedWrites() = runBlocking {
        metaDao.upsert(meta("a1"))
        payloadDao.upsert(payload("a1"))
        progressDao.upsert(progress("a1", 4, TIMESTAMP))
        outboxDao.insert(entry(OutboxKind.RETRY, OutboxPayload.Retry("a1")))
        syncStateDao.upsert(SyncStateEntity(cursor = TIMESTAMP, lastSyncedAt = TIMESTAMP))

        localStoreDao.clearCachedPayloads()

        assertEquals(0, payloadDao.count())
        assertEquals(1, metaDao.count())
        assertEquals(1, progressDao.getAll().size)
        assertEquals(1, outboxDao.count())
        assertEquals(TIMESTAMP, syncStateDao.get()?.cursor)
    }

    @Test
    fun cacheStatsCountsEveryCachedTable() = runBlocking {
        metaDao.upsert(meta("a1"))
        payloadDao.upsert(payload("a1"))
        vocabDao.upsert(vocab("hello"))
        outboxDao.insert(entry(OutboxKind.RETRY, OutboxPayload.Retry("a1")))

        val stats = localStoreDao.cacheStats()

        assertEquals(1, stats.articles)
        assertEquals(1, stats.payloads)
        assertEquals(1, stats.outboxEntries)
        assertEquals(1, stats.vocabEntries)
    }

    @Test
    fun stalePayloadIdsTracksVersionAndSyncedTimestamp() = runBlocking {
        metaDao.upsert(meta("missing", enrichedAt = TIMESTAMP, enrichmentVersion = 3))
        assertEquals(listOf("missing"), payloadDao.stalePayloadIds())

        payloadDao.upsert(payload("missing", enrichmentVersion = 3, syncedUpdatedAt = TIMESTAMP))
        assertTrue(payloadDao.stalePayloadIds().isEmpty())

        // A newer enrichment version invalidates the cached body.
        metaDao.upsert(meta("missing", enrichedAt = TIMESTAMP, enrichmentVersion = 4))
        assertEquals(listOf("missing"), payloadDao.stalePayloadIds())

        // A same-version re-enrich bumps the article timestamp only.
        metaDao.upsert(meta("missing", enrichedAt = "2026-02-01T00:00:00Z", enrichmentVersion = 4))
        assertEquals(listOf("missing"), payloadDao.stalePayloadIds())

        // Articles still processing are never prefetched.
        metaDao.upsert(meta("queued", status = "queued", enrichedAt = null))
        assertEquals(1, payloadDao.stalePayloadIds().size)
    }

    @Test
    fun pinningAnArticleUpdatesItInPlace() = runBlocking {
        metaDao.upsert(meta("a1"))

        metaDao.setPinned("a1", pinned = true)

        assertEquals(true, metaDao.getById("a1")?.pinned)
        assertEquals(1, metaDao.count())
    }

    @Test
    fun clearingEveryTableSupportsAServerSwitch() = runBlocking {
        metaDao.upsert(meta("a1"))
        payloadDao.upsert(payload("a1"))
        progressDao.upsert(progress("a1", 4, TIMESTAMP))
        collapseDao.upsert(collapse("a1", listOf(1), TIMESTAMP))
        vocabDao.upsert(vocab("hello"))
        outboxDao.insert(entry(OutboxKind.RETRY, OutboxPayload.Retry("a1")))
        syncStateDao.upsert(SyncStateEntity(cursor = TIMESTAMP, lastSyncedAt = TIMESTAMP))

        database.clearAllTables()

        assertEquals(0, metaDao.count())
        assertEquals(0, payloadDao.count())
        assertEquals(0, progressDao.getAll().size)
        assertEquals(0, collapseDao.getAll().size)
        assertEquals(0, vocabDao.count())
        assertEquals(0, outboxDao.count())
        assertNull(syncStateDao.get())
    }

    @Test
    fun syncStateCursorCanBeWrittenAndCleared() = runBlocking {
        syncStateDao.upsert(SyncStateEntity(cursor = TIMESTAMP))

        assertEquals(TIMESTAMP, syncStateDao.get()?.cursor)
        assertNull(syncStateDao.get()?.lastSyncedAt)

        syncStateDao.setLastSyncedAt("2026-01-03T00:00:00Z")
        assertEquals("2026-01-03T00:00:00Z", syncStateDao.get()?.lastSyncedAt)

        syncStateDao.clearCursor()
        assertNull(syncStateDao.get()?.cursor)
        assertEquals(SyncStateEntity.SINGLETON_ID, syncStateDao.get()?.id)
    }

    @Test
    fun observingArticlesEmitsAfterUpsert() = runBlocking {
        metaDao.observeAll().test {
            assertTrue(awaitItem().isEmpty())

            metaDao.upsert(meta("a1"))
            assertEquals(listOf("a1"), awaitItem().map { it.id })

            metaDao.clear()
            assertTrue(awaitItem().isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun readingProgressFlowEmitsUpdates() = runBlocking {
        progressDao.observeById("a1").test {
            assertNull(awaitItem())

            progressDao.upsert(progress("a1", 7, TIMESTAMP))
            assertEquals(7, awaitItem()?.position)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun outboxCountFlowTracksQueuedWrites() = runBlocking {
        outboxDao.observeCount().test {
            assertEquals(0, awaitItem())

            val id = outboxDao.insert(entry(OutboxKind.RETRY, OutboxPayload.Retry("a1")))
            assertEquals(1, awaitItem())

            outboxDao.deleteById(id)
            assertEquals(0, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun localProvidersKeepASingleActiveRow() = runBlocking {
        localProviderDao.upsert(provider("p1"))
        localProviderDao.upsert(provider("p2"))

        localProviderDao.setActive("p1")
        assertEquals("p1", localProviderDao.getActive()?.id)

        localProviderDao.setActive("p2")
        assertEquals("p2", localProviderDao.getActive()?.id)
        assertEquals(2, localProviderDao.count())

        localProviderDao.upsert(provider("p1").copy(model = "next"))
        assertEquals("next", localProviderDao.getById("p1")?.model)
        assertEquals(2, localProviderDao.count())

        localProviderDao.deleteById("p2")
        assertNull(localProviderDao.getActive())
    }

    @Test
    fun markdownUsageReservesAgainstTheDailyLimitAndRefunds() = runBlocking {
        assertTrue(markdownUsageDao.reserve(DAY, limit = 2))
        assertTrue(markdownUsageDao.reserve(DAY, limit = 2))
        assertEquals(false, markdownUsageDao.reserve(DAY, limit = 2))
        assertEquals(2, markdownUsageDao.get(DAY)?.unitsUsed)

        assertEquals(1, markdownUsageDao.refund(DAY))
        assertEquals(1, markdownUsageDao.get(DAY)?.unitsUsed)
        assertTrue(markdownUsageDao.reserve(DAY, limit = 2))

        // Nothing is refunded below zero.
        markdownUsageDao.refund(DAY)
        markdownUsageDao.refund(DAY)
        assertEquals(0, markdownUsageDao.refund(DAY))
        assertEquals(0, markdownUsageDao.get(DAY)?.unitsUsed)
    }

    @Test
    fun pendingTranslationsDeduplicateByEntryKey() = runBlocking {
        val entry = pendingTranslation("hello")
        assertTrue(pendingTranslationDao.insert(entry) > 0)
        assertEquals(-1L, pendingTranslationDao.insert(entry))
        assertEquals(1, pendingTranslationDao.count())

        pendingTranslationDao.incrementAttempts(pendingTranslationDao.getByEntryKey("hello")!!.id)
        assertEquals(1, pendingTranslationDao.getByEntryKey("hello")?.attempts)
        assertEquals(listOf("hello"), pendingTranslationDao.nextBatch(limit = 10).map { it.entryKey })

        pendingTranslationDao.deleteByEntryKey("hello")
        assertEquals(0, pendingTranslationDao.count())
    }

    @Test
    fun localLookupDedupeIgnoresRepeatedSpans() = runBlocking {
        val lookup = LocalLookupDedupeEntity(articleId = "a1", kind = "word", spanStart = 6)
        assertTrue(dedupeDao.insert(lookup) >= 0)
        assertEquals(-1L, dedupeDao.insert(lookup))
        assertTrue(dedupeDao.contains("a1", "word", 6))
        assertEquals(false, dedupeDao.contains("a1", "word", 7))

        assertTrue(dedupeDao.insert(lookup.copy(spanStart = 7)) >= 0)
        dedupeDao.deleteByArticle("a1")
        assertEquals(false, dedupeDao.contains("a1", "word", 6))
    }

    @Test
    fun rawResponseAndLocalColumnsRoundTrip() = runBlocking {
        metaDao.upsert(meta("a1"))

        metaDao.updateRawResponse("a1", error = "provider failed", rawResponse = "{\"error\":\"boom\"}")

        val stored = metaDao.getById("a1")
        assertEquals("provider failed", stored?.error)
        assertEquals("{\"error\":\"boom\"}", stored?.rawResponse)
    }

    @Test
    fun urlHashLookupFindsTheDeduplicatedArticle() = runBlocking {
        metaDao.upsert(meta("a1").copy(urlHash = "hash-1", updatedAt = TIMESTAMP))

        assertEquals("a1", metaDao.getByUrlHash("hash-1")?.id)
        assertNull(metaDao.getByUrlHash("hash-2"))
    }

    @Test
    fun pendingWorkListsOnlyUnfinishedStatuses() = runBlocking {
        metaDao.upsert(meta("done", status = "enriched"))
        metaDao.upsert(meta("queued", status = "queued", enrichedAt = null))
        metaDao.upsert(meta("failed", status = "enrich_failed", enrichedAt = null))

        assertEquals(listOf("queued"), metaDao.getPendingWork().map { it.id })
    }

    private fun provider(id: String): LocalProviderEntity = LocalProviderEntity(
        id = id,
        name = "Provider $id",
        baseUrl = "http://127.0.0.1:11434/v1",
        model = "model",
        createdAt = TIMESTAMP,
        updatedAt = TIMESTAMP
    )

    private fun pendingTranslation(entryKey: String): PendingTranslationEntity = PendingTranslationEntity(
        entryKey = entryKey,
        kind = "word",
        surface = entryKey,
        lemma = entryKey,
        context = "Hello world.",
        createdAt = TIMESTAMP
    )

    private fun entry(kind: OutboxKind, payload: OutboxPayload): OutboxEntity = OutboxEntity(
        kind = kind,
        payloadJson = OutboxPayloads.encode(payload),
        createdAt = TIMESTAMP
    )

    private fun meta(
        id: String,
        status: String = "enriched",
        enrichedAt: String? = TIMESTAMP,
        enrichmentVersion: Int = 1
    ): ArticleMetaEntity = ArticleMetaEntity(
        id = id,
        sourceUrl = "https://example.com/$id",
        title = "Title $id",
        author = "Author",
        sourceDomain = "example.com",
        sourceType = "article",
        status = status,
        pinned = false,
        createdAt = TIMESTAMP,
        enrichedAt = enrichedAt,
        enrichmentVersion = enrichmentVersion,
        tokenCount = 42,
        enrichmentCoverage = 0.5,
        summary = "Summary",
        llmModel = "model",
        progressStage = "",
        error = "",
        publicUrl = ""
    )

    private fun payload(
        id: String,
        enrichmentVersion: Int = 1,
        syncedUpdatedAt: String = TIMESTAMP
    ): ArticlePayloadEntity = ArticlePayloadEntity(
        id = id,
        status = "enriched",
        title = "Title $id",
        author = "Author",
        lang = "en",
        originalText = "Hello world.",
        contentFormat = "plain",
        sourceType = "article",
        summary = "Summary",
        tokens = listOf(Token(index = 0, text = "Hello", start = 0, end = 5), Token(1, "world", 6, 11)),
        enrichment = Enrichment(
            difficultWords = listOf(DifficultWord(0, "hello", "привет", "A2", "glossary")),
            phrases = listOf(Phrase(0, 1, "term", "hello world", "привет мир")),
            sentences = listOf(SentenceTranslation(0, 1, "Привет мир.")),
            glossary = listOf(GlossaryEntry("hello", "a greeting"))
        ),
        enrichmentVersion = enrichmentVersion,
        enrichmentCoverage = 0.5,
        llmModel = "model",
        progressStage = "",
        syncedUpdatedAt = syncedUpdatedAt
    )

    private fun progress(articleId: String, position: Int, updatedAt: String): ProgressEntity = Progress(
        articleId = articleId,
        position = position,
        isRead = false,
        updatedAt = updatedAt
    ).toEntity()

    private fun progressState(articleId: String, position: Int): OutboxPayload.ProgressState =
        OutboxPayload.ProgressState(
            articleId = articleId,
            position = position,
            isRead = false,
            updatedAt = TIMESTAMP
        )

    private fun collapse(articleId: String, collapsed: List<Int>, updatedAt: String): ThreadCollapseEntity =
        ThreadCollapse(articleId = articleId, collapsed = collapsed, updatedAt = updatedAt).toEntity()

    private fun vocab(entryKey: String): VocabEntryEntity = VocabEntry(
        entryKey = entryKey,
        kind = "word",
        lemma = entryKey,
        targetLang = "ru",
        surfaceForms = listOf(entryKey, "${entryKey}s"),
        count = 2,
        firstSeen = TIMESTAMP,
        lastSeen = TIMESTAMP,
        latestTranslation = "перевод",
        latestCefrLevel = "A2",
        latestPhraseType = null,
        latestContext = "Hello world.",
        latestArticleId = "a1",
        latestArticleTitle = "Title a1",
        latestSource = "tap",
        updatedAt = TIMESTAMP
    ).toEntity()

    private fun lookupEvent(surface: String): LookupEvent = LookupEvent(
        id = "event-$surface",
        entryKey = surface,
        kind = "word",
        articleId = "a1",
        articleTitle = "Title a1",
        spanStart = 0,
        spanEnd = 5,
        surface = surface,
        lemma = surface,
        translation = "перевод",
        context = "Hello world.",
        source = "tap",
        occurredAt = TIMESTAMP
    )

    private companion object {
        const val TIMESTAMP = "2026-01-02T00:00:00Z"
        const val DAY = "2026-01-02"
    }
}

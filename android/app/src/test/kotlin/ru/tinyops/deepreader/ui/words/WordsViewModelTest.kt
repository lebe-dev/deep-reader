package ru.tinyops.deepreader.ui.words

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.LookupSource
import ru.tinyops.deepreader.core.model.PhraseType
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.words.WordsFilter
import ru.tinyops.deepreader.core.words.WordsSort
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.VocabEntryEntity
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.repo.OutboxWriter
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.repo.VocabRepository
import ru.tinyops.deepreader.data.sync.FakeLocalPipelineScheduler
import ru.tinyops.deepreader.data.sync.FakeNetworkMonitor
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.SyncHarness
import ru.tinyops.deepreader.data.sync.articleMetaEntity
import ru.tinyops.deepreader.data.sync.testChatClient

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WordsViewModelTest {
    private val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(dispatcher)

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: DeepReaderDatabase
    private lateinit var harness: SyncHarness
    private lateinit var repository: VocabRepository
    private lateinit var networkMonitor: FakeNetworkMonitor
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            DeepReaderDatabase::class.java
        )
            .setQueryExecutor(dispatcher.asExecutor())
            .setTransactionExecutor(dispatcher.asExecutor())
            .allowMainThreadQueries()
            .build()
        harness = SyncHarness(File(tempFolder.root, "words"))
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val writer = OutboxWriter(database, FakeSyncWorkScheduler())
        val settings = SettingsRepository(database, writer, harness.authStore)
        repository = VocabRepository(
            database,
            harness.api,
            writer,
            harness.authStore,
            settings,
            testChatClient(database, tempFolder.root, scope),
            FakeLocalPipelineScheduler()
        )
        networkMonitor = FakeNetworkMonitor(online = true)
    }

    @After
    fun tearDown() {
        scope.cancel()
        harness.close()
        database.close()
    }

    @Test
    fun searchIsDebouncedFor150Milliseconds() = runTest(dispatcher) {
        seed(word(key = "apple", lemma = "apple"), word(key = "brittle", lemma = "brittle"))
        val viewModel = viewModel()

        assertEquals(2, viewModel.state.value.matchCount)

        viewModel.onQueryChange("appl")
        runCurrent()
        assertEquals("appl", viewModel.state.value.query)

        advanceTimeBy(SEARCH_DEBOUNCE_MS - 1)
        runCurrent()
        assertEquals(2, viewModel.state.value.matchCount)
        assertEquals("", viewModel.state.value.appliedQuery)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, viewModel.state.value.matchCount)
        assertEquals("appl", viewModel.state.value.appliedQuery)
        assertEquals("apple", viewModel.state.value.rows.single().entry.lemma)
    }

    @Test
    fun theFilterShowsOnlyWordsOrOnlyPhrases() = runTest(dispatcher) {
        seed(
            word(key = "apple", lemma = "apple"),
            phrase(key = "give up", lemma = "give up")
        )
        val viewModel = viewModel()

        assertEquals(2, viewModel.state.value.matchCount)

        viewModel.onFilterChange(WordsFilter.PHRASE)
        advanceUntilIdle()
        assertEquals(listOf("give up"), viewModel.state.value.rows.map { it.entry.lemma })

        viewModel.onFilterChange(WordsFilter.WORD)
        advanceUntilIdle()
        assertEquals(listOf("apple"), viewModel.state.value.rows.map { it.entry.lemma })

        viewModel.onFilterChange(WordsFilter.ALL)
        advanceUntilIdle()
        assertEquals(2, viewModel.state.value.matchCount)
    }

    @Test
    fun everySortOrderUsesItsOwnKey() = runTest(dispatcher) {
        seed(
            word(
                key = "zebra",
                lemma = "zebra",
                count = 5,
                firstSeen = "2026-03-01T00:00:00Z",
                lastSeen = "2026-03-02T00:00:00Z"
            ),
            word(
                key = "apple",
                lemma = "apple",
                count = 1,
                firstSeen = "2026-02-01T00:00:00Z",
                lastSeen = "2026-02-02T00:00:00Z"
            ),
            word(
                key = "mango",
                lemma = "mango",
                count = 3,
                firstSeen = "2026-01-01T00:00:00Z",
                lastSeen = "2026-01-02T00:00:00Z"
            )
        )
        val viewModel = viewModel()

        assertEquals(listOf("zebra", "mango", "apple"), viewModel.state.value.rows.map { it.entry.lemma })

        viewModel.onSortChange(WordsSort.RECENT)
        advanceUntilIdle()
        assertEquals(listOf("zebra", "apple", "mango"), viewModel.state.value.rows.map { it.entry.lemma })

        viewModel.onSortChange(WordsSort.OLDEST)
        advanceUntilIdle()
        assertEquals(listOf("mango", "apple", "zebra"), viewModel.state.value.rows.map { it.entry.lemma })

        viewModel.onSortChange(WordsSort.ALPHA)
        advanceUntilIdle()
        assertEquals(listOf("apple", "mango", "zebra"), viewModel.state.value.rows.map { it.entry.lemma })
    }

    @Test
    fun pendingLookupsAddToTheCountAndTheFrequencyOrder() = runTest(dispatcher) {
        seed(
            word(key = "apple", lemma = "apple", count = 2),
            word(key = "mango", lemma = "mango", count = 2)
        )
        queueLookup("apple")
        queueLookup("apple", kind = OutboxKind.MANUAL_LOOKUP)
        queueLookup("mango")
        queueLookup("ghost")
        val viewModel = viewModel()

        val rows = viewModel.state.value.rows.associateBy { it.entry.lemma }
        assertEquals(4, rows.getValue("apple").count)
        assertTrue(rows.getValue("apple").pending)
        assertEquals(3, rows.getValue("mango").count)
        assertTrue(rows.getValue("mango").pending)
        // apple now outranks mango on the displayed count.
        assertEquals(listOf("apple", "mango"), viewModel.state.value.rows.map { it.entry.lemma })
    }

    @Test
    fun localModeCountsTheStoredRowWithoutPendingLookups() = runTest(dispatcher) {
        harness.authStore.setMode(AppMode.LOCAL)
        repository.recordLookup(lookupEvent("apple"))
        // A queue left over from server mode must not add to the authoritative local count.
        queueLookup("apple")
        val viewModel = viewModel()

        val row = viewModel.state.value.rows.single()
        assertEquals(1, row.entry.count)
        assertEquals(1, row.count)
        assertEquals(false, row.pending)
    }

    @Test
    fun anEntryWithoutPendingLookupsIsNotMarkedAsPending() = runTest(dispatcher) {
        seed(word(key = "apple", lemma = "apple", count = 2))
        val viewModel = viewModel()

        assertEquals(2, viewModel.state.value.rows.single().count)
        assertEquals(false, viewModel.state.value.rows.single().pending)
    }

    @Test
    fun anOfflineTapOnANewWordAppearsOnce() = runTest(dispatcher) {
        repository.recordLookup(lookupEvent("apple"))
        val viewModel = viewModel()

        val row = viewModel.state.value.rows.single()
        assertEquals("apple", row.entry.lemma)
        assertEquals(0, row.entry.count)
        assertEquals(1, row.count)
        assertTrue(row.pending)
        assertEquals(1, viewModel.state.value.totalCount)
    }

    @Test
    fun anOfflineTapOnAKnownWordAddsOneToTheCount() = runTest(dispatcher) {
        seed(word(key = "apple", lemma = "apple", count = 2))
        repository.recordLookup(lookupEvent("apple"))
        val viewModel = viewModel()

        val row = viewModel.state.value.rows.single()
        assertEquals(2, row.entry.count)
        assertEquals(3, row.count)
        assertTrue(row.pending)
    }

    @Test
    fun offlineDeleteRemovesTheRowAndQueuesTheServerDelete() = runTest(dispatcher) {
        seed(word(key = "apple", lemma = "apple"))
        val viewModel = viewModel()
        networkMonitor.isOnline.value = false
        advanceUntilIdle()
        assertEquals(false, viewModel.state.value.online)

        viewModel.events.test {
            viewModel.delete(viewModel.state.value.rows.single().entry)
            assertEquals(WordsEvent.Removed("apple"), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()

        assertNull(database.vocabDao().getByKey("apple"))
        assertEquals(0, viewModel.state.value.matchCount)
        assertEquals(0, viewModel.state.value.totalCount)
        val queued = database.outboxDao().getAll()
        assertEquals(listOf(OutboxKind.VOCAB_DELETE), queued.map { it.kind })
        val payload = ru.tinyops.deepreader.data.db.OutboxPayloads.decode(queued.single().payloadJson)
        assertEquals(OutboxPayload.VocabDelete(entryKey = "apple"), payload)
    }

    @Test
    fun expandingARowReplacesThePreviousOne() = runTest(dispatcher) {
        seed(word(key = "apple", lemma = "apple"), word(key = "mango", lemma = "mango"))
        val viewModel = viewModel()

        viewModel.toggleExpanded("apple")
        advanceUntilIdle()
        assertEquals("apple", viewModel.state.value.rows.first { it.expanded }.entry.entryKey)

        viewModel.toggleExpanded("mango")
        advanceUntilIdle()
        assertEquals(listOf("mango"), viewModel.state.value.rows.filter { it.expanded }.map { it.entry.entryKey })

        viewModel.toggleExpanded("mango")
        advanceUntilIdle()
        assertTrue(viewModel.state.value.rows.none { it.expanded })
    }

    @Test
    fun theOpenLinkOnlyAppearsWhileTheArticleIsCached() = runTest(dispatcher) {
        seed(
            word(key = "apple", lemma = "apple", articleId = "a1"),
            word(key = "mango", lemma = "mango", articleId = "gone")
        )
        database.articleMetaDao().upsert(articleMetaEntity("a1"))
        val viewModel = viewModel()

        val rows = viewModel.state.value.rows.associateBy { it.entry.lemma }
        assertTrue(rows.getValue("apple").articleAvailable)
        assertEquals(false, rows.getValue("mango").articleAvailable)
    }

    @Test
    fun resetFiltersClearsTheSearchAndTheKindFilter() = runTest(dispatcher) {
        seed(word(key = "apple", lemma = "apple"), phrase(key = "give up", lemma = "give up"))
        val viewModel = viewModel()

        viewModel.onQueryChange("zzz")
        advanceTimeBy(SEARCH_DEBOUNCE_MS)
        runCurrent()
        viewModel.onFilterChange(WordsFilter.PHRASE)
        advanceUntilIdle()
        assertTrue(viewModel.state.value.rows.isEmpty())

        viewModel.resetFilters()
        advanceUntilIdle()
        assertEquals("", viewModel.state.value.query)
        assertEquals("", viewModel.state.value.appliedQuery)
        assertEquals(WordsFilter.ALL, viewModel.state.value.filter)
        assertEquals(2, viewModel.state.value.matchCount)
    }

    @Test
    fun pendingLookupCountsIgnoreOtherKindsAndBrokenPayloads() {
        val rows = listOf(
            lookupRow(OutboxKind.LOOKUP, "apple"),
            lookupRow(OutboxKind.MANUAL_LOOKUP, "apple"),
            lookupRow(OutboxKind.LOOKUP, "mango"),
            OutboxEntity(
                kind = OutboxKind.ADD_ARTICLE,
                payloadJson = ru.tinyops.deepreader.data.db.OutboxPayloads.encode(
                    OutboxPayload.AddArticle(url = "https://example.com")
                ),
                createdAt = TIMESTAMP
            ),
            OutboxEntity(kind = OutboxKind.LOOKUP, payloadJson = "not json", createdAt = TIMESTAMP)
        )

        assertEquals(mapOf("apple" to 2, "mango" to 1), pendingLookupCounts(rows))
    }

    @Test
    fun displayedCountFallsBackToTheStoredCount() {
        val entry = VocabEntry(
            entryKey = "apple",
            kind = LookupKind.WORD,
            lemma = "apple",
            targetLang = "ru",
            surfaceForms = listOf("apple"),
            count = 7,
            firstSeen = TIMESTAMP,
            lastSeen = TIMESTAMP,
            latestTranslation = "яблоко",
            latestCefrLevel = "A2",
            latestPhraseType = null,
            latestContext = "An apple.",
            latestArticleId = "a1",
            latestArticleTitle = "Article",
            latestSource = LookupSource.TAP,
            updatedAt = TIMESTAMP
        )

        assertEquals(7, displayedCount(entry, emptyMap()))
        assertEquals(9, displayedCount(entry, mapOf("apple" to 2)))
        assertEquals(7, displayedCount(entry, mapOf("mango" to 2)))
    }

    private suspend fun viewModel(): WordsViewModel {
        val viewModel = WordsViewModel(
            repository = repository,
            database = database,
            networkMonitor = networkMonitor,
            authStore = harness.authStore
        )
        withTimeout(5_000) { viewModel.state.first { !it.loading } }
        return viewModel
    }

    private suspend fun seed(vararg entries: VocabEntryEntity) {
        database.vocabDao().upsertAll(entries.toList())
    }

    private suspend fun queueLookup(entryKey: String, kind: OutboxKind = OutboxKind.LOOKUP) {
        database.outboxDao().insert(lookupRow(kind, entryKey))
    }

    private fun lookupRow(kind: OutboxKind, entryKey: String): OutboxEntity = OutboxEntity(
        kind = kind,
        payloadJson = ru.tinyops.deepreader.data.db.OutboxPayloads.encode(
            OutboxPayload.Lookup(lookupEvent(entryKey))
        ),
        createdAt = TIMESTAMP
    )

    private fun lookupEvent(entryKey: String): LookupEvent = LookupEvent(
        id = "event-$entryKey",
        entryKey = entryKey,
        kind = LookupKind.WORD,
        articleId = "a1",
        articleTitle = "Article",
        spanStart = 0,
        spanEnd = 1,
        surface = entryKey,
        lemma = entryKey,
        translation = "перевод",
        context = "context",
        source = LookupSource.TAP,
        occurredAt = TIMESTAMP
    )

    private fun word(
        key: String,
        lemma: String,
        count: Int = 1,
        firstSeen: String = TIMESTAMP,
        lastSeen: String = TIMESTAMP,
        articleId: String = "a1"
    ): VocabEntryEntity = entry(
        key = key,
        lemma = lemma,
        kind = LookupKind.WORD,
        count = count,
        firstSeen = firstSeen,
        lastSeen = lastSeen,
        translation = "перевод",
        cefr = "B1",
        phraseType = null,
        articleId = articleId
    )

    private fun phrase(
        key: String,
        lemma: String,
        count: Int = 1,
        firstSeen: String = TIMESTAMP,
        lastSeen: String = TIMESTAMP,
        articleId: String = "a1"
    ): VocabEntryEntity = entry(
        key = key,
        lemma = lemma,
        kind = LookupKind.PHRASE,
        count = count,
        firstSeen = firstSeen,
        lastSeen = lastSeen,
        translation = "перевод",
        cefr = null,
        phraseType = PhraseType.IDIOM,
        articleId = articleId
    )

    @Suppress("LongParameterList")
    private fun entry(
        key: String,
        lemma: String,
        kind: String,
        count: Int,
        firstSeen: String,
        lastSeen: String,
        translation: String,
        cefr: String?,
        phraseType: String?,
        articleId: String
    ): VocabEntryEntity = VocabEntryEntity(
        entryKey = key,
        kind = kind,
        lemma = lemma,
        targetLang = "ru",
        surfaceForms = listOf(lemma),
        count = count,
        firstSeen = firstSeen,
        lastSeen = lastSeen,
        latestTranslation = translation,
        latestCefrLevel = cefr,
        latestPhraseType = phraseType,
        latestContext = "A context sentence.",
        latestArticleId = articleId,
        latestArticleTitle = "Article $articleId",
        latestSource = LookupSource.TAP,
        updatedAt = lastSeen
    )

    private companion object {
        const val TIMESTAMP = "2026-01-01T00:00:00Z"
    }
}

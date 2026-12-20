package ru.tinyops.deepreader.ui.reader

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.DifficultWord
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.Phrase
import ru.tinyops.deepreader.core.model.PhraseType
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.ReEnrichMode
import ru.tinyops.deepreader.core.model.SentenceTranslation
import ru.tinyops.deepreader.core.reader.PopoverContent
import ru.tinyops.deepreader.data.db.ArticlePayloadEntity
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.db.VocabEntryEntity
import ru.tinyops.deepreader.data.db.toModel
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedProviderSecretsStore
import ru.tinyops.deepreader.data.prefs.MotionCuesMode
import ru.tinyops.deepreader.data.prefs.ReaderTheme
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedProviderSecretsDataStore
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.repo.OutboxWriter
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.repo.VocabRepository
import ru.tinyops.deepreader.data.sync.FakeLocalPipelineScheduler
import ru.tinyops.deepreader.data.sync.FakeNetworkMonitor
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.PassThroughCipher
import ru.tinyops.deepreader.data.sync.RecordingSyncErrorReporter
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.data.sync.SyncHarness
import ru.tinyops.deepreader.data.sync.articleMetaEntity
import ru.tinyops.deepreader.data.sync.testChatClient
import ru.tinyops.deepreader.telemetry.NoOpTelemetrySink
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryConfig
import ru.tinyops.deepreader.ui.words.MainDispatcherRule

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass")
class ReaderViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(dispatcher)

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: DeepReaderDatabase
    private lateinit var harness: SyncHarness
    private lateinit var syncEngine: SyncEngine
    private lateinit var articleRepository: ArticleRepository
    private lateinit var vocabRepository: VocabRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var devicePrefs: DevicePrefsStore
    private lateinit var networkMonitor: FakeNetworkMonitor
    private lateinit var scope: CoroutineScope
    private lateinit var viewModel: ReaderViewModel
    private lateinit var localProviders: LocalLlmProviderStore
    private lateinit var pipelineScheduler: FakeLocalPipelineScheduler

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
        harness = SyncHarness(File(tempFolder.root, "reader"))
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val scheduler = FakeSyncWorkScheduler()
        syncEngine = SyncEngine(
            harness.api,
            database,
            harness.authStore,
            harness.imagePrefetcher,
            RecordingSyncErrorReporter(),
            scheduler
        )
        val outboxWriter = OutboxWriter(database, scheduler)
        settingsRepository = SettingsRepository(database, outboxWriter, harness.authStore)
        val chat = testChatClient(database, tempFolder.root, scope)
        pipelineScheduler = FakeLocalPipelineScheduler()
        devicePrefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device.preferences_pb"), scope)
        )
        articleRepository = ArticleRepository(
            database,
            harness.api,
            outboxWriter,
            harness.authStore,
            devicePrefs,
            pipelineScheduler
        )
        vocabRepository = VocabRepository(
            database,
            harness.api,
            outboxWriter,
            harness.authStore,
            settingsRepository,
            chat,
            FakeLocalPipelineScheduler()
        )
        localProviders = LocalLlmProviderStore(
            database.localProviderDao(),
            EncryptedProviderSecretsStore(
                createEncryptedProviderSecretsDataStore(File(tempFolder.root, "secrets.enc"), PassThroughCipher, scope)
            )
        )
        networkMonitor = FakeNetworkMonitor(online = true)
    }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        scope.cancel()
        harness.close()
        database.close()
    }

    @Test
    fun shortTapResolvesEnrichmentBeforeVocabularyAndCapturesTheLookup() = runTest(dispatcher) {
        seedPayload()
        seedVocabWord(lemma = "fox", translation = "лиса")
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.onTokenTap(1)
        val word = awaitOverlays { it.popover != null }.popover
        val content = assertIs<PopoverContent.Word>(word?.content)
        assertEquals("resilient", content.original)
        assertEquals("устойчивый", content.translation)
        assertEquals("B2", content.cefrLevel)

        viewModel.onTokenTap(3)
        val phraseContent = assertIs<PopoverContent.Phrase>(awaitPopover { it.startIndex == 3 }.content)
        assertEquals("jumps over", phraseContent.original)
        assertEquals("перепрыгивает", phraseContent.translationOrDefinition)

        viewModel.onTokenTap(2)
        val vocabWord = assertIs<PopoverContent.Word>(
            awaitPopover { (it.content as? PopoverContent.Word)?.fromVocab == true }.content
        )
        assertTrue(vocabWord.fromVocab)
        assertEquals("лиса", vocabWord.translation)
        assertEquals(2, vocabWord.seenCount)

        val events = awaitOutbox(OutboxKind.LOOKUP) { it.size == 3 }
        val capturedKeys = events.map { (OutboxPayloads.decode(it.payloadJson) as OutboxPayload.Lookup).event.entryKey }
        assertEquals(listOf("word:ru:resilient", "phrase:ru:jumps over", "word:ru:fox"), capturedKeys)

        viewModel.onTokenTap(0)
        assertNull(awaitOverlays { it.popover == null }.popover)
    }

    @Test
    fun repeatedTapsOnTheSamePositionCaptureOncePerSession() = runTest(dispatcher) {
        seedPayload()
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.onTokenTap(1)
        awaitOutbox(OutboxKind.LOOKUP) { it.size == 1 }
        viewModel.onTokenTap(1)
        viewModel.onTokenTap(1)
        runCurrent()

        assertEquals(1, awaitOutbox(OutboxKind.LOOKUP) { it.isNotEmpty() }.size)
    }

    @Test
    fun twoTapsSaveAForwardPhraseAndThePopoverFollowsTheTranslation() = runTest(dispatcher) {
        seedPayload()
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.onTokenLongPress(1)
        val menu = awaitMenu()
        assertFalse(menu.alreadySaved)
        viewModel.startPhraseSelection()
        assertEquals(1, awaitOverlays { it.phraseAnchor == 1 }.phraseAnchor)

        viewModel.onTokenTap(2)
        val pending = awaitPopover { it.startIndex == 1 && it.endIndex == 2 }
        assertTrue(pending.pending)
        assertIs<TokenHighlight.Phrase>(awaitOverlays { it.highlight != null }.highlight)

        val queued = awaitOutbox(OutboxKind.MANUAL_LOOKUP) { it.isNotEmpty() }
        val event = (OutboxPayloads.decode(queued.single().payloadJson) as OutboxPayload.Lookup).event
        assertEquals(LookupKind.PHRASE, event.kind)
        assertEquals(1, event.spanStart)
        assertEquals(2, event.spanEnd)
        assertEquals("resilient fox", event.lemma)

        val entry = checkNotNull(database.vocabDao().getByKey("phrase:ru:resilient fox"))
        database.vocabDao().upsert(
            entry.copy(latestTranslation = "устойчивая лиса", latestPhraseType = PhraseType.TERM, count = 1)
        )

        val translated = awaitPopover {
            (it.content as? PopoverContent.Phrase)?.translationOrDefinition == "устойчивая лиса"
        }
        assertFalse(translated.pending)
        assertEquals(PhraseType.TERM, (translated.content as PopoverContent.Phrase).phraseType)
    }

    @Test
    fun aBackwardPhraseRangeIsSavedMinToMax() = runTest(dispatcher) {
        seedPayload()
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.onTokenLongPress(3)
        awaitMenu()
        viewModel.startPhraseSelection()
        awaitOverlays { it.phraseAnchor == 3 }

        viewModel.onTokenTap(1)
        val queued = awaitOutbox(OutboxKind.MANUAL_LOOKUP) { it.isNotEmpty() }
        val event = (OutboxPayloads.decode(queued.single().payloadJson) as OutboxPayload.Lookup).event
        assertEquals(1, event.spanStart)
        assertEquals(3, event.spanEnd)
        assertEquals("resilient fox jumps", event.lemma)
    }

    @Test
    fun tappingThePhraseAnchorAgainCancelsTheSelection() = runTest(dispatcher) {
        seedPayload()
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.onTokenLongPress(1)
        awaitMenu()
        viewModel.startPhraseSelection()
        awaitOverlays { it.phraseAnchor == 1 }

        viewModel.onTokenTap(1)
        assertNull(awaitOverlays { it.phraseAnchor == null }.phraseAnchor)
        assertEquals(0, database.outboxDao().count())
    }

    @Test
    fun longPressSuppressedWhilePickingAPhrase() = runTest(dispatcher) {
        seedPayload()
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.onTokenLongPress(1)
        awaitMenu()
        viewModel.startPhraseSelection()
        awaitOverlays { it.phraseAnchor == 1 }

        viewModel.onTokenLongPress(4)
        runCurrent()
        assertNull(viewModel.overlays.value.menu)
        assertEquals(1, viewModel.overlays.value.phraseAnchor)
    }

    @Test
    fun longPressHighlightsTheCoveringSentenceUntilTheMenuCloses() = runTest(dispatcher) {
        seedPayload()
        start()
        awaitState { it.load is ReaderLoad.Ready }
        val sentence = 0..wordTokens(ARTICLE_TEXT).lastIndex

        viewModel.onTokenLongPress(1)
        val menu = awaitMenu()
        assertEquals(sentence, menu.sentenceRange)
        val open = awaitOverlays { it.highlight is TokenHighlight.Sentence }
        assertEquals(TokenHighlight.Sentence(sentence.first, sentence.last), open.highlight)
        assertNull(open.popover)

        viewModel.dismissMenu()
        val dismissed = awaitOverlays { it.menu == null && it.highlight == null }
        assertNull(dismissed.highlight)

        viewModel.onTokenLongPress(1)
        awaitOverlays { it.highlight == TokenHighlight.Sentence(sentence.first, sentence.last) }
        viewModel.dismissTransientOverlays()
        assertNull(awaitOverlays { it.menu == null && it.highlight == null }.highlight)
    }

    @Test
    fun unannotatedTokenOpensTheMenuWithoutASentenceHighlight() = runTest(dispatcher) {
        seedPayload(sentences = listOf(SentenceTranslation(0, 2, "Лиса прыгает")))
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.onTokenLongPress(5)
        val menu = awaitMenu()
        assertNull(menu.sentenceRange)
        assertEquals("", menu.original)
        assertTrue(menu.hasQuote)
        assertNull(awaitOverlays { it.menu != null && it.highlight == null }.highlight)
    }

    @Test
    fun activatingAWordReplacesTheSentenceHighlight() = runTest(dispatcher) {
        seedPayload()
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.onTokenLongPress(1)
        awaitOverlays { it.highlight is TokenHighlight.Sentence }

        viewModel.onTokenTap(1)
        val overlays = awaitOverlays { it.popover != null }
        assertEquals(TokenHighlight.Word(1), overlays.highlight)
        assertNull(overlays.menu)
    }

    @Test
    fun processingPollsWithNoStoreAndTracksTheLiveStage() = runTest(dispatcher) {
        harness.enqueue(processingJson(stage = "Translating sentences", coverage = 0.4), code = 409)
        harness.enqueue(processingJson(stage = "Filling gaps", coverage = 0.7), code = 409)
        harness.enqueue(enrichedJson(), code = 200)
        start()

        val initial = awaitState { it.load is ReaderLoad.Processing }
        assertEquals("Translating sentences", assertIs<ReaderLoad.Processing>(initial.load).stage)
        assertEquals(0.4, assertIs<ReaderLoad.Processing>(initial.load).coverage)
        val initialRequest = harness.takeRequest()
        assertNull(initialRequest.getHeader("Cache-Control"))

        advanceTimeBy(POLL_INTERVAL_MS)
        runCurrent()
        val next = awaitState {
            (it.load as? ReaderLoad.Processing)?.stage == "Filling gaps"
        }
        assertEquals(0.7, assertIs<ReaderLoad.Processing>(next.load).coverage)
        assertEquals("no-store", harness.takeRequest().getHeader("Cache-Control"))

        advanceTimeBy(POLL_INTERVAL_MS)
        runCurrent()
        val ready = awaitState { it.load is ReaderLoad.Ready }
        assertEquals(ARTICLE_ID, ready.article.payload?.id)
        assertEquals("no-store", harness.takeRequest().getHeader("Cache-Control"))
    }

    @Test
    fun aQueuedReEnrichKeepsTheBodyAndPollsPastAnEnrichedSnapshot() = runTest(dispatcher) {
        seedPayload()
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.reEnrich(ReEnrichMode.FULL)
        val processing = awaitState { it.banner is ReaderBanner.Processing }
        assertIs<ReaderLoad.Ready>(processing.load)
        assertEquals(ARTICLE_ID, processing.article.payload?.id)
        val queued = database.outboxDao().getByKind(OutboxKind.REENRICH)
        assertEquals(1, queued.size)
        assertTrue(syncEngine.isReEnrichPending(ARTICLE_ID))

        harness.enqueue(enrichedJson(), code = 200)
        repeat(3) {
            advanceTimeBy(POLL_INTERVAL_MS)
            runCurrent()
        }
        assertEquals(0, harness.server.requestCount)
        assertIs<ReaderLoad.Ready>(viewModel.state.value.load)

        database.outboxDao().deleteByIds(queued.map { it.id })
        assertFalse(syncEngine.isReEnrichPending(ARTICLE_ID))

        // The queued row is gone, so the next poll tick refreshes from the server.
        val request = awaitRequest()
        val ready = awaitState { it.load is ReaderLoad.Ready }
        assertEquals(ARTICLE_ID, ready.article.payload?.id)
        assertEquals("no-store", request.getHeader("Cache-Control"))
    }

    @Test
    fun rawCachedTextOpensBeforeEnrichmentCompletesWithVocabularyOverlays() = runTest(dispatcher) {
        seedRawPayload(ArticleStatus.FETCHED)
        seedVocabWord(lemma = "fox", translation = "лиса")
        start()

        val state = awaitState { it.load is ReaderLoad.Ready }
        assertEquals(ARTICLE_ID, state.article.payload?.id)
        assertTrue(state.items.isNotEmpty())
        val banner = assertIs<ReaderBanner.Processing>(state.banner)
        assertFalse(banner.queued)

        viewModel.onTokenTap(2)
        val word = assertIs<PopoverContent.Word>(awaitOverlays { it.popover != null }.popover?.content)
        assertTrue(word.fromVocab)
        assertEquals("лиса", word.translation)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun queuedArticleWithoutABodyReportsTheQueueInsteadOfOffline() = runTest(dispatcher) {
        database.articleMetaDao().upsert(articleMetaEntity(ARTICLE_ID, status = ArticleStatus.QUEUED))
        networkMonitor.isOnline.value = false
        start()

        val queued = assertIs<ReaderLoad.Queued>(awaitState { it.load is ReaderLoad.Queued }.load)
        assertEquals(ArticleStatus.QUEUED, queued.status)
    }

    @Test
    fun enrichedArticleWithoutABodyStaysOffline() = runTest(dispatcher) {
        database.articleMetaDao().upsert(articleMetaEntity(ARTICLE_ID, status = ArticleStatus.ENRICHED))
        networkMonitor.isOnline.value = false
        start()

        awaitState { it.load is ReaderLoad.Offline }
    }

    @Test
    fun fullReEnrichIsIgnoredOfflineAndKeepsTheBody() = runTest(dispatcher) {
        seedPayload()
        networkMonitor.isOnline.value = false
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.reEnrich(ReEnrichMode.FULL)
        runCurrent()

        assertEquals(0, database.outboxDao().count())
        assertEquals(ArticleStatus.ENRICHED, database.articleMetaDao().getById(ARTICLE_ID)?.status)
        assertEquals(ARTICLE_ID, database.articlePayloadDao().getById(ARTICLE_ID)?.id)
    }

    @Test
    fun localModeWithoutAProviderBlocksReEnrichment() = runTest(dispatcher) {
        seedPayload()
        harness.authStore.setMode(AppMode.LOCAL)
        start()
        val ready = awaitState { it.load is ReaderLoad.Ready && it.mode == AppMode.LOCAL && !it.hasActiveLocalProvider }
        assertFalse(ready.hasActiveLocalProvider)

        viewModel.reEnrich(ReEnrichMode.TOPUP)
        runCurrent()

        assertEquals(0, database.outboxDao().count())
        assertEquals(ArticleStatus.ENRICHED, database.articleMetaDao().getById(ARTICLE_ID)?.status)
        assertTrue(viewModel.overlays.value.localMode)
        assertFalse(viewModel.overlays.value.hasActiveLocalProvider)
    }

    @Test
    fun localModeWithAProviderQueuesReEnrichmentOffline() = runTest(dispatcher) {
        seedPayload()
        harness.authStore.setMode(AppMode.LOCAL)
        createLocalProvider()
        networkMonitor.isOnline.value = false
        start()
        awaitState { it.load is ReaderLoad.Ready && it.hasActiveLocalProvider }

        try {
            viewModel.reEnrich(ReEnrichMode.TOPUP)
            awaitStatus(ArticleStatus.TOPUP_QUEUED)

            assertEquals(1, pipelineScheduler.pipelineRequests)
            assertTrue(viewModel.overlays.value.hasActiveLocalProvider)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun theProviderHintOnlyAppearsInLocalModeWithoutAProvider() {
        assertTrue(providerHintVisible(localMode = true, hasActiveLocalProvider = false))
        assertFalse(providerHintVisible(localMode = true, hasActiveLocalProvider = true))
        assertFalse(providerHintVisible(localMode = false, hasActiveLocalProvider = false))
    }

    @Test
    fun setThemeUpdatesReaderStateAndDevicePrefs() = runTest(dispatcher) {
        seedPayload()
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.setTheme(ReaderTheme.SEPIA)
        val sepia = awaitState { it.theme == ReaderTheme.SEPIA }
        assertEquals(ReaderTheme.SEPIA, sepia.theme)
        assertEquals(ReaderTheme.SEPIA, devicePrefs.current().readerTheme)
    }

    @Test
    fun localModeTapKeepsPreTapSeenCountInOpenPopover() = runTest(dispatcher) {
        seedPayload()
        seedVocabWord(lemma = "fox", translation = "лиса")
        harness.authStore.setMode(AppMode.LOCAL)
        start()
        awaitState { it.load is ReaderLoad.Ready && it.mode == AppMode.LOCAL }

        viewModel.onTokenTap(2)
        val initial = assertIs<PopoverContent.Word>(
            awaitPopover { (it.content as? PopoverContent.Word)?.fromVocab == true }.content
        )
        assertEquals(2, initial.seenCount)

        awaitSuspending({ database.vocabDao().getByKey("word:ru:fox")?.count }, { it == 3 })
        val afterCapture = assertIs<PopoverContent.Word>(viewModel.overlays.value.popover?.content)
        assertEquals(2, afterCapture.seenCount)
    }

    @Test
    fun topUpOfflineKeepsTheBodyAndBannersTheQueuedStage() = runTest(dispatcher) {
        seedPayload()
        networkMonitor.isOnline.value = false
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.reEnrich(ReEnrichMode.TOPUP)

        val state = awaitState { (it.banner as? ReaderBanner.Processing)?.queued == true }
        assertEquals(ArticleStatus.TOPUP_QUEUED, database.articleMetaDao().getById(ARTICLE_ID)?.status)
        assertEquals(ARTICLE_ID, database.articlePayloadDao().getById(ARTICLE_ID)?.id)
        assertIs<ReaderLoad.Ready>(state.load)
        assertEquals(listOf(OutboxKind.REENRICH), database.outboxDao().getAll().map { it.kind })
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun failedEnrichmentKeepsTheRawTextAndOffersRetry() = runTest(dispatcher) {
        database.articleMetaDao().upsert(articleMetaEntity(ARTICLE_ID, status = ArticleStatus.ENRICH_FAILED))
        database.articlePayloadDao().upsert(rawPayloadEntity(ArticleStatus.ENRICH_FAILED))
        start()

        val state = awaitState { it.banner is ReaderBanner.EnrichFailed }
        assertIs<ReaderLoad.Ready>(state.load)
        assertTrue(state.items.isNotEmpty())

        viewModel.retryEnrichment()

        awaitOutbox(OutboxKind.RETRY) { it.isNotEmpty() }
        val retrying = awaitState { it.banner is ReaderBanner.Processing }
        assertIs<ReaderBanner.Processing>(retrying.banner)
        assertEquals(ArticleStatus.FETCHED, database.articleMetaDao().getById(ARTICLE_ID)?.status)
        assertEquals(ArticleStatus.FETCHED, database.articlePayloadDao().getById(ARTICLE_ID)?.status)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun progressIsWrittenOnceAfterTheTwoSecondDebounce() = runTest(dispatcher) {
        seedPayload()
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.reportProgress(5)
        advanceTimeBy(PROGRESS_DEBOUNCE_MS - 1)
        runCurrent()
        assertEquals(0, database.outboxDao().count())

        advanceTimeBy(1)
        runCurrent()
        val saved = awaitProgress { it?.position == 5 }
        assertEquals(5, saved?.position)
        val queued = awaitOutbox(OutboxKind.PROGRESS) { it.isNotEmpty() }
        val payload = assertIs<OutboxPayload.ProgressState>(
            OutboxPayloads.decode(queued.single().payloadJson)
        )
        assertEquals(5, payload.position)
    }

    @Test
    fun cancellingThePendingProgressDropsTheWrite() = runTest(dispatcher) {
        seedPayload()
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.reportProgress(5)
        advanceTimeBy(PROGRESS_DEBOUNCE_MS)
        runCurrent()
        awaitProgress { it?.position == 5 }

        viewModel.reportProgress(7)
        runCurrent()
        viewModel.cancelProgress()
        advanceTimeBy(PROGRESS_DEBOUNCE_MS * 3)
        runCurrent()

        assertEquals(5, database.progressDao().getById(ARTICLE_ID)?.position)
        assertEquals(1, database.outboxDao().getByKind(OutboxKind.PROGRESS).size)
    }

    @Test
    fun backwardsScrollingNeverRewindsTheStoredPosition() = runTest(dispatcher) {
        seedPayload()
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.reportProgress(6)
        advanceTimeBy(PROGRESS_DEBOUNCE_MS)
        runCurrent()
        awaitProgress { it?.position == 6 }

        viewModel.reportProgress(2)
        advanceTimeBy(PROGRESS_DEBOUNCE_MS * 2)
        runCurrent()

        assertEquals(6, database.progressDao().getById(ARTICLE_ID)?.position)
        assertEquals(1, database.outboxDao().getByKind(OutboxKind.PROGRESS).size)
    }

    @Test
    fun progressFlushPersistsTheBoundaryAndResetDropsPendingUpdates() = runTest(dispatcher) {
        seedPayload()
        start()
        awaitState { it.load is ReaderLoad.Ready }

        viewModel.reportProgress(5, readBoundary = 30)
        viewModel.flushProgress()
        val saved = awaitProgress { it?.readBoundary == 30 }
        assertEquals(5, saved?.position)
        val payload = assertIs<OutboxPayload.ProgressState>(
            OutboxPayloads.decode(awaitOutbox(OutboxKind.PROGRESS) { it.isNotEmpty() }.single().payloadJson)
        )
        assertEquals(30, payload.readBoundary)

        viewModel.reportProgress(7, readBoundary = 55)
        viewModel.resetProgress()
        awaitProgress { it?.readBoundary == Progress.CLEARED_BOUNDARY }
        advanceTimeBy(PROGRESS_DEBOUNCE_MS * 2)
        runCurrent()

        assertEquals(0, database.progressDao().getById(ARTICLE_ID)?.position)
        assertEquals(Progress.CLEARED_BOUNDARY, database.progressDao().getById(ARTICLE_ID)?.readBoundary)
    }

    @Test
    fun theReadingPositionLandsOnTheCoveringRow() {
        val items = listOf(
            ParagraphItem("p1", emptyList(), QuoteMeta.NONE, firstTokenIndex = 0, lastTokenIndex = 4),
            ParagraphItem("p2", emptyList(), QuoteMeta.NONE, firstTokenIndex = 5, lastTokenIndex = 9),
            ParagraphItem("p3", emptyList(), QuoteMeta.NONE, firstTokenIndex = 10, lastTokenIndex = 14)
        )

        assertEquals(0, readerItemIndexForPosition(items, 0))
        assertEquals(0, readerItemIndexForPosition(items, 4))
        assertEquals(1, readerItemIndexForPosition(items, 5))
        assertEquals(2, readerItemIndexForPosition(items, 13))
        assertEquals(2, readerItemIndexForPosition(items, 99))
    }

    @Test
    fun theReadingPositionAnchorsAtTheFirstVisibleTextRow() {
        val items = listOf(
            ArticleHeaderItem("header", testHeader(), firstTokenIndex = 0, lastTokenIndex = 0),
            ParagraphItem("p1", emptyList(), QuoteMeta.NONE, firstTokenIndex = 1, lastTokenIndex = 4),
            ParagraphItem("p2", emptyList(), QuoteMeta.NONE, firstTokenIndex = 5, lastTokenIndex = 9)
        )

        assertEquals(1, readerProgressPosition(items, listOf(0, 1, 2), atEnd = false))
        assertEquals(5, readerProgressPosition(items, listOf(2), atEnd = false))
        assertEquals(9, readerProgressPosition(items, listOf(1, 2), atEnd = true))
        assertEquals(0, readerProgressPosition(items, emptyList(), atEnd = false))
        assertEquals(0, readerProgressPosition(emptyList(), listOf(0), atEnd = false))
    }

    @Test
    fun setMotionCuesModePersistsAndUpdatesState() = runTest(dispatcher) {
        seedPayload()
        start()
        awaitState { it.load is ReaderLoad.Ready }
        assertEquals(MotionCuesMode.AUTOMATIC, viewModel.state.value.motionCuesMode)

        viewModel.setMotionCuesMode(MotionCuesMode.ON)
        assertEquals(MotionCuesMode.ON, awaitState { it.motionCuesMode == MotionCuesMode.ON }.motionCuesMode)
        assertEquals(MotionCuesMode.ON, devicePrefs.current().motionCuesMode)

        viewModel.setMotionCuesMode(MotionCuesMode.OFF)
        assertEquals(MotionCuesMode.OFF, awaitState { it.motionCuesMode == MotionCuesMode.OFF }.motionCuesMode)
        assertEquals(MotionCuesMode.OFF, devicePrefs.current().motionCuesMode)

        viewModel.setMotionCuesMode(MotionCuesMode.AUTOMATIC)
        assertEquals(
            MotionCuesMode.AUTOMATIC,
            awaitState { it.motionCuesMode == MotionCuesMode.AUTOMATIC }.motionCuesMode
        )
        assertEquals(MotionCuesMode.AUTOMATIC, devicePrefs.current().motionCuesMode)
    }

    private fun TestScope.start(): ReaderViewModel {
        viewModel = ReaderViewModel(
            savedStateHandle = SavedStateHandle(mapOf(ReaderViewModel.ARTICLE_ID_ARG to ARTICLE_ID)),
            articleRepository = articleRepository,
            vocabRepository = vocabRepository,
            settingsRepository = settingsRepository,
            devicePrefsStore = devicePrefs,
            networkMonitor = networkMonitor,
            syncEngine = syncEngine,
            authStore = harness.authStore,
            localProviders = localProviders,
            telemetry = SentryReporter(TelemetryConfig.disabled(), NoOpTelemetrySink)
        )
        backgroundScope.launch { viewModel.state.collect { } }
        backgroundScope.launch { viewModel.overlays.collect { } }
        return viewModel
    }

    private suspend fun seedPayload(sentences: List<SentenceTranslation>? = null) {
        database.articleMetaDao().upsert(
            articleMetaEntity(
                ARTICLE_ID,
                status = ArticleStatus.ENRICHED,
                enrichedAt = TIMESTAMP,
                enrichmentVersion = 1
            )
        )
        database.articlePayloadDao().upsert(
            if (sentences == null) payloadEntity() else payloadEntity(sentences = sentences)
        )
    }

    private suspend fun seedRawPayload(status: String) {
        database.articleMetaDao().upsert(articleMetaEntity(ARTICLE_ID, status = status))
        database.articlePayloadDao().upsert(rawPayloadEntity(status))
    }

    private fun rawPayloadEntity(status: String): ArticlePayloadEntity =
        payloadEntity().copy(status = status, enrichment = null, enrichmentCoverage = 0.0)

    private suspend fun createLocalProvider() {
        localProviders.create(
            LlmProviderCreateRequest(
                name = "Local",
                baseUrl = "http://localhost:11434/v1",
                model = "llama3",
                forceJsonObject = false,
                apiKey = null
            )
        )
    }

    private suspend fun seedVocabWord(lemma: String, translation: String) {
        database.vocabDao().upsert(
            VocabEntryEntity(
                entryKey = "word:ru:$lemma",
                kind = LookupKind.WORD,
                lemma = lemma,
                targetLang = "ru",
                surfaceForms = listOf(lemma),
                count = 2,
                firstSeen = TIMESTAMP,
                lastSeen = TIMESTAMP,
                latestTranslation = translation,
                latestCefrLevel = "A2",
                latestPhraseType = null,
                latestContext = "A context.",
                latestArticleId = ARTICLE_ID,
                latestArticleTitle = "A fox",
                latestSource = "tap",
                updatedAt = TIMESTAMP
            )
        )
    }

    private fun payloadEntity(sentences: List<SentenceTranslation> = defaultSentences()): ArticlePayloadEntity {
        val tokens = wordTokens(ARTICLE_TEXT)
        return ArticlePayloadEntity(
            id = ARTICLE_ID,
            status = ArticleStatus.ENRICHED,
            title = "A fox",
            author = "",
            lang = "en",
            originalText = ARTICLE_TEXT,
            contentFormat = "plain",
            sourceType = "article",
            summary = "",
            tokens = tokens,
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
                        text = "jumps over",
                        translation = "перепрыгивает"
                    )
                ),
                sentences = sentences
            ),
            enrichmentVersion = 1,
            enrichmentCoverage = 1.0,
            llmModel = "gpt-4o-mini",
            progressStage = "",
            syncedUpdatedAt = TIMESTAMP
        )
    }

    private fun defaultSentences(): List<SentenceTranslation> = listOf(
        SentenceTranslation(
            startIndex = 0,
            endIndex = wordTokens(ARTICLE_TEXT).lastIndex,
            translation = "Лиса прыгает через ленивую собаку."
        )
    )

    private fun TestScope.awaitMenu(): ReaderSentenceMenu = checkNotNull(awaitOverlays { it.menu != null }.menu)

    private fun TestScope.awaitPopover(predicate: (ReaderPopover) -> Boolean): ReaderPopover =
        checkNotNull(awaitOverlays { it.popover?.let(predicate) == true }.popover)

    private fun TestScope.awaitState(predicate: (ReaderUiState) -> Boolean): ReaderUiState =
        awaitEventually({ viewModel.state.value }, predicate)

    private fun TestScope.awaitOverlays(predicate: (ReaderOverlays) -> Boolean): ReaderOverlays =
        awaitEventually({ viewModel.overlays.value }, predicate)

    private suspend fun TestScope.awaitProgress(predicate: (Progress?) -> Boolean) =
        awaitSuspending({ database.progressDao().getById(ARTICLE_ID)?.toModel() }, predicate)

    private suspend fun TestScope.awaitStatus(status: String) = awaitSuspending(
        { database.articleMetaDao().getById(ARTICLE_ID)?.status },
        { it == status }
    )

    private suspend fun TestScope.awaitOutbox(
        kind: OutboxKind,
        predicate: (List<OutboxEntity>) -> Boolean
    ): List<OutboxEntity> = awaitSuspending({ database.outboxDao().getByKind(kind) }, predicate)

    private fun <T> TestScope.awaitEventually(read: () -> T, predicate: (T) -> Boolean): T {
        val deadline = System.currentTimeMillis() + AWAIT_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            runCurrent()
            read().takeIf(predicate)?.let { return it }
            Thread.sleep(AWAIT_POLL_MS)
        }
        throw AssertionError("condition was not reached in time; last=${read()}")
    }

    /**
     * Ticks the poll clock until the mocked server receives a request.
     *
     * The poll loop starts on the test scheduler, so how many intervals it needs
     * before it reaches the server depends on when its coroutine first ran.
     */
    private fun TestScope.awaitRequest(): RecordedRequest {
        val deadline = System.currentTimeMillis() + AWAIT_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (harness.server.requestCount > 0) return harness.takeRequest()
            advanceTimeBy(POLL_INTERVAL_MS)
            runCurrent()
        }
        throw AssertionError("no request reached the server")
    }

    private suspend fun <T> TestScope.awaitSuspending(read: suspend () -> T, predicate: (T) -> Boolean): T {
        val deadline = System.currentTimeMillis() + AWAIT_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            runCurrent()
            read().takeIf(predicate)?.let { return it }
            Thread.sleep(AWAIT_POLL_MS)
        }
        throw AssertionError("condition was not reached in time")
    }

    private fun processingJson(stage: String, coverage: Double): String = """
        {
          "id": "$ARTICLE_ID", "status": "enriching", "title": "A fox", "author": "", "lang": "en",
          "original_text": "$ARTICLE_TEXT", "tokens": null, "enrichment_version": 1,
          "enrichment_coverage": $coverage, "progress_stage": "$stage"
        }
    """.trimIndent()

    private fun enrichedJson(): String = """
        {
          "id": "$ARTICLE_ID", "status": "enriched", "title": "A fox", "author": "", "lang": "en",
          "original_text": "$ARTICLE_TEXT", "tokens": null, "enrichment_version": 1,
          "enrichment_coverage": 1, "progress_stage": ""
        }
    """.trimIndent()

    private companion object {
        const val ARTICLE_ID = "a1"
        const val ARTICLE_TEXT = "The resilient fox jumps over the lazy dog."
        const val TIMESTAMP = "2026-01-01T00:00:00Z"
        const val PROGRESS_DEBOUNCE_MS = 2_000L
        const val POLL_INTERVAL_MS = 4_000L
        const val AWAIT_TIMEOUT_MS = 10_000L
        const val AWAIT_POLL_MS = 5L
    }
}

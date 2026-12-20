package ru.tinyops.deepreader.ui.library

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.core.library.LibraryFilter
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.model.MarkdownBudget
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.data.audio.AudioChunkSpec
import ru.tinyops.deepreader.data.audio.VideoProbeMetadata
import ru.tinyops.deepreader.data.audio.YoutubeAudioExtractor
import ru.tinyops.deepreader.data.audio.YtDlpUpdateResult
import ru.tinyops.deepreader.data.db.ArticleMetaEntity
import ru.tinyops.deepreader.data.db.MarkdownUsageEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.db.ProgressEntity
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.db.TranscriptionJobEntity
import ru.tinyops.deepreader.data.db.TranscriptionJobStatus
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAudioConfigStore
import ru.tinyops.deepreader.data.prefs.EncryptedProviderSecretsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedAudioConfigDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedProviderSecretsDataStore
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.repo.OutboxWriter
import ru.tinyops.deepreader.data.repo.TranscriptionRepository
import ru.tinyops.deepreader.data.sync.FakeLocalPipelineScheduler
import ru.tinyops.deepreader.data.sync.FakeNetworkMonitor
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.PassThroughCipher
import ru.tinyops.deepreader.data.sync.SyncHarness
import ru.tinyops.deepreader.data.sync.SyncStatus
import ru.tinyops.deepreader.data.sync.SyncStatusMonitor
import ru.tinyops.deepreader.data.sync.articleMetaEntity
import ru.tinyops.deepreader.data.sync.articlePayloadEntity
import ru.tinyops.deepreader.data.sync.configJson
import ru.tinyops.deepreader.telemetry.NoOpTelemetrySink
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryConfig
import ru.tinyops.deepreader.ui.components.MarkdownBudgetLevel

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness
    private lateinit var network: FakeNetworkMonitor
    private lateinit var scope: CoroutineScope
    private lateinit var viewModel: LibraryViewModel
    private lateinit var scheduler: FakeLocalPipelineScheduler
    private lateinit var devicePrefs: DevicePrefsStore
    private lateinit var localProviders: LocalLlmProviderStore
    private lateinit var audioConfigStore: EncryptedAudioConfigStore

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        harness = SyncHarness(File(tempFolder.root, "library"))
        network = FakeNetworkMonitor(online = true)
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        scheduler = FakeLocalPipelineScheduler()
        devicePrefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device.preferences_pb"), scope)
        )
        audioConfigStore = EncryptedAudioConfigStore(
            createEncryptedAudioConfigDataStore(File(tempFolder.root, "audio.pb"), PassThroughCipher, scope)
        )
        localProviders = LocalLlmProviderStore(
            harness.database.localProviderDao(),
            EncryptedProviderSecretsStore(
                createEncryptedProviderSecretsDataStore(File(tempFolder.root, "secrets.enc"), PassThroughCipher, scope)
            )
        )
        val monitor = SyncStatusMonitor(
            networkMonitor = network,
            syncEngine = harness.engine,
            outboxDao = harness.database.outboxDao(),
            scope = scope
        )
        val repository = ArticleRepository(
            database = harness.database,
            api = harness.api,
            outboxWriter = OutboxWriter(harness.database, FakeSyncWorkScheduler()),
            authStore = harness.authStore,
            devicePrefs = devicePrefs,
            localPipelineScheduler = scheduler
        )
        viewModel = LibraryViewModel(
            articles = repository,
            database = harness.database,
            syncStatusMonitor = monitor,
            syncEngine = harness.engine,
            api = harness.api,
            authStore = harness.authStore,
            localProviders = localProviders,
            localPipeline = scheduler,
            devicePrefsStore = devicePrefs,
            transcriptionRepository = TranscriptionRepository(
                context = ApplicationProvider.getApplicationContext<Context>(),
                database = harness.database,
                extractor = NoopTranscriptionExtractor(),
                audioConfigStore = audioConfigStore
            ),
            audioConfigStore = audioConfigStore,
            telemetry = SentryReporter(TelemetryConfig.disabled(), NoOpTelemetrySink)
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        harness.close()
    }

    @Test
    fun sortsProcessingThenPinnedThenUnreadThenRead() = runBlocking {
        insert("read", createdAt = "2026-01-01T00:00:00Z")
        insert("unread", createdAt = "2026-01-02T00:00:00Z")
        insert("pinned", createdAt = "2026-01-03T00:00:00Z", pinned = true)
        insert("processing", createdAt = "2026-01-04T00:00:00Z", status = ArticleStatus.ENRICHING)
        setProgress("read", position = 2, isRead = true)
        setProgress("unread", position = 4, isRead = false)

        val state = awaitState { it.items.size == 4 && !it.initialLoading }

        assertEquals(listOf("processing", "pinned", "unread", "read"), state.items.map { it.article.id })
        assertEquals(30, state.items.last().progressPercent)
        assertEquals(50, state.items[2].progressPercent)
        assertTrue(state.items.last().isRead)
        assertFalse(state.items[2].isRead)
    }

    @Test
    fun hidesTheFilterUntilTheLibraryHoldsADiscussion() = runBlocking {
        insert("article", createdAt = "2026-01-01T00:00:00Z")
        awaitState { it.items.size == 1 }

        assertFalse(awaitState { it.items.size == 1 }.hasDiscussions)
        viewModel.selectFilter(LibraryFilter.DISCUSSIONS)
        assertEquals(LibraryFilter.ALL, awaitState { true }.filter)

        insert("thread", createdAt = "2026-01-02T00:00:00Z", sourceType = SourceType.COMMENTS)
        val discussions = awaitState { it.hasDiscussions && it.filter == LibraryFilter.DISCUSSIONS }
        assertEquals(listOf("thread"), discussions.items.map { it.article.id })

        viewModel.selectFilter(LibraryFilter.ALL)
        val all = awaitState { it.filter == LibraryFilter.ALL && it.items.size == 2 }
        assertEquals(listOf("thread", "article"), all.items.map { it.article.id })

        viewModel.selectFilter(LibraryFilter.ARTICLES)
        val articles = awaitState { it.filter == LibraryFilter.ARTICLES }
        assertEquals(listOf("article"), articles.items.map { it.article.id })
    }

    @Test
    fun searchesRoomTitlesInEitherModeWithoutCallingTheServer() = runBlocking {
        network.isOnline.value = false
        insert("video", "2026-01-02T00:00:00Z", sourceType = SourceType.AUDIO) { it.copy(title = "Japanese grammar") }
        insert("article", "2026-01-01T00:00:00Z", pinned = true) { it.copy(title = "Learning Japanese") }
        insert("processing", "2026-01-03T00:00:00Z", status = ArticleStatus.ENRICHING) { it.copy(title = "Japanese") }
        insert("failed", "2026-01-04T00:00:00Z", status = ArticleStatus.ENRICH_FAILED) { it.copy(title = "Japanese") }
        insert("other", "2026-01-05T00:00:00Z") { it.copy(title = "Other languages", summary = "Japanese") }
        viewModel.addUrlNow("https://example.com/japanese")
        harness.database.transcriptionJobDao().upsert(
            transcriptionJob("job-1", TranscriptionJobStatus.QUEUED).copy(title = "Japanese video")
        )
        awaitState { it.pendingItems.size == 1 && it.transcriptionJobs.size == 1 && it.items.size == 5 }

        viewModel.setTitleQuery("  JAPANESE ")
        val results = awaitState { it.searchingTitles }
        assertEquals(listOf("article", "video"), results.items.map { it.article.id })
        assertFalse(results.items.any { it.isCachedOffline })
        assertTrue(results.pendingItems.isEmpty())
        assertTrue(results.transcriptionJobs.isEmpty())

        viewModel.selectFilter(LibraryFilter.VIDEOS)
        val videos = awaitState { it.searchingTitles && it.filter == LibraryFilter.VIDEOS }
        assertEquals(listOf("video"), videos.items.map { it.article.id })
        harness.authStore.setMode(AppMode.LOCAL)
        val standalone = awaitState { it.searchingTitles && it.mode == AppMode.LOCAL }
        assertEquals(listOf("video"), standalone.items.map { it.article.id })

        viewModel.setTitleQuery("  ")
        val cleared = awaitState { !it.searchingTitles }
        assertEquals(listOf("video"), cleared.items.map { it.article.id })
        assertEquals(1, cleared.transcriptionJobs.size)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun pinsOptimisticallyWhileOffline() = runBlocking {
        network.isOnline.value = false
        insert("a", createdAt = "2026-01-01T00:00:00Z")
        awaitState { it.items.size == 1 }

        viewModel.setPinnedNow("a", pinned = true)

        assertTrue(harness.database.articleMetaDao().getById("a")?.pinned == true)
        assertEquals(listOf(OutboxKind.PIN), queuedKinds())
        assertEquals(
            true,
            (OutboxPayloads.decode(harness.database.outboxDao().getAll().single().payloadJson) as OutboxPayload.Pin)
                .pinned
        )
        val state = awaitState { it.items.single().article.pinned }
        assertEquals(SyncStatus.Offline, state.syncStatus)
    }

    @Test
    fun deletesOptimisticallyWhileOffline() = runBlocking {
        network.isOnline.value = false
        insert("a", createdAt = "2026-01-01T00:00:00Z")
        awaitState { it.items.size == 1 }

        viewModel.deleteArticleNow("a")

        assertNull(harness.database.articleMetaDao().getById("a"))
        assertEquals(listOf(OutboxKind.DELETE_ARTICLE), queuedKinds())
        val state = awaitState { it.items.isEmpty() }
        assertEquals(0, state.totalCount)
    }

    @Test
    fun queuesUrlAndTextAddsWhileOffline() = runBlocking {
        network.isOnline.value = false

        viewModel.addUrlNow("  https://example.com/post  ")
        viewModel.addTextNow(text = "  body  ", title = " T ", url = " https://example.com ")

        val queued = harness.database.outboxDao().getAll().map { OutboxPayloads.decode(it.payloadJson) }
        assertEquals(OutboxKind.ADD_ARTICLE, harness.database.outboxDao().getAll()[0].kind)
        assertEquals("https://example.com/post", (queued[0] as OutboxPayload.AddArticle).url)
        val text = queued[1] as OutboxPayload.AddText
        assertEquals("body", text.text)
        assertEquals("T", text.title)
        assertEquals("https://example.com", text.url)
    }

    @Test
    fun ignoresAnEmptyAddSubmission() = runBlocking {
        viewModel.addUrlNow("   ")
        viewModel.addTextNow(text = "  ", title = "T", url = "")

        assertTrue(harness.database.outboxDao().getAll().isEmpty())
    }

    @Test
    fun computesBudgetBannerThresholds() = runBlocking {
        setBudget(remaining = 6, threshold = 5)
        var state = awaitState { it.budget.remaining == 6 }
        assertEquals(MarkdownBudgetLevel.HIDDEN, state.budget.level)
        assertFalse(state.budgetBannerVisible)

        setBudget(remaining = 5, threshold = 5)
        state = awaitState { it.budget.level == MarkdownBudgetLevel.WARNING }
        assertTrue(state.budgetBannerVisible)

        setBudget(remaining = 0, threshold = 5)
        state = awaitState { it.budget.level == MarkdownBudgetLevel.EXHAUSTED }
        assertTrue(state.budgetBannerVisible)

        setBudget(remaining = 3, threshold = 0)
        state = awaitState { it.budget.remaining == 3 }
        assertEquals(MarkdownBudgetLevel.HIDDEN, state.budget.level)
        assertFalse(state.budgetBannerVisible)

        setBudget(remaining = 3, threshold = 5, enabled = false)
        state = awaitState { !it.budget.enabled }
        assertEquals(MarkdownBudgetLevel.HIDDEN, state.budget.level)
        assertFalse(state.budgetBannerVisible)
    }

    @Test
    fun dismissalSticksUntilTheBudgetDropsFurther() = runBlocking {
        setBudget(remaining = 5, threshold = 5)
        awaitState { it.budgetBannerVisible }
        viewModel.dismissBudgetBannerNow()
        assertFalse(awaitState { !it.budgetBannerVisible }.budgetBannerVisible)

        setBudget(remaining = 3, threshold = 5)
        assertTrue(awaitState { it.budget.remaining == 3 }.budgetBannerVisible)
    }

    @Test
    fun marksCachedBodiesAndAllowsReadingRawCachedText() = runBlocking {
        insert("cached", createdAt = "2026-01-03T00:00:00Z")
        insert("raw", createdAt = "2026-01-02T00:00:00Z", status = ArticleStatus.FETCHED)
        insert("remote", createdAt = "2026-01-01T00:00:00Z")
        harness.database.articlePayloadDao().upsert(articlePayloadEntity("cached"))
        harness.database.articlePayloadDao().upsert(articlePayloadEntity("raw"))

        val state = awaitState {
            it.items.size == 3 && it.items.any { item -> item.article.id == "cached" && item.isCachedOffline }
        }

        val byId = state.items.associateBy { it.article.id }
        assertTrue(byId.getValue("cached").isCachedOffline)
        assertFalse(byId.getValue("cached").canReadRaw)
        assertTrue(byId.getValue("raw").isCachedOffline)
        assertTrue(byId.getValue("raw").canReadRaw)
        assertFalse(byId.getValue("remote").isCachedOffline)
        assertFalse(byId.getValue("remote").canReadRaw)
    }

    @Test
    fun projectsQueuedAddsAsPendingCardsAndCancelsThem() = runBlocking {
        network.isOnline.value = false

        viewModel.addUrlNow("https://example.com/post")
        viewModel.addTextNow(text = "A pasted body", title = "Pasted", url = "")

        val state = awaitState { it.pendingItems.size == 2 }
        assertEquals("https://example.com/post", state.pendingItems[0].url)
        assertEquals("https://example.com/post", state.pendingItems[0].preview)
        assertEquals("Pasted", state.pendingItems[1].title)
        assertEquals("A pasted body", state.pendingItems[1].preview)

        viewModel.cancelPendingAddNow(state.pendingItems[0].outboxId)

        val remaining = awaitState { it.pendingItems.size == 1 }
        assertEquals("Pasted", remaining.pendingItems.single().title)
        assertEquals(listOf(OutboxKind.ADD_TEXT), queuedKinds())
    }

    @Test
    fun hidesQueuedAddsUnderTheDiscussionFilter() = runBlocking {
        insert("thread", createdAt = "2026-01-01T00:00:00Z", sourceType = SourceType.COMMENTS)
        viewModel.addUrlNow("https://example.com/post")
        awaitState { it.pendingItems.size == 1 }

        viewModel.selectFilter(LibraryFilter.DISCUSSIONS)

        val state = awaitState { it.filter == LibraryFilter.DISCUSSIONS }
        assertTrue(state.pendingItems.isEmpty())
        assertEquals(listOf("thread"), state.items.map { it.article.id })
    }

    @Test
    fun loadsTheRawResponseOnlineAndReportsOffline() = runBlocking {
        harness.enqueue(
            """{"id":"a","status":"enrich_failed","error":"decode failed","raw":"{broken}"}"""
        )
        val ready = viewModel.loadRawResponse("a")
        assertTrue(ready is RawResponseResult.Ready)
        assertEquals("{broken}", (ready as RawResponseResult.Ready).response.raw)

        harness.server.shutdown()
        assertEquals(RawResponseResult.Offline, viewModel.loadRawResponse("a"))
    }

    @Test
    fun readsTheStoredRawFailureBeforeTheServer() = runBlocking {
        insert("a", createdAt = "2026-01-01T00:00:00Z", status = ArticleStatus.ENRICH_FAILED)
        harness.database.articleMetaDao().updateRawResponse("a", error = "decode failed", rawResponse = "{broken}")

        val result = viewModel.loadRawResponse("a")

        assertTrue(result is RawResponseResult.Ready)
        val response = (result as RawResponseResult.Ready).response
        assertEquals("decode failed", response.error)
        assertEquals("{broken}", response.raw)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun cachesTheFetchedRawBodyForLaterOfflineReads() = runBlocking {
        insert("a", createdAt = "2026-01-01T00:00:00Z", status = ArticleStatus.ENRICH_FAILED)
        harness.enqueue("""{"id":"a","status":"enrich_failed","error":"decode failed","raw":"{broken}"}""")

        val first = viewModel.loadRawResponse("a")
        assertTrue(first is RawResponseResult.Ready)
        assertEquals(1, harness.server.requestCount)
        assertEquals("{broken}", harness.database.articleMetaDao().getById("a")?.rawResponse)

        harness.server.shutdown()

        val second = viewModel.loadRawResponse("a")
        assertTrue(second is RawResponseResult.Ready)
        assertEquals("{broken}", (second as RawResponseResult.Ready).response.raw)
    }

    @Test
    fun aLocalFailureOpensWithoutTheNetwork() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        insert("a", createdAt = "2026-01-01T00:00:00Z", status = ArticleStatus.FETCH_FAILED)
        harness.database.articleMetaDao().updateRawResponse("a", error = "blocked", rawResponse = "")

        val result = viewModel.loadRawResponse("a")

        assertTrue(result is RawResponseResult.Ready)
        assertEquals("blocked", (result as RawResponseResult.Ready).response.error)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun localModeShowsTheProviderHintAndWakesThePipelineOnRefresh() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)

        val state = awaitState { it.mode == AppMode.LOCAL }
        assertFalse(state.hasActiveLocalProvider)
        assertEquals(
            LocalLibraryStatus.NoProvider,
            localLibraryStatus(state.hasActiveLocalProvider, state.localPipelineActive, state.localQueuedCount, true)
        )

        viewModel.refreshNow()

        assertEquals(1, scheduler.pipelineRequests)
        assertEquals(1, scheduler.translationRequests)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun localStatusSwitchesBetweenProcessingAndQueued() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        createLocalProvider()
        insert("queued", createdAt = "2026-01-01T00:00:00Z", status = ArticleStatus.QUEUED)

        val processing = awaitState { it.localQueuedCount == 1 && it.hasActiveLocalProvider }
        assertEquals(
            LocalLibraryStatus.Processing(1),
            localLibraryStatus(processing.hasActiveLocalProvider, processing.localPipelineActive, 1, true)
        )

        network.isOnline.value = false
        val offline = awaitState { it.syncStatus == SyncStatus.Offline }
        assertEquals(
            LocalLibraryStatus.Queued(1),
            localLibraryStatus(offline.hasActiveLocalProvider, offline.localPipelineActive, 1, false)
        )

        scheduler.isPipelineRunning.value = true
        val running = awaitState { it.localPipelineActive }
        assertEquals(
            LocalLibraryStatus.Processing(1),
            localLibraryStatus(running.hasActiveLocalProvider, running.localPipelineActive, 1, false)
        )
    }

    @Test
    fun localBudgetComesFromRoomUsageAndTheDeviceLimit() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        devicePrefs.setLocalMarkdownNewEnabled(true)
        devicePrefs.setLocalMarkdownDailyLimit(10)
        harness.database.markdownUsageDao().upsert(MarkdownUsageEntity(todayUtcDay(), unitsUsed = 8))

        val state = awaitState { it.budget.dailyLimit == 10 && it.budget.remaining == 2 }

        assertEquals(MarkdownBudgetLevel.WARNING, state.budget.level)
        assertTrue(state.budgetBannerVisible)

        devicePrefs.setLocalMarkdownNewEnabled(false)
        val disabled = awaitState { !it.budget.enabled }
        assertEquals(MarkdownBudgetLevel.HIDDEN, disabled.budget.level)
        assertFalse(disabled.budgetBannerVisible)
    }

    @Test
    fun surfacesVideoArticlesAndOffersTheVideoFilter() = runBlocking {
        insert("article", createdAt = "2026-01-01T00:00:00Z")
        insert("video", createdAt = "2026-01-02T00:00:00Z", sourceType = SourceType.AUDIO)

        val state = awaitState { it.hasVideo && it.items.size == 2 }
        assertFalse(state.hasDiscussions)
        assertEquals(
            listOf(LibraryFilter.ALL, LibraryFilter.ARTICLES, LibraryFilter.VIDEOS),
            availableLibraryFilters(hasDiscussions = false, hasVideo = true)
        )

        viewModel.selectFilter(LibraryFilter.VIDEOS)
        val videos = awaitState { it.filter == LibraryFilter.VIDEOS }
        assertEquals(listOf("video"), videos.items.map { it.article.id })
    }

    @Test
    fun resetsTheVideoFilterWhenTheLastVideoArticleIsRemoved() = runBlocking {
        insert("video", createdAt = "2026-01-02T00:00:00Z", sourceType = SourceType.AUDIO)
        awaitState { it.hasVideo }

        viewModel.selectFilter(LibraryFilter.VIDEOS)
        assertEquals(LibraryFilter.VIDEOS, awaitState { it.filter == LibraryFilter.VIDEOS }.filter)

        viewModel.deleteArticleNow("video")

        val state = awaitState { !it.hasVideo && it.filter == LibraryFilter.ALL }
        assertTrue(state.items.isEmpty())
    }

    @Test
    fun offersEveryContentTypeFilterWhenAllArePresent() = runBlocking {
        insert("article", createdAt = "2026-01-01T00:00:00Z")
        insert("thread", createdAt = "2026-01-02T00:00:00Z", sourceType = SourceType.COMMENTS)
        insert("video", createdAt = "2026-01-03T00:00:00Z", sourceType = SourceType.AUDIO)

        val state = awaitState { it.hasDiscussions && it.hasVideo }

        assertEquals(
            listOf(
                LibraryFilter.ALL,
                LibraryFilter.ARTICLES,
                LibraryFilter.DISCUSSIONS,
                LibraryFilter.VIDEOS
            ),
            availableLibraryFilters(state.hasDiscussions, state.hasVideo)
        )
    }

    @Test
    fun surfacesTranscriptionJobsWithTheLibraryState() = runBlocking {
        harness.database.transcriptionJobDao().upsert(transcriptionJob("job-1", TranscriptionJobStatus.QUEUED))

        val state = awaitState { it.transcriptionJobs.size == 1 }

        assertEquals("job-1", state.transcriptionJobs.single().id)
        assertEquals("Video title", state.transcriptionJobs.single().title)
        assertEquals(0, state.totalCount)
    }

    @Test
    fun enqueuesYouTubeLinksForTranscription() = runBlocking {
        viewModel.addYouTubeNow("https://youtu.be/dQw4w9WgXcQ")

        val job = awaitState { it.transcriptionJobs.size == 1 }.transcriptionJobs.single()

        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", job.sourceUrl)
        assertEquals("dQw4w9WgXcQ", job.videoId)
        assertEquals(TranscriptionJobStatus.QUEUED, job.status)
    }

    @Test
    fun ignoresAnEmptyYouTubeSubmission() = runBlocking {
        viewModel.addYouTubeNow("   ")

        assertTrue(harness.database.transcriptionJobDao().getAll().isEmpty())
    }

    @Test
    fun retriesAndDismissesTranscriptionJobs() = runBlocking {
        harness.database.transcriptionJobDao().upsert(transcriptionJob("job-1", TranscriptionJobStatus.FAILED))
        awaitState { it.transcriptionJobs.size == 1 }

        viewModel.retryTranscriptionNow("job-1")

        val retried = awaitState { it.transcriptionJobs.single().status == TranscriptionJobStatus.QUEUED }
        assertEquals("", retried.transcriptionJobs.single().error)

        viewModel.dismissTranscriptionNow("job-1")

        assertTrue(awaitState { it.transcriptionJobs.isEmpty() }.transcriptionJobs.isEmpty())
    }

    @Test
    fun filtersTranscriptionJobsToAllAndVideoTabsOnly() = runBlocking {
        insert("article", createdAt = "2026-01-01T00:00:00Z")
        insert("thread", createdAt = "2026-01-02T00:00:00Z", sourceType = SourceType.COMMENTS)
        insert("video", createdAt = "2026-01-03T00:00:00Z", sourceType = SourceType.AUDIO)
        harness.database.transcriptionJobDao().upsert(transcriptionJob("job-1", TranscriptionJobStatus.QUEUED))

        assertEquals(1, awaitState { it.transcriptionJobs.size == 1 }.transcriptionJobs.size)

        viewModel.selectFilter(LibraryFilter.ARTICLES)
        assertTrue(awaitState { it.filter == LibraryFilter.ARTICLES }.transcriptionJobs.isEmpty())

        viewModel.selectFilter(LibraryFilter.DISCUSSIONS)
        assertTrue(awaitState { it.filter == LibraryFilter.DISCUSSIONS }.transcriptionJobs.isEmpty())

        viewModel.selectFilter(LibraryFilter.VIDEOS)
        assertEquals(1, awaitState { it.filter == LibraryFilter.VIDEOS }.transcriptionJobs.size)
    }

    @Test
    fun reportsWhetherTheAudioProviderIsConfigured() = runBlocking {
        assertFalse(awaitState { !it.initialLoading }.isAudioConfigured)

        audioConfigStore.update { it.copy(apiKey = "sk-audio-key") }
        assertTrue(awaitState { it.isAudioConfigured }.isAudioConfigured)

        audioConfigStore.update { it.copy(model = "") }
        assertFalse(awaitState { !it.isAudioConfigured }.isAudioConfigured)
    }

    private suspend fun insert(
        id: String,
        createdAt: String,
        status: String = ArticleStatus.ENRICHED,
        pinned: Boolean = false,
        sourceType: String = SourceType.ARTICLE,
        tokenCount: Int = 10,
        customize: (ArticleMetaEntity) -> ArticleMetaEntity = { it }
    ) {
        val meta = articleMetaEntity(id = id, status = status, pinned = pinned).copy(
            createdAt = createdAt,
            sourceType = sourceType,
            tokenCount = tokenCount
        )
        harness.database.articleMetaDao().upsert(customize(meta))
    }

    private suspend fun setProgress(articleId: String, position: Int, isRead: Boolean) {
        harness.database.progressDao().upsert(
            ProgressEntity(
                articleId = articleId,
                position = position,
                isRead = isRead,
                updatedAt = "2099-01-01T00:00:00Z"
            )
        )
    }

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

    private fun todayUtcDay(): String = LocalDate.now(ZoneOffset.UTC).toString()

    private suspend fun setBudget(remaining: Int, threshold: Int, enabled: Boolean = true) {
        harness.database.syncStateDao().upsert(
            SyncStateEntity(
                settings = settings(threshold),
                markdownBudget = MarkdownBudget(
                    enabled = enabled,
                    dailyLimit = 500,
                    costPerArticle = 1,
                    unitsUsed = 500 - remaining,
                    unitsRemaining = remaining,
                    articlesRemaining = remaining
                ),
                lastSyncedAt = "2026-08-01T00:00:00Z"
            )
        )
    }

    @Test
    fun syncProcessingUpdatesProcessingArticlesInServerMode() = runBlocking {
        insert("a1", createdAt = "2026-01-01T00:00:00Z", status = ArticleStatus.ENRICHING)

        val before = awaitState { it.items.size == 1 && !it.initialLoading }
        assertTrue(before.hasProcessingArticles)

        harness.enqueue(
            configJson(
                articles = """
                    [
                      {
                        "id": "a1",
                        "source_url": "https://example.com/a1",
                        "title": "Title a1",
                        "author": "",
                        "source_domain": "example.com",
                        "source_type": "article",
                        "status": "enriched",
                        "pinned": false,
                        "created_at": "2026-01-01T00:00:00Z",
                        "enrichment_version": 3,
                        "token_count": 420,
                        "enrichment_coverage": 0.98,
                        "progress_stage": ""
                      }
                    ]
                """.trimIndent()
            )
        )
        // Prefetch for the newly enriched article expects a response; 404 stops it immediately.
        harness.enqueue("{}", code = 404)

        viewModel.syncProcessing()

        val after = awaitState { it.items.firstOrNull()?.article?.status == ArticleStatus.ENRICHED }
        assertFalse(after.hasProcessingArticles)
        assertFalse(after.refreshing)
    }

    private fun settings(threshold: Int): Settings = Settings(
        cefrLevel = "B1",
        targetLanguage = "ru",
        llmModel = "gpt-4o-mini",
        minDifficultyToHighlight = "B2",
        markdownWarnThreshold = threshold,
        enrichmentPrompt = "",
        summaryPrompt = "",
        normalizePrompt = "",
        translatePrompt = "",
        botWallSignatures = "",
        chunkTokens = 400,
        fontSize = "m",
        lineHeight = "normal",
        vocabAssist = true,
        skipSummary = false,
        publicPageTtlHours = 72,
        updatedAt = "2026-08-01T00:00:00Z"
    )

    private suspend fun queuedKinds(): List<OutboxKind> = harness.database.outboxDao().getAll().map { it.kind }

    private fun transcriptionJob(id: String, status: String): TranscriptionJobEntity = TranscriptionJobEntity(
        id = id,
        videoId = "dQw4w9WgXcQ",
        sourceUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
        title = "Video title",
        author = "Channel",
        durationSeconds = 120,
        status = status,
        progressStage = "",
        progressPercent = null,
        error = if (status == TranscriptionJobStatus.FAILED) "Download failed" else "",
        chaptersJson = "",
        chunksJson = "",
        completedChunksJson = "",
        workId = "work-$id",
        createdAt = "2026-01-01T00:00:00Z",
        updatedAt = "2026-01-01T00:00:00Z"
    )

    private suspend fun awaitState(predicate: (LibraryUiState) -> Boolean): LibraryUiState =
        withTimeout(TIMEOUT_MILLIS) { viewModel.state.first(predicate) }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
    }
}

private class NoopTranscriptionExtractor : YoutubeAudioExtractor {
    override suspend fun probe(canonicalUrl: String, processId: String): VideoProbeMetadata =
        error("probe is not used here")

    override suspend fun downloadAudio(
        canonicalUrl: String,
        workDir: File,
        processId: String,
        onProgress: (percent: Int) -> Unit
    ): File = error("downloadAudio is not used here")

    override suspend fun normalizeAndSplit(
        rawAudioFile: File,
        workDir: File,
        durationSeconds: Int
    ): List<AudioChunkSpec> = error("normalizeAndSplit is not used here")

    override fun cancelProcess(processId: String) = Unit

    override suspend fun installedVersion(): String? = null

    override suspend fun updateYoutubeDl(): YtDlpUpdateResult = YtDlpUpdateResult.AlreadyUpToDate
}

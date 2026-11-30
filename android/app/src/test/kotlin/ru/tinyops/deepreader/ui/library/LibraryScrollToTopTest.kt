package ru.tinyops.deepreader.ui.library

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import app.cash.turbine.test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.data.audio.AudioChunkSpec
import ru.tinyops.deepreader.data.audio.VideoProbeMetadata
import ru.tinyops.deepreader.data.audio.YoutubeAudioExtractor
import ru.tinyops.deepreader.data.audio.YtDlpUpdateResult
import ru.tinyops.deepreader.data.db.TranscriptionJobEntity
import ru.tinyops.deepreader.data.db.TranscriptionJobStatus
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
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
import ru.tinyops.deepreader.data.sync.SyncStatusMonitor
import ru.tinyops.deepreader.telemetry.NoOpTelemetrySink
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryConfig

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryScrollToTopTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness
    private lateinit var scope: CoroutineScope
    private lateinit var viewModel: LibraryViewModel

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        harness = SyncHarness(File(tempFolder.root, "library-scroll"))
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val scheduler = FakeLocalPipelineScheduler()
        val devicePrefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device.preferences_pb"), scope)
        )
        val audioConfigStore = EncryptedAudioConfigStore(
            createEncryptedAudioConfigDataStore(File(tempFolder.root, "audio.pb"), PassThroughCipher, scope)
        )
        val localProviders = LocalLlmProviderStore(
            harness.database.localProviderDao(),
            EncryptedProviderSecretsStore(
                createEncryptedProviderSecretsDataStore(File(tempFolder.root, "secrets.enc"), PassThroughCipher, scope)
            )
        )
        val monitor = SyncStatusMonitor(
            networkMonitor = FakeNetworkMonitor(online = true),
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
                extractor = ScrollNoopExtractor(),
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
    fun emitsScrollToTopAfterAddingUrlTextOrYouTube() = runBlocking {
        viewModel.events.test {
            viewModel.addUrlNow("https://example.com/post")
            assertEquals(LibraryEvent.ScrollToTop, awaitItem())

            viewModel.addTextNow(text = "Body", title = "Title", url = "")
            assertEquals(LibraryEvent.ScrollToTop, awaitItem())

            viewModel.addYouTubeNow("https://youtu.be/dQw4w9WgXcQ")
            assertEquals(LibraryEvent.ScrollToTop, awaitItem())

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun doesNotEmitScrollToTopForBlankAdds() = runBlocking {
        viewModel.events.test {
            viewModel.addUrlNow("   ")
            viewModel.addTextNow(text = "   ", title = "Title", url = "")
            viewModel.addYouTubeNow("   ")

            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun firstLibraryItemKeyMatchesTopRenderedCardOrder() {
        val article = LibraryItem(
            article = ArticleMeta(
                id = "art-1",
                sourceUrl = "https://example.com/1",
                title = "Article",
                author = "",
                sourceDomain = "example.com",
                status = ArticleStatus.ENRICHED,
                pinned = false,
                createdAt = "2026-01-01T00:00:00Z",
                enrichedAt = null,
                enrichmentVersion = 1,
                tokenCount = 10,
                enrichmentCoverage = 1.0,
                summary = "",
                llmModel = "",
                progressStage = "",
                publicUrl = ""
            ),
            isRead = false,
            progressPercent = 0,
            isCachedOffline = false,
            canReadRaw = false
        )
        val pending = PendingItem(outboxId = 7L, url = "https://example.com/2", title = "", preview = "")
        val job = TranscriptionJobEntity(
            id = "job-1",
            videoId = "dQw4w9WgXcQ",
            sourceUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            title = "Video",
            author = "",
            durationSeconds = 60,
            status = TranscriptionJobStatus.QUEUED,
            progressStage = "",
            progressPercent = null,
            error = "",
            chaptersJson = "",
            chunksJson = "",
            completedChunksJson = "",
            workId = "",
            createdAt = "2026-01-01T00:00:00Z",
            updatedAt = "2026-01-01T00:00:00Z"
        )

        assertNull(firstLibraryItemKey(LibraryUiState()))
        assertEquals("art-1", firstLibraryItemKey(LibraryUiState(items = listOf(article))))
        assertEquals(
            "pending-7",
            firstLibraryItemKey(LibraryUiState(items = listOf(article), pendingItems = listOf(pending)))
        )
        assertEquals(
            "job-job-1",
            firstLibraryItemKey(
                LibraryUiState(items = listOf(article), pendingItems = listOf(pending), transcriptionJobs = listOf(job))
            )
        )
    }
}

private class ScrollNoopExtractor : YoutubeAudioExtractor {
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

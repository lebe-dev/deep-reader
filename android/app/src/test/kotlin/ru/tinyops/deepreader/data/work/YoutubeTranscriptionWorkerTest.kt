package ru.tinyops.deepreader.data.work

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.core.transcript.TranscriptSegment
import ru.tinyops.deepreader.core.transcript.VideoChapter
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.audio.AudioChunkSpec
import ru.tinyops.deepreader.data.audio.AudioExtractionException
import ru.tinyops.deepreader.data.audio.AudioTranscriptionClient
import ru.tinyops.deepreader.data.audio.TranscriptOutliner
import ru.tinyops.deepreader.data.audio.VideoProbeMetadata
import ru.tinyops.deepreader.data.audio.YoutubeAudioExtractor
import ru.tinyops.deepreader.data.audio.YtDlpUpdateResult
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.db.TranscriptionJobEntity
import ru.tinyops.deepreader.data.db.TranscriptionJobStatus
import ru.tinyops.deepreader.data.images.ArticleImageFetcher
import ru.tinyops.deepreader.data.images.ArticleImagePrefetcher
import ru.tinyops.deepreader.data.log.AppLog
import ru.tinyops.deepreader.data.log.LogLevel
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAudioConfigStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedAudioConfigDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedAuthDataStore
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.repo.OutboxWriter
import ru.tinyops.deepreader.data.repo.TranscriptionRepository
import ru.tinyops.deepreader.data.sync.FakeLocalPipelineScheduler
import ru.tinyops.deepreader.data.sync.FakeNetworkMonitor
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.PassThroughCipher
import ru.tinyops.deepreader.data.sync.RecordingSyncErrorReporter
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.telemetry.TelemetryArea
import ru.tinyops.deepreader.telemetry.TelemetrySink

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class YoutubeTranscriptionWorkerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: DeepReaderDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var authStore: EncryptedAuthStore
    private lateinit var configStore: EncryptedAudioConfigStore
    private lateinit var articleRepository: ArticleRepository
    private lateinit var outboxWriter: OutboxWriter
    private lateinit var syncEngine: SyncEngine
    private lateinit var syncScheduler: FakeSyncWorkScheduler
    private lateinit var localScheduler: FakeLocalPipelineScheduler
    private lateinit var transcriptionClient: AudioTranscriptionClient
    private lateinit var outliner: TranscriptOutliner
    private lateinit var extractor: FakeYoutubeAudioExtractor
    private lateinit var network: FakeNetworkMonitor
    private lateinit var telemetry: RecordingTelemetrySink

    private val whisperServer = MockWebServer()
    private var drainedRequests = 0

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppLog.initialize(context)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        database = Room.inMemoryDatabaseBuilder(context, DeepReaderDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        whisperServer.start()

        authStore = EncryptedAuthStore(
            createEncryptedAuthDataStore(File(tempFolder.root, "auth.bin"), PassThroughCipher, scope)
        )
        configStore = EncryptedAudioConfigStore(
            createEncryptedAudioConfigDataStore(File(tempFolder.root, "audio.pb"), PassThroughCipher, scope)
        )
        val api = testApi()
        syncScheduler = FakeSyncWorkScheduler()
        localScheduler = FakeLocalPipelineScheduler()
        outboxWriter = OutboxWriter(database, syncScheduler)
        val articlePrefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "article-device.preferences_pb"), scope)
        )
        articleRepository = ArticleRepository(database, api, outboxWriter, authStore, articlePrefs, localScheduler)
        network = FakeNetworkMonitor(online = false)
        syncEngine = SyncEngine(
            api,
            database,
            authStore,
            ArticleImagePrefetcher(
                DevicePrefsStore(
                    createDevicePreferencesDataStore(File(tempFolder.root, "device.pb"), scope)
                ),
                network,
                ArticleImageFetcher { }
            ),
            RecordingSyncErrorReporter(),
            syncScheduler
        )
        transcriptionClient = AudioTranscriptionClient(OkHttpClient(), DeepReaderJson) { }
        outliner = TranscriptOutliner(OkHttpClient(), DeepReaderJson)
        extractor = FakeYoutubeAudioExtractor()
        telemetry = RecordingTelemetrySink()
        runBlocking {
            configStore.update {
                it.copy(
                    baseUrl = whisperServer.url("/v1").toString(),
                    model = TEST_MODEL,
                    apiKey = TEST_API_KEY,
                    language = "en",
                    includeTimestamps = true
                )
            }
        }
    }

    @After
    fun tearDown() {
        database.close()
        scope.cancel()
        whisperServer.shutdown()
        AppLog.resetForTests()
    }

    @Test
    fun anOutlineModelSplitsAVideoWithoutCreatorChapters() = runBlocking {
        extractor.metadata = METADATA.copy(chapters = emptyList(), durationSeconds = 600)
        extractor.chunkDurations = listOf(200.0, 200.0, 200.0)
        configStore.update { it.copy(outlineModel = "outline-test") }
        whisperServer.enqueue(whisperAnswer("Part one."))
        whisperServer.enqueue(whisperAnswer("Part two."))
        whisperServer.enqueue(whisperAnswer("Part three."))
        whisperServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(outlineAnswer(0 to "Opening", 180 to "Allocators", 360 to "Fragmentation"))
        )
        insertJob()

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val payload = OutboxPayloads.decode(database.outboxDao().getAll().single().payloadJson) as OutboxPayload.AddText
        assertTrue(payload.text.contains("## [00:00](https://youtu.be/$VIDEO_ID?t=0) Opening"))
        assertTrue(payload.text.contains("## [03:20](https://youtu.be/$VIDEO_ID?t=200) Allocators"))
        assertTrue(payload.text.contains("## [06:40](https://youtu.be/$VIDEO_ID?t=400) Fragmentation"))
        val requests = drainRequests()
        assertEquals(4, requests.size)
        assertEquals("/v1/chat/completions", requests[3].path)
        assertTrue(requests[3].body.readUtf8().contains("outline-test"))
    }

    @Test
    fun aFailedOutlineKeepsTheTranscriptWithoutChapters() = runBlocking {
        extractor.metadata = METADATA.copy(chapters = emptyList(), durationSeconds = 600)
        configStore.update { it.copy(outlineModel = "outline-test") }
        whisperServer.enqueue(whisperAnswer("Welcome to the show."))
        whisperServer.enqueue(MockResponse().setResponseCode(500))
        insertJob()

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val payload = OutboxPayloads.decode(database.outboxDao().getAll().single().payloadJson) as OutboxPayload.AddText
        assertTrue(payload.text.contains("Welcome to the show."))
        assertFalse(payload.text.contains("## "))
        assertEquals(2, drainRequests().size)
    }

    @Test
    fun aShortVideoIsTranscribedAndHandedOffInServerMode() = runBlocking {
        whisperServer.enqueue(whisperAnswer("Welcome to the show."))
        insertJob()

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val entry = database.outboxDao().getAll().single()
        assertEquals(OutboxKind.ADD_TEXT, entry.kind)
        val payload = OutboxPayloads.decode(entry.payloadJson) as OutboxPayload.AddText
        assertEquals(SourceType.AUDIO, payload.sourceType)
        assertEquals(METADATA.author, payload.author)
        assertEquals(METADATA.title, payload.title)
        assertEquals(CANONICAL_URL, payload.url)
        assertTrue(payload.text.contains("## [00:00](https://youtu.be/$VIDEO_ID?t=0) Introduction"))
        assertTrue(payload.text.contains("[00:00](https://youtu.be/$VIDEO_ID?t=0)"))

        assertNull(database.transcriptionJobDao().getById(JOB_ID))
        assertFalse(workDir(JOB_ID).exists())
        assertEquals(1, extractor.probeCalls)
        assertEquals(1, extractor.downloadCalls)
        assertEquals(1, extractor.normalizeCalls)
        assertEquals(0, localScheduler.pipelineRequests)
        assertTrue(syncScheduler.drainRequests >= 1)
        assertEquals("/v1/audio/transcriptions", drainRequests().single().path)
    }

    @Test
    fun aCommittedHandoffRemovesTemporaryAudioEvenWhenFollowUpSchedulingFails() = runBlocking {
        whisperServer.enqueue(whisperAnswer("Welcome to the show."))
        syncScheduler.drainFailure = IllegalStateException("WorkManager unavailable")
        insertJob()

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        assertNull(database.transcriptionJobDao().getById(JOB_ID))
        assertEquals(OutboxKind.ADD_TEXT, database.outboxDao().getAll().single().kind)
        assertTrue(extractor.producedChunks.isNotEmpty())
        assertTrue(extractor.producedChunks.none { it.exists() })
        assertFalse(workDir(JOB_ID).exists())
        assertTrue(telemetry.captures.any { it.attributes["operation"] == "schedule_after_handoff" })
    }

    @Test
    fun standaloneModeStoresTheTranscriptAsALocalAudioArticle() = runBlocking {
        authStore.enterLocalMode()
        whisperServer.enqueue(whisperAnswer("Welcome to the show."))
        insertJob()

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val meta = database.articleMetaDao().getAll().single()
        assertEquals(SourceType.AUDIO, meta.sourceType)
        assertEquals(METADATA.author, meta.author)
        assertEquals(METADATA.title, meta.title)
        val payload = database.articlePayloadDao().getById(meta.id)
        requireNotNull(payload)
        assertEquals(ContentFormat.MARKDOWN, payload.contentFormat)
        assertEquals(SourceType.AUDIO, payload.sourceType)
        assertTrue(payload.originalText.contains("## [00:00](https://youtu.be/$VIDEO_ID?t=0) Introduction"))
        assertTrue(database.outboxDao().getAll().isEmpty())
        assertEquals(1, localScheduler.pipelineRequests)
        assertEquals(0, syncScheduler.drainRequests)
        assertNull(database.transcriptionJobDao().getById(JOB_ID))
        assertFalse(workDir(JOB_ID).exists())
    }

    @Test
    fun aFailedChunkIsCheckpointedAndRetryResumesFromIt() = runBlocking {
        extractor.chunkDurations = listOf(5.0, 5.0, 5.0)
        extractor.metadata = METADATA.copy(durationSeconds = 15)
        whisperServer.enqueue(whisperAnswer("The first part introduces memory."))
        whisperServer.enqueue(whisperAnswer("The second part ends with a rare token quokka."))
        repeat(CHUNK_FAILURE_ATTEMPTS) {
            whisperServer.enqueue(MockResponse().setResponseCode(500))
        }
        insertJob()

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val failed = requireNotNull(database.transcriptionJobDao().getById(JOB_ID))
        assertEquals(TranscriptionJobStatus.FAILED, failed.status)
        assertTrue(failed.error.isNotBlank())
        val checkpoint = DeepReaderJson.decodeFromString<Map<String, List<TranscriptSegment>>>(
            failed.completedChunksJson
        )
        assertEquals(setOf("0", "1"), checkpoint.keys)
        assertTrue(extractor.producedChunks.all { it.isFile })
        assertEquals(CHUNK_FAILURE_ATTEMPTS + 2, drainRequests().size)

        val capture = telemetry.captures.single { it.attributes["operation"] == "pipeline" }
        assertEquals(TelemetryArea.AUDIO, capture.area)
        assertEquals("transcribe", capture.attributes["stage"])
        assertEquals(2, capture.attributes["chunk_index"])
        assertEquals(3, capture.attributes["chunk_count"])
        assertEquals(500, capture.attributes["http_status"])
        assertEquals("<10m", capture.attributes["duration_bucket"])
        assertEquals("pipeline", capture.attributes["operation"])
        assertFalse(capture.attributes.values.any { it.toString().contains(VIDEO_ID) })
        val logged = AppLog.filtered(LogLevel.ERROR).single { it.message.contains("pipeline failed") }
        assertTrue(logged.message.contains("pipeline failed"))
        assertTrue(logged.throwable.orEmpty().contains("ProviderError at pipeline"))

        whisperServer.enqueue(whisperAnswer("The third part closes the talk."))
        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val retryBodies = drainRequests().map { it.body.readUtf8() }
        assertEquals(1, retryBodies.size)
        assertTrue(retryBodies.single().contains("quokka"))
        assertEquals(1, extractor.probeCalls)
        assertEquals(1, extractor.downloadCalls)
        assertEquals(1, extractor.normalizeCalls)
        assertNull(database.transcriptionJobDao().getById(JOB_ID))
        assertEquals(OutboxKind.ADD_TEXT, database.outboxDao().getAll().single().kind)
        assertFalse(workDir(JOB_ID).exists())
    }

    @Test
    fun aLinkageErrorMarksTheJobFailedInsteadOfStrandingIt() = runBlocking {
        extractor.normalizeFailure = NoClassDefFoundError("broken static initializer")
        insertJob()

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val failed = requireNotNull(database.transcriptionJobDao().getById(JOB_ID))
        assertEquals(TranscriptionJobStatus.FAILED, failed.status)
        assertTrue(failed.error.isNotBlank())
        val capture = telemetry.captures.single { it.attributes["operation"] == "pipeline" }
        assertEquals("ffmpeg", capture.attributes["stage"])
        assertEquals("pipeline", capture.attributes["operation"])
        assertTrue(AppLog.filtered(LogLevel.ERROR).any { it.message.contains("NoClassDefFoundError") })
    }

    @Test
    fun aFailedTranscodeReusesDownloadedAudioWithoutRedownloadingOnRetry() = runBlocking {
        extractor.normalizeFailure = AudioExtractionException.TranscodeFailed(1, "ffmpeg error")
        insertJob()

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val failed = requireNotNull(database.transcriptionJobDao().getById(JOB_ID))
        assertEquals(TranscriptionJobStatus.FAILED, failed.status)
        assertEquals(1, extractor.probeCalls)
        assertEquals(1, extractor.downloadCalls)
        assertEquals(1, extractor.normalizeCalls)

        extractor.normalizeFailure = null
        val repository = TranscriptionRepository(context, database, extractor, configStore)
        repository.retry(JOB_ID)
        whisperServer.enqueue(whisperAnswer("Recovered after transcode failure."))

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        assertEquals(1, extractor.probeCalls)
        assertEquals(1, extractor.downloadCalls)
        assertEquals(2, extractor.normalizeCalls)
        assertNull(database.transcriptionJobDao().getById(JOB_ID))
        assertEquals(OutboxKind.ADD_TEXT, database.outboxDao().getAll().single().kind)
    }

    @Test
    fun retryReusesCompletedWhisperChunksEvenWhenAudioFilesAreRebuilt() = runBlocking {
        extractor.chunkDurations = listOf(5.0, 5.0)
        extractor.metadata = METADATA.copy(durationSeconds = 10)
        whisperServer.enqueue(whisperAnswer("First half finished."))
        repeat(CHUNK_FAILURE_ATTEMPTS) {
            whisperServer.enqueue(MockResponse().setResponseCode(500))
        }
        insertJob()

        assertEquals(ListenableWorker.Result.success(), worker().doWork())
        assertEquals(CHUNK_FAILURE_ATTEMPTS + 1, drainRequests().size)

        // Simulate cache eviction or prior cancellation removing local MP3 files while keeping Room checkpoints.
        workDir(JOB_ID).deleteRecursively()
        val repository = TranscriptionRepository(context, database, extractor, configStore)
        repository.retry(JOB_ID)
        whisperServer.enqueue(whisperAnswer("Second half finished."))

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        // Only chunk 1 was requested on retry; chunk 0 checkpoint survived chunk regeneration.
        assertEquals(1, drainRequests().size)
        assertEquals(1, extractor.probeCalls)
        assertEquals(2, extractor.downloadCalls)
        assertEquals(2, extractor.normalizeCalls)
        assertNull(database.transcriptionJobDao().getById(JOB_ID))
    }

    @Test
    fun drainModeContinuesToNextQueuedJobWhenTheFirstJobFails() = runBlocking {
        insertJob(jobId = "job-a", createdAt = "2026-01-01T00:00:00Z")
        insertJob(jobId = "job-b", createdAt = "2026-01-01T00:01:00Z")
        repeat(CHUNK_FAILURE_ATTEMPTS) {
            whisperServer.enqueue(MockResponse().setResponseCode(500))
        }
        whisperServer.enqueue(whisperAnswer("Second video transcript."))

        assertEquals(ListenableWorker.Result.success(), drainWorker().doWork())

        assertEquals(TranscriptionJobStatus.FAILED, database.transcriptionJobDao().getById("job-a")?.status)
        assertNull(database.transcriptionJobDao().getById("job-b"))
        val outbox = database.outboxDao().getAll().single()
        val payload = OutboxPayloads.decode(outbox.payloadJson) as OutboxPayload.AddText
        assertTrue(payload.text.contains("Second video transcript."))
    }

    @Test
    fun silentTrailingChunkDoesNotFailMultiChunkTranscription() = runBlocking {
        extractor.chunkDurations = listOf(5.0, 5.0)
        extractor.metadata = METADATA.copy(durationSeconds = 10)
        whisperServer.enqueue(whisperAnswer("Main speech content."))
        whisperServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"text":"","segments":[]}""")
        )
        insertJob()

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        assertNull(database.transcriptionJobDao().getById(JOB_ID))
        val payload = OutboxPayloads.decode(database.outboxDao().getAll().single().payloadJson) as OutboxPayload.AddText
        assertTrue(payload.text.contains("Main speech content."))
    }

    @Test
    fun exceptionAfterCancellationDoesNotOverwriteCancelledWithFailed() = runBlocking {
        extractor.beforeDownload = { markStatus(JOB_ID, TranscriptionJobStatus.CANCELLED) }
        extractor.downloadFailure = IllegalStateException("process terminated")
        workDir(JOB_ID).mkdirs()
        File(workDir(JOB_ID), "raw.webm").writeText("partial")
        insertJob()

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        assertEquals(TranscriptionJobStatus.CANCELLED, database.transcriptionJobDao().getById(JOB_ID)?.status)
        assertFalse(workDir(JOB_ID).exists())
        assertTrue(telemetry.captures.any { it.attributes["operation"] == "pipeline" })
    }

    @Test
    fun clearInactiveAudioCacheProtectsQueuedJobsAndResetsClearedCheckpoints() = runBlocking {
        val queuedId = "queued-${UUID.randomUUID()}"
        val failedId = "failed-${UUID.randomUUID()}"
        insertJob(jobId = queuedId)
        insertJob(jobId = failedId)
        val failedJob = requireNotNull(database.transcriptionJobDao().getById(failedId))
        database.transcriptionJobDao().upsert(
            failedJob.copy(
                status = TranscriptionJobStatus.FAILED,
                chunksJson = """[{"index":0,"file_path":"/tmp/chunk_000.mp3",""" +
                    """"offset_seconds":0.0,"duration_seconds":5.0,"size_bytes":10}]""",
                completedChunksJson = """{"0":[{"startSec":0.0,"endSec":5.0,"text":"done"}]}"""
            )
        )
        val queuedDir = workDir(queuedId).apply { mkdirs() }
        File(queuedDir, "chunk_000.mp3").writeText("keep")
        val failedDir = workDir(failedId).apply { mkdirs() }
        File(failedDir, "chunk_000.mp3").writeText("drop")
        val repository = TranscriptionRepository(context, database, extractor, configStore)

        repository.clearInactiveAudioCache()

        assertTrue(queuedDir.exists())
        assertFalse(failedDir.exists())
        val updatedFailed = requireNotNull(database.transcriptionJobDao().getById(failedId))
        assertEquals("", updatedFailed.chunksJson)
        assertEquals("", updatedFailed.completedChunksJson)
    }

    @Test
    fun repositoryCancelsQueuedJobWithoutTouchingRunningJob() = runBlocking {
        val repository = TranscriptionRepository(context, database, extractor, configStore)
        val firstId = repository.enqueue(CANONICAL_URL).getOrThrow()
        val secondId = repository.enqueue(CANONICAL_URL).getOrThrow()
        markStatus(firstId, TranscriptionJobStatus.DOWNLOADING)

        repository.cancel(secondId)

        assertNull(database.transcriptionJobDao().getById(secondId))
        assertEquals(TranscriptionJobStatus.DOWNLOADING, database.transcriptionJobDao().getById(firstId)?.status)
        assertTrue(extractor.cancelledProcessIds.isEmpty())

        repository.cancel(firstId)

        assertEquals(TranscriptionJobStatus.CANCELLED, database.transcriptionJobDao().getById(firstId)?.status)
        assertEquals(listOf(firstId), extractor.cancelledProcessIds)
        val workInfos = androidx.work.WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(TranscriptionRepository.QUEUE_NAME)
            .get()
        assertTrue(workInfos.all { it.state != WorkInfo.State.FAILED })
    }

    @Test
    fun cancellationStopsTheExtractorAndSkipsTheHandoff() = runBlocking {
        extractor.beforeDownload = { markStatus(JOB_ID, TranscriptionJobStatus.CANCELLED) }
        extractor.downloadFailure = CancellationException("work was stopped")
        workDir(JOB_ID).mkdirs()
        File(workDir(JOB_ID), "chunk_000.mp3").writeText("audio")
        insertJob()

        assertFailsWith<CancellationException> { worker().doWork() }

        assertEquals(listOf(JOB_ID), extractor.cancelledProcessIds)
        assertFalse(workDir(JOB_ID).exists())
        assertTrue(database.outboxDao().getAll().isEmpty())
        assertEquals(TranscriptionJobStatus.CANCELLED, database.transcriptionJobDao().getById(JOB_ID)?.status)
        assertTrue(telemetry.captures.none { it.attributes["operation"] == "pipeline" })
    }

    @Test
    fun orphanCacheSweepRemovesOnlyUnknownDirectories() = runBlocking {
        val activeId = "active-${UUID.randomUUID()}"
        val staleId = "stale-${UUID.randomUUID()}"
        insertJob(jobId = activeId)
        val activeDir = workDir(activeId).apply { mkdirs() }
        File(activeDir, "chunk_000.mp3").writeText("audio")
        val staleDir = workDir(staleId).apply { mkdirs() }
        File(staleDir, "chunk_000.mp3").writeText("audio")
        val repository = TranscriptionRepository(context, database, extractor, configStore)

        repository.cleanupOrphanedCacheDirs()

        assertTrue(activeDir.exists())
        assertFalse(staleDir.exists())
        assertTrue(repository.audioCacheBytes() > 0)
    }

    private fun worker(): YoutubeTranscriptionWorker =
        buildWorker(workDataOf(YoutubeTranscriptionWorker.KEY_JOB_ID to JOB_ID))

    private fun drainWorker(): YoutubeTranscriptionWorker = buildWorker(workDataOf())

    private fun buildWorker(data: androidx.work.Data): YoutubeTranscriptionWorker =
        TestListenableWorkerBuilder<YoutubeTranscriptionWorker>(
            ApplicationProvider.getApplicationContext()
        )
            .setInputData(data)
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters
                    ): ListenableWorker? = if (workerClassName == YoutubeTranscriptionWorker::class.java.name) {
                        YoutubeTranscriptionWorker(
                            appContext,
                            workerParameters,
                            database,
                            extractor,
                            transcriptionClient,
                            outliner,
                            configStore,
                            articleRepository,
                            syncEngine,
                            network,
                            telemetry,
                            TranscriptionNotifications(appContext)
                        )
                    } else {
                        null
                    }
                }
            )
            .build()

    private suspend fun insertJob(
        jobId: String = JOB_ID,
        title: String = "",
        durationSeconds: Int = 0,
        createdAt: String = "2026-01-01T00:00:00Z"
    ) {
        database.transcriptionJobDao().upsert(
            TranscriptionJobEntity(
                id = jobId,
                videoId = VIDEO_ID,
                sourceUrl = CANONICAL_URL,
                title = title,
                author = "",
                durationSeconds = durationSeconds,
                status = TranscriptionJobStatus.QUEUED,
                progressStage = TranscriptionStages.QUEUED,
                progressPercent = null,
                error = "",
                chaptersJson = "",
                chunksJson = "",
                completedChunksJson = "",
                workId = UUID.randomUUID().toString(),
                createdAt = createdAt,
                updatedAt = createdAt
            )
        )
    }

    private suspend fun markStatus(jobId: String, status: String) {
        val job = requireNotNull(database.transcriptionJobDao().getById(jobId))
        database.transcriptionJobDao().upsert(job.copy(status = status))
    }

    private fun workDir(jobId: String): File =
        File(context.cacheDir, "${TranscriptionRepository.CACHE_DIR_NAME}/$jobId")

    private fun drainRequests(): List<RecordedRequest> {
        val requests = mutableListOf<RecordedRequest>()
        while (drainedRequests < whisperServer.requestCount) {
            val request = whisperServer.takeRequest(5, TimeUnit.SECONDS) ?: break
            requests += request
            drainedRequests++
        }
        return requests
    }

    private fun testApi(): DeepReaderApi = Retrofit.Builder()
        .baseUrl("http://localhost/")
        .client(OkHttpClient())
        .addConverterFactory(DeepReaderJson.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(DeepReaderApi::class.java)

    private fun whisperAnswer(text: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(
            """{"text":"$text","segments":[{"start":0.0,"end":4.0,"text":"$text"}]}"""
        )

    private fun outlineAnswer(vararg sections: Pair<Int, String>): String {
        val items = sections.joinToString(",") { (start, title) ->
            """{"start":$start,"title":"$title"}"""
        }
        val content = """{"sections":[$items]}"""
        return """{"choices":[{"message":{"role":"assistant","content":${quote(content)}}}]}"""
    }

    private fun quote(raw: String): String = "\"" + raw
        .replace("\\", "\\\\")
        .replace("\"", "\\\"") + "\""

    private class FakeYoutubeAudioExtractor : YoutubeAudioExtractor {
        var metadata: VideoProbeMetadata = METADATA
        var chunkDurations: List<Double> = listOf(120.0)
        var probeCalls = 0
        var downloadCalls = 0
        var normalizeCalls = 0
        var downloadFailure: Throwable? = null
        var normalizeFailure: Throwable? = null
        var beforeDownload: suspend () -> Unit = { }
        val cancelledProcessIds = mutableListOf<String>()
        val producedChunks = mutableListOf<File>()

        override suspend fun probe(canonicalUrl: String, processId: String): VideoProbeMetadata {
            probeCalls++
            return metadata
        }

        override suspend fun downloadAudio(
            canonicalUrl: String,
            workDir: File,
            processId: String,
            onProgress: (percent: Int) -> Unit
        ): File {
            downloadCalls++
            beforeDownload()
            downloadFailure?.let { throw it }
            workDir.mkdirs()
            onProgress(42)
            return File(workDir, "raw.webm").apply { writeText("raw audio") }
        }

        override suspend fun normalizeAndSplit(
            rawAudioFile: File,
            workDir: File,
            durationSeconds: Int
        ): List<AudioChunkSpec> {
            normalizeCalls++
            normalizeFailure?.let { throw it }
            workDir.mkdirs()
            var offset = 0.0
            return chunkDurations.mapIndexed { index, duration ->
                val file = File(workDir, "chunk_${index.toString().padStart(3, '0')}.mp3")
                file.writeText("chunk $index")
                producedChunks += file
                val spec = AudioChunkSpec(
                    index = index,
                    filePath = file.absolutePath,
                    offsetSeconds = offset,
                    durationSeconds = duration,
                    sizeBytes = file.length()
                )
                offset += duration
                spec
            }
        }

        override fun cancelProcess(processId: String) {
            cancelledProcessIds += processId
        }

        override suspend fun installedVersion(): String? = "2026.01.01"

        override suspend fun updateYoutubeDl(): YtDlpUpdateResult = YtDlpUpdateResult.AlreadyUpToDate
    }

    private class RecordingTelemetrySink : TelemetrySink {
        data class Capture(
            val area: TelemetryArea,
            val error: Throwable,
            val attributes: Map<String, Any>
        )

        val captures = mutableListOf<Capture>()

        override fun captureException(error: Throwable, area: TelemetryArea, attributes: Map<String, Any>) {
            captures += Capture(area, error, attributes)
        }

        override fun captureMessage(message: String, area: TelemetryArea, attributes: Map<String, Any>) = Unit

        override fun addBreadcrumb(category: String, message: String, data: Map<String, Any>) = Unit
    }

    private companion object {
        const val JOB_ID = "job-1"
        const val VIDEO_ID = "dQw4w9WgXcQ"
        const val CANONICAL_URL = "https://www.youtube.com/watch?v=$VIDEO_ID"
        const val TEST_MODEL = "whisper-test"
        const val TEST_API_KEY = "test-key"
        const val CHUNK_FAILURE_ATTEMPTS = 4

        val METADATA = VideoProbeMetadata(
            videoId = VIDEO_ID,
            title = "Memory allocators explained",
            author = "Systems Channel",
            durationSeconds = 120,
            isLive = false,
            chapters = listOf(VideoChapter(startSec = 0.0, endSec = 120.0, title = "Introduction"))
        )
    }
}

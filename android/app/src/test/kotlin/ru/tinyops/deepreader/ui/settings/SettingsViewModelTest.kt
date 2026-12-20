package ru.tinyops.deepreader.ui.settings

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.SettingsPatch
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.audio.AudioChunkSpec
import ru.tinyops.deepreader.data.audio.VideoProbeMetadata
import ru.tinyops.deepreader.data.audio.YoutubeAudioExtractor
import ru.tinyops.deepreader.data.audio.YtDlpUpdateResult
import ru.tinyops.deepreader.data.auth.AuthRepository
import ru.tinyops.deepreader.data.backup.BackupExporter
import ru.tinyops.deepreader.data.backup.BackupImporter
import ru.tinyops.deepreader.data.backup.BackupLimits
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.images.ArticleImageFetcher
import ru.tinyops.deepreader.data.images.ArticleImagePrefetcher
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
import ru.tinyops.deepreader.data.local.LocalToServerMigrator
import ru.tinyops.deepreader.data.local.MigrationApiFactory
import ru.tinyops.deepreader.data.local.ServerConnectService
import ru.tinyops.deepreader.data.local.ServerIngestUploadStrategy
import ru.tinyops.deepreader.data.local.ServerToLocalMigrator
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAudioConfigStore
import ru.tinyops.deepreader.data.prefs.EncryptedProviderSecretsStore
import ru.tinyops.deepreader.data.prefs.MotionCuesMode
import ru.tinyops.deepreader.data.prefs.ReaderFont
import ru.tinyops.deepreader.data.prefs.ReaderTheme
import ru.tinyops.deepreader.data.prefs.ReaderWidth
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedAudioConfigDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedProviderSecretsDataStore
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.repo.OutboxWriter
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.repo.TranscriptionRepository
import ru.tinyops.deepreader.data.sync.FakeLocalPipelineScheduler
import ru.tinyops.deepreader.data.sync.FakeNetworkMonitor
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.PassThroughCipher
import ru.tinyops.deepreader.data.sync.SyncHarness
import ru.tinyops.deepreader.data.sync.TEST_TOKEN
import ru.tinyops.deepreader.data.sync.articleMetaEntity
import ru.tinyops.deepreader.data.sync.articlePayloadEntity
import ru.tinyops.deepreader.data.sync.articlePayloadJson
import ru.tinyops.deepreader.data.sync.configJson
import ru.tinyops.deepreader.data.sync.settingsJson
import ru.tinyops.deepreader.di.NetworkModule
import ru.tinyops.deepreader.telemetry.NoOpTelemetrySink
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryConfig
import ru.tinyops.deepreader.telemetry.TelemetryConsent

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var harness: SyncHarness
    private lateinit var scope: CoroutineScope
    private lateinit var scheduler: FakeSyncWorkScheduler
    private lateinit var devicePrefs: DevicePrefsStore
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var articles: ArticleRepository
    private lateinit var transcriptionRepository: TranscriptionRepository
    private lateinit var telemetryConsent: FakeTelemetryConsent
    private lateinit var viewModel: SettingsViewModel

    private val database get() = harness.database

    @Suppress("LongMethod")
    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        harness = SyncHarness(File(tempFolder.root, "settings"))
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        devicePrefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device.preferences_pb"), scope)
        )
        scheduler = FakeSyncWorkScheduler()
        val outboxWriter = OutboxWriter(database, scheduler)
        settingsRepository = SettingsRepository(database, outboxWriter, harness.authStore)
        articles = ArticleRepository(
            database,
            harness.api,
            outboxWriter,
            harness.authStore,
            devicePrefs,
            FakeLocalPipelineScheduler()
        )
        transcriptionRepository = TranscriptionRepository(
            context = ApplicationProvider.getApplicationContext<Context>(),
            database = database,
            extractor = NoopYoutubeAudioExtractor(),
            audioConfigStore = EncryptedAudioConfigStore(
                createEncryptedAudioConfigDataStore(File(tempFolder.root, "audio.pb"), PassThroughCipher, scope)
            )
        )
        telemetryConsent = FakeTelemetryConsent()
        val localProviders = LocalLlmProviderStore(
            database.localProviderDao(),
            EncryptedProviderSecretsStore(
                createEncryptedProviderSecretsDataStore(File(tempFolder.root, "secrets.enc"), PassThroughCipher, scope)
            )
        )
        val authRepository = AuthRepository(
            api = harness.api,
            authStore = harness.authStore,
            database = database,
            devicePrefsStore = devicePrefs,
            syncWorkScheduler = scheduler
        )
        viewModel = SettingsViewModel(
            context = ApplicationProvider.getApplicationContext<Context>(),
            settingsRepository = settingsRepository,
            devicePrefsStore = devicePrefs,
            authRepository = authRepository,
            authStore = harness.authStore,
            syncEngine = harness.engine,
            syncWorkScheduler = scheduler,
            database = database,
            transcriptionRepository = transcriptionRepository,
            api = harness.api,
            articles = articles,
            backupExporter = BackupExporter(database, devicePrefs),
            backupImporter = BackupImporter(database, devicePrefs, BackupLimits()),
            localProviders = localProviders,
            telemetryConsent = telemetryConsent,
            telemetry = SentryReporter(TelemetryConfig.disabled(), NoOpTelemetrySink),
            serverToLocal = ServerToLocalMigrator(
                api = harness.api,
                database = database,
                authStore = harness.authStore,
                syncEngine = harness.engine,
                syncWorkScheduler = scheduler,
                networkMonitor = FakeNetworkMonitor(),
                articles = articles,
                imagePrefetcher = ArticleImagePrefetcher(
                    devicePrefs,
                    FakeNetworkMonitor(),
                    ArticleImageFetcher { }
                )
            ),
            localToServer = LocalToServerMigrator(
                apiFactory = MigrationApiFactory(NetworkModule.providePlainOkHttpClient(), DeepReaderJson),
                database = database,
                authStore = harness.authStore,
                settingsRepository = settingsRepository,
                syncEngine = harness.engine,
                syncWorkScheduler = scheduler,
                localPipelineScheduler = FakeLocalPipelineScheduler(),
                uploads = ServerIngestUploadStrategy()
            ),
            serverConnect = ServerConnectService(harness.api)
        )
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
        scope.cancel()
        harness.close()
    }

    @Test
    fun raisingCefrRaisesMinDifficultyInOneOptimisticPatch() = runBlocking {
        seedSettings(cefr = "B1", minDifficulty = "B2")

        viewModel.applyCefrLevel("C2")

        val settings = settingsRepository.current()
        assertEquals("C2", settings?.cefrLevel)
        assertEquals("C2", settings?.minDifficultyToHighlight)
        val patch = queued<OutboxPayload.Settings>().patch
        assertEquals("C2", patch.cefrLevel)
        assertEquals("C2", patch.minDifficultyToHighlight)
        assertEquals(OutboxKind.SETTINGS, queuedKinds().single())
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun patchesApplyBeforeTheFirstSyncAndKeepTheSeededDefaults() = runBlocking {
        viewModel.applyCefrLevel("C1")

        val current = requireNotNull(settingsRepository.current())
        val defaults = SettingsDefaults.defaultSettings()
        assertEquals("C1", current.cefrLevel)
        assertEquals("C1", current.minDifficultyToHighlight)
        assertEquals(defaults.targetLanguage, current.targetLanguage)
        assertEquals(defaults.markdownWarnThreshold, current.markdownWarnThreshold)
        assertEquals(defaults.publicPageTtlHours, current.publicPageTtlHours)
        assertEquals(OutboxKind.SETTINGS, queuedKinds().single())
    }

    @Test
    fun loweringCefrKeepsAHigherMinDifficulty() = runBlocking {
        seedSettings(cefr = "B1", minDifficulty = "C1")

        viewModel.applyCefrLevel("A2")

        val settings = settingsRepository.current()
        assertEquals("A2", settings?.cefrLevel)
        assertEquals("C1", settings?.minDifficultyToHighlight)
        assertNull(queued<OutboxPayload.Settings>().patch.minDifficultyToHighlight)
    }

    @Test
    fun minDifficultyBelowCefrIsRejected() = runBlocking {
        seedSettings(cefr = "C1", minDifficulty = "C2")

        viewModel.applyMinDifficulty("B1")

        assertEquals(SettingsNotice.InvalidInput(SettingsInput.MIN_DIFFICULTY), viewModel.state.value.notice)
        assertEquals("C2", settingsRepository.current()?.minDifficultyToHighlight)
        assertTrue(queuedKinds().isEmpty())

        viewModel.applyMinDifficulty("C1")

        assertEquals("C1", settingsRepository.current()?.minDifficultyToHighlight)
        assertEquals(OutboxKind.SETTINGS, queuedKinds().single())
    }

    @Test
    fun syncedReadingFieldsAreQueuedWithoutTouchingTheNetwork() = runBlocking {
        seedSettings()

        viewModel.applyVocabAssist(false)
        viewModel.applyBotWallSignatures("challenge required")
        viewModel.applyBotWallSignatures("")

        val current = settingsRepository.current()
        assertEquals(false, current?.vocabAssist)
        assertEquals("", current?.botWallSignatures)
        assertEquals(List(3) { OutboxKind.SETTINGS }, queuedKinds())
        assertEquals(0, harness.server.requestCount)
        assertEquals(3, scheduler.drainRequests)
    }

    @Test
    fun markdownThresholdAcceptsTheWholeRangeOnly() = runBlocking {
        seedSettings()

        viewModel.applyMarkdownWarnThreshold(-1)
        assertEquals(
            SettingsNotice.InvalidInput(SettingsInput.MARKDOWN_THRESHOLD),
            viewModel.state.value.notice
        )
        viewModel.applyMarkdownWarnThreshold(101)
        assertEquals(
            SettingsNotice.InvalidInput(SettingsInput.MARKDOWN_THRESHOLD),
            viewModel.state.value.notice
        )
        assertTrue(queuedKinds().isEmpty())

        viewModel.applyMarkdownWarnThreshold(0)
        viewModel.applyMarkdownWarnThreshold(100)

        assertEquals(100, settingsRepository.current()?.markdownWarnThreshold)
        assertEquals(2, queuedKinds().count { it == OutboxKind.SETTINGS })
    }

    @Test
    fun publicTtlAcceptsNeverExpiresAndTheMaximum() = runBlocking {
        seedSettings(ttl = 72)

        viewModel.applyPublicPageTtl(0)
        assertEquals(0, settingsRepository.current()?.publicPageTtlHours)

        viewModel.applyPublicPageTtl(8760)
        assertEquals(8760, settingsRepository.current()?.publicPageTtlHours)

        viewModel.applyPublicPageTtl(-1)
        assertEquals(SettingsNotice.InvalidInput(SettingsInput.PUBLIC_TTL), viewModel.state.value.notice)
        assertEquals(8760, settingsRepository.current()?.publicPageTtlHours)

        viewModel.applyPublicPageTtl(8761)
        assertEquals(SettingsNotice.InvalidInput(SettingsInput.PUBLIC_TTL), viewModel.state.value.notice)
        assertEquals(8760, settingsRepository.current()?.publicPageTtlHours)

        assertEquals(2, queuedKinds().count { it == OutboxKind.SETTINGS })
    }

    @Test
    fun localAppearanceChoicesStayOnTheDevice() = runBlocking {
        viewModel.applyTheme(ReaderTheme.DARK)
        viewModel.applyReaderWidth(ReaderWidth.WIDE)
        viewModel.applyUnderlines(false)
        viewModel.applyReaderFont(ReaderFont.MERRIWEATHER)
        viewModel.applyMotionCuesMode(MotionCuesMode.OFF)

        val prefs = devicePrefs.current()
        assertEquals(ReaderTheme.DARK, prefs.readerTheme)
        assertEquals(ReaderWidth.WIDE, prefs.readerWidth)
        assertEquals(false, prefs.showReaderMarks)
        assertEquals(ReaderFont.MERRIWEATHER, prefs.readerFont)
        assertEquals(MotionCuesMode.OFF, prefs.motionCuesMode)
        assertTrue(queuedKinds().isEmpty())
    }

    @Test
    fun setMotionCuesModeEventPersistsAndUpdatesState() = runBlocking {
        assertEquals(MotionCuesMode.AUTOMATIC, viewModel.state.value.devicePrefs.motionCuesMode)

        viewModel.onEvent(SettingsEvent.Appearance.SetMotionCuesMode(MotionCuesMode.ON))

        val deadline = System.currentTimeMillis() + 5_000
        while (
            System.currentTimeMillis() < deadline &&
            viewModel.state.value.devicePrefs.motionCuesMode != MotionCuesMode.ON
        ) {
            dispatcher.scheduler.runCurrent()
            Thread.sleep(10)
        }

        assertEquals(MotionCuesMode.ON, devicePrefs.current().motionCuesMode)
        assertEquals(MotionCuesMode.ON, viewModel.state.value.devicePrefs.motionCuesMode)
        assertTrue(queuedKinds().isEmpty())
    }

    @Test
    fun syncedTypographyIsQueuedOptimistically() = runBlocking {
        seedSettings()

        viewModel.applyFontSize("xl")
        viewModel.applyLineHeight("relaxed")

        val current = settingsRepository.current()
        assertEquals("xl", current?.fontSize)
        assertEquals("relaxed", current?.lineHeight)
        assertEquals(2, queuedKinds().count { it == OutboxKind.SETTINGS })
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun clearingTheCacheKeepsQueuedWritesSessionAndCursor() = runBlocking {
        seedSettings()
        database.articleMetaDao().upsert(articleMetaEntity("a"))
        database.articlePayloadDao().upsert(articlePayloadEntity("a"))
        settingsRepository.update(SettingsPatch(vocabAssist = false))
        val queuedBefore = database.outboxDao().getAll().size
        assertEquals(1, queuedBefore)

        viewModel.clearCache()

        val stats = database.localStoreDao().cacheStats()
        assertEquals(0, stats.payloads)
        assertEquals(1, stats.articles)
        assertEquals(queuedBefore, database.outboxDao().getAll().size)
        assertEquals(TEST_TOKEN, harness.authStore.snapshot().authToken)
        assertEquals(false, settingsRepository.current()?.vocabAssist)
        assertEquals("seed-cursor", database.syncStateDao().get()?.cursor)
        assertEquals(SettingsNotice.CacheCleared, viewModel.state.value.notice)
    }

    @Test
    fun forceFullResyncClearsTheCursorAndRequestsAFullPull() = runBlocking {
        harness.enqueue(configJson(cursor = "2026-08-01T00:00:00Z"))
        harness.engine.pull()
        assertEquals("2026-08-01T00:00:00Z", database.syncStateDao().get()?.cursor)
        harness.takeRequest()

        harness.enqueueDisconnect()
        viewModel.forceFullResync()

        val request = harness.takeRequest()
        assertNull(request.requestUrl?.queryParameter("since"))
        assertNull(database.syncStateDao().get()?.cursor)
        assertEquals(SettingsNotice.SyncOffline, viewModel.state.value.notice)
    }

    @Test
    fun signingOutOfflineDropsTheSessionAndCancelsTheWorker() = runBlocking {
        harness.server.shutdown()

        viewModel.signOut()

        assertNull(harness.authStore.snapshot().authToken)
        assertEquals(1, scheduler.cancellations)
        assertEquals(SettingsNotice.SignedOut, viewModel.state.value.notice)
    }

    @Test
    fun switchingServerWipesTheOldCacheAndSession() = runBlocking {
        seedSettings()
        database.articleMetaDao().upsert(articleMetaEntity("a"))
        settingsRepository.update(SettingsPatch(vocabAssist = false))
        val audioDir = seedAudioCache("inactive-job", bytes = 1024)

        viewModel.switchServer("https://other.example.com")

        val auth = harness.authStore.snapshot()
        assertEquals("https://other.example.com", auth.serverUrl)
        assertNull(auth.authToken)
        assertNull(database.syncStateDao().get())
        assertEquals(0, database.localStoreDao().cacheStats().articles)
        assertTrue(database.outboxDao().getAll().isEmpty())
        assertFalse(audioDir.exists())
        assertEquals(1, scheduler.cancellations)
        assertEquals(SettingsNotice.ServerSwitched, viewModel.state.value.notice)
    }

    @Test
    fun storageCountsTemporaryAudioAndClearCacheDropsIt() = runBlocking {
        val audioDir = seedAudioCache("old-job", bytes = 2048)
        viewModel.refreshStorage()
        assertEquals(2048L, viewModel.state.value.storage.audioCacheBytes)

        viewModel.clearCache()

        assertFalse(audioDir.exists())
        assertEquals(0L, viewModel.state.value.storage.audioCacheBytes)
        assertEquals(SettingsNotice.CacheCleared, viewModel.state.value.notice)
    }

    @Test
    fun switchingToAnAddressWithoutASchemeUsesHttps() = runBlocking {
        seedSettings()

        viewModel.switchServer("other.example.com")

        assertEquals("https://other.example.com", harness.authStore.snapshot().serverUrl)
        assertEquals(SettingsNotice.ServerSwitched, viewModel.state.value.notice)
    }

    @Test
    fun switchingToAnInvalidAddressChangesNothing() = runBlocking {
        seedSettings()
        val before = harness.authStore.snapshot()

        viewModel.switchServer("ftp://reader.example.com")

        assertEquals(SettingsNotice.InvalidInput(SettingsInput.SERVER_URL), viewModel.state.value.notice)
        assertEquals(before, harness.authStore.snapshot())
        assertEquals("seed-cursor", database.syncStateDao().get()?.cursor)
    }

    @Test
    fun backgroundIntervalIsClampedAndReschedulesTheWorker() = runBlocking {
        viewModel.applyBackgroundInterval(60)
        assertEquals(60, devicePrefs.current().backgroundSyncIntervalMinutes)
        assertEquals(1, scheduler.periodicRequests)

        viewModel.applyBackgroundInterval(5)

        assertEquals(15, devicePrefs.current().backgroundSyncIntervalMinutes)
        assertEquals(2, scheduler.periodicRequests)
    }

    @Test
    fun downloadAllOfflineFetchesMissingBodiesAndReportsTheCount() = runBlocking {
        seedEnrichedArticle("a", enrichedAt = "2026-01-01T00:00:00Z")
        seedEnrichedArticle("b", enrichedAt = "2026-01-02T00:00:00Z")
        harness.enqueue(articlePayloadJson("a"))
        harness.enqueue(articlePayloadJson("b"))

        viewModel.downloadAllOffline()

        assertNotNull(database.articlePayloadDao().getById("a"))
        assertNotNull(database.articlePayloadDao().getById("b"))
        assertEquals(2, database.localStoreDao().cacheStats().payloads)
        assertEquals(SettingsNotice.OfflineDownloaded(2), viewModel.state.value.notice)
        assertNull(viewModel.state.value.task)
        assertNull(viewModel.state.value.offlineDownload)
    }

    @Test
    fun downloadAllOfflineStopsAtTheFirstOfflineFailure() = runBlocking {
        seedEnrichedArticle("a", enrichedAt = "2026-01-01T00:00:00Z")
        harness.enqueueDisconnect()

        viewModel.downloadAllOffline()

        assertNull(database.articlePayloadDao().getById("a"))
        assertEquals(SettingsNotice.OfflineDownloadOffline, viewModel.state.value.notice)
        assertNull(viewModel.state.value.task)
    }

    @Test
    fun downloadAllOfflineWithNothingMissingReportsZero() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("a"))
        database.articlePayloadDao().upsert(articlePayloadEntity("a"))

        viewModel.downloadAllOffline()

        assertEquals(SettingsNotice.OfflineDownloaded(0), viewModel.state.value.notice)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun testConnectionReportsAReachableServer() = runBlocking {
        harness.enqueue(configJson())

        viewModel.testConnection()

        assertEquals(SettingsNotice.ConnectionOk, viewModel.state.value.notice)
        assertEquals(1, harness.server.requestCount)
    }

    @Test
    fun standaloneClearCacheKeepsTheCachedArticleBodies() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        database.articleMetaDao().upsert(articleMetaEntity("a"))
        database.articlePayloadDao().upsert(articlePayloadEntity("a"))

        viewModel.clearCache()

        val stats = database.localStoreDao().cacheStats()
        assertEquals(1, stats.articles)
        assertEquals(1, stats.payloads)
        assertEquals(SettingsNotice.ImageCacheCleared, viewModel.state.value.notice)
    }

    @Test
    fun serverClearCacheStillDropsTheCachedBodies() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("a"))
        database.articlePayloadDao().upsert(articlePayloadEntity("a"))

        viewModel.clearCache()

        assertEquals(0, database.localStoreDao().cacheStats().payloads)
        assertEquals(SettingsNotice.CacheCleared, viewModel.state.value.notice)
    }

    @Test
    fun standaloneHidesTheServerOnlySections() {
        assertEquals(
            listOf(
                SettingsSection.READING,
                SettingsSection.APPEARANCE,
                SettingsSection.LLM,
                SettingsSection.AUDIO,
                SettingsSection.DEVICE,
                SettingsSection.STORAGE,
                SettingsSection.APP_LOG
            ),
            settingsSectionsFor(AppMode.LOCAL)
        )
        assertEquals(SettingsSection.entries.toList(), settingsSectionsFor(AppMode.SERVER))
        assertEquals(SettingsSection.entries.toList(), settingsSectionsFor(AppMode.UNCONFIGURED))
    }

    @Test
    fun imagePrefetchTogglesStayOnTheDevice() = runBlocking {
        viewModel.applyPrefetchImages(false)
        viewModel.applyPrefetchImagesWifiOnly(true)

        val prefs = devicePrefs.current()
        assertFalse(prefs.prefetchImages)
        assertTrue(prefs.prefetchImagesWifiOnly)
        assertTrue(queuedKinds().isEmpty())
    }

    @Test
    fun errorReportsStayOffUntilTheUserOptsIn() = runBlocking {
        assertFalse(devicePrefs.current().sendErrorReports)
        assertTrue(viewModel.state.value.telemetryAvailable)

        viewModel.applySendErrorReports(true)

        assertEquals(listOf(true), telemetryConsent.applied)
    }

    @Test
    fun theHubStateTracksTheOperationMode() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)

        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && viewModel.state.value.mode != AppMode.LOCAL) {
            dispatcher.scheduler.runCurrent()
            Thread.sleep(10)
        }

        assertEquals(AppMode.LOCAL, viewModel.state.value.mode)
    }

    private fun seedAudioCache(jobId: String, bytes: Int): File {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(File(context.cacheDir, TranscriptionRepository.CACHE_DIR_NAME), jobId)
        dir.mkdirs()
        File(dir, "chunk_000.mp3").writeBytes(ByteArray(bytes))
        return dir
    }

    private suspend fun seedSettings(cefr: String = "B1", minDifficulty: String = "B2", ttl: Int = 72) {
        val settings = DeepReaderJson.decodeFromString<Settings>(settingsJson(cefrLevel = cefr)).copy(
            minDifficultyToHighlight = minDifficulty,
            publicPageTtlHours = ttl
        )
        database.syncStateDao().upsert(SyncStateEntity(settings = settings, cursor = "seed-cursor"))
    }

    private suspend fun seedEnrichedArticle(id: String, enrichedAt: String) {
        database.articleMetaDao().upsert(
            articleMetaEntity(
                id = id,
                status = ArticleStatus.ENRICHED,
                enrichedAt = enrichedAt,
                enrichmentVersion = 1
            )
        )
    }

    private suspend fun queuedKinds(): List<OutboxKind> = database.outboxDao().getAll().map { it.kind }

    private suspend inline fun <reified T : OutboxPayload> queued(): T =
        OutboxPayloads.decode(database.outboxDao().getAll().last().payloadJson) as T
}

/** Records consent changes instead of touching the Sentry SDK. */
private class FakeTelemetryConsent : TelemetryConsent {
    override val isAvailable: Boolean = true
    val applied = mutableListOf<Boolean>()

    override suspend fun start() = Unit

    override suspend fun setEnabled(enabled: Boolean) {
        applied += enabled
    }
}

/** Extractor stub: the storage tests only measure and delete cached audio. */
private class NoopYoutubeAudioExtractor : YoutubeAudioExtractor {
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

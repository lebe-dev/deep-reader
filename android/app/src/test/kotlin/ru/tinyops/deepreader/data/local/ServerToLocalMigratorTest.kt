package ru.tinyops.deepreader.data.local

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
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
import ru.tinyops.deepreader.core.ingest.UrlNormalizer
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.SentryConfig
import ru.tinyops.deepreader.core.model.ServerInfo
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.db.ProgressEntity
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.db.ThreadCollapseEntity
import ru.tinyops.deepreader.data.db.VocabEntryEntity
import ru.tinyops.deepreader.data.images.ArticleImageFetcher
import ru.tinyops.deepreader.data.images.ArticleImagePrefetcher
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.repo.OutboxWriter
import ru.tinyops.deepreader.data.sync.CONFIG_SERVER_INFO
import ru.tinyops.deepreader.data.sync.FakeLocalPipelineScheduler
import ru.tinyops.deepreader.data.sync.FakeNetworkMonitor
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.SyncHarness
import ru.tinyops.deepreader.data.sync.articleMetaEntity
import ru.tinyops.deepreader.data.sync.articlePayloadEntity
import ru.tinyops.deepreader.data.sync.articlePayloadJson

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerToLocalMigratorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness
    private lateinit var scheduler: FakeSyncWorkScheduler
    private lateinit var localScheduler: FakeLocalPipelineScheduler
    private lateinit var scope: CoroutineScope
    private lateinit var migrator: ServerToLocalMigrator

    private val database get() = harness.database

    @Before
    fun setUp() {
        harness = SyncHarness(File(tempFolder.root, "disconnect"))
        scheduler = FakeSyncWorkScheduler()
        localScheduler = FakeLocalPipelineScheduler()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val prefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device.preferences_pb"), scope)
        )
        val prefetcher = ArticleImagePrefetcher(prefs, FakeNetworkMonitor(), ArticleImageFetcher { })
        val articles = ArticleRepository(
            database,
            harness.api,
            OutboxWriter(database, scheduler),
            harness.authStore,
            prefs,
            localScheduler
        )
        migrator = ServerToLocalMigrator(
            api = harness.api,
            database = database,
            authStore = harness.authStore,
            syncEngine = harness.engine,
            syncWorkScheduler = scheduler,
            networkMonitor = FakeNetworkMonitor(),
            articles = articles,
            imagePrefetcher = prefetcher
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        harness.close()
    }

    @Test
    fun preflightReportsCachedMissingAndQueuedCounts() = runBlocking {
        database.articleMetaDao().upsert(enrichedMeta("cached"))
        database.articleMetaDao().upsert(enrichedMeta("missing"))
        database.articlePayloadDao().upsert(articlePayloadEntity("cached", syncedUpdatedAt = ENRICHED_AT))
        insertManualLookup("a1", translation = "")

        val preflight = migrator.preflight()

        assertEquals(1, preflight.cachedArticlesCount)
        assertEquals(2, preflight.totalArticlesCount)
        assertEquals(1, preflight.missingPayloadsCount)
        assertEquals(1, preflight.pendingOutboxCount)
        assertTrue(preflight.online)
    }

    @Test
    fun disconnectKeepsTheLibraryAndDropsServerState() = runBlocking {
        database.articleMetaDao().upsert(
            articleMetaEntity("a1").copy(
                sourceUrl = "https://Example.com/post?utm_source=feed",
                publicUrl = "https://public.example/a1"
            )
        )
        database.articlePayloadDao().upsert(articlePayloadEntity("a1"))
        database.progressDao().upsert(ProgressEntity("a1", 42, false, OLD_TS))
        database.threadCollapseDao().upsert(ThreadCollapseEntity("a1", listOf(3, 7), OLD_TS))
        database.vocabDao().upsert(vocabEntity("word:ru:resilient"))
        database.syncStateDao().upsert(
            SyncStateEntity(
                cursor = "cursor-1",
                settings = SettingsDefaults.defaultSettings(),
                serverInfo = DeepReaderJson.decodeFromString<ServerInfo>(CONFIG_SERVER_INFO),
                sentryConfig = SentryConfig(dsn = "dsn", environment = "env", release = "1")
            )
        )
        insertManualLookup("a1", translation = "")
        insertManualLookup("a1", translation = "already translated")
        harness.enqueueNoContent()

        val report = migrator.disconnectToLocal(syncPendingFirst = false, downloadMissingFirst = false) { }

        assertEquals(1, report.convertedLookups)
        assertEquals(1, database.pendingTranslationDao().count())
        assertEquals("word:ru:resilient", database.pendingTranslationDao().nextBatch(10).single().entryKey)
        assertEquals(0, database.outboxDao().count())
        val state = assertNotNull(database.syncStateDao().get())
        assertNull(state.cursor)
        assertNull(state.serverInfo)
        assertNull(state.sentryConfig)
        assertNotNull(state.settings)
        val meta = assertNotNull(database.articleMetaDao().getById("a1"))
        assertEquals("", meta.publicUrl)
        assertEquals(
            UrlNormalizer.urlHash(UrlNormalizer.normalizeUrl("https://Example.com/post?utm_source=feed")),
            meta.urlHash
        )
        assertNotNull(database.articlePayloadDao().getById("a1"))
        assertEquals(42, database.progressDao().getById("a1")?.position)
        assertEquals(listOf(3, 7), database.threadCollapseDao().getById("a1")?.collapsed)
        assertNotNull(database.vocabDao().getByKey("word:ru:resilient"))
        assertEquals(1, scheduler.cancellations)
        val auth = harness.authStore.snapshot()
        assertEquals(AppMode.LOCAL, auth.mode)
        assertNull(auth.authToken)
        assertNull(auth.username)
        assertNull(auth.serverUrl)
    }

    @Test
    fun disconnectBackfillsTheTextHashForArticlesWithoutAnAddress() = runBlocking {
        database.articleMetaDao().upsert(
            articleMetaEntity("t1").copy(sourceUrl = "", publicUrl = "https://public.example/t1")
        )
        database.articlePayloadDao().upsert(articlePayloadEntity("t1").copy(originalText = "Some pasted text"))
        harness.enqueueNoContent()

        migrator.disconnectToLocal(syncPendingFirst = false, downloadMissingFirst = false) { }

        val meta = assertNotNull(database.articleMetaDao().getById("t1"))
        assertEquals(UrlNormalizer.urlHash("text:Some pasted text"), meta.urlHash)
        assertEquals("", meta.publicUrl)
    }

    @Test
    fun aRejectedLogoutStillCompletesTheSwitch() = runBlocking {
        harness.enqueue("""{"error":"unauthorized"}""", code = 401)

        migrator.disconnectToLocal(syncPendingFirst = false, downloadMissingFirst = false) { }

        assertEquals(AppMode.LOCAL, harness.authStore.snapshot().mode)
        assertEquals(1, scheduler.cancellations)
    }

    @Test
    fun disconnectDownloadsMissingBodiesWhenAsked() = runBlocking {
        database.articleMetaDao().upsert(enrichedMeta("a1"))
        harness.enqueue(articlePayloadJson("a1", enrichmentVersion = 1))
        harness.enqueueNoContent()
        val progress = mutableListOf<String>()

        val report = migrator.disconnectToLocal(syncPendingFirst = false, downloadMissingFirst = true) {
            progress += it
        }

        assertNotNull(database.articlePayloadDao().getById("a1"))
        assertEquals(0, report.stillMissingPayloads)
        assertTrue(progress.any { it.startsWith("Downloading articles (1/1)") })
        val first = harness.takeRequest()
        assertEquals("/api/articles/a1", first.requestUrl?.encodedPath)
        assertEquals("/api/logout", harness.takeRequest().requestUrl?.encodedPath)
    }

    private fun enrichedMeta(id: String) = articleMetaEntity(
        id,
        status = ArticleStatus.ENRICHED,
        enrichedAt = ENRICHED_AT,
        enrichmentVersion = 1
    )

    private suspend fun insertManualLookup(articleId: String, translation: String) {
        val event = LookupEvent(
            id = "evt-${translation.length}-$articleId",
            entryKey = "word:ru:resilient",
            kind = "word",
            articleId = articleId,
            articleTitle = "Article",
            spanStart = translation.length,
            spanEnd = translation.length + 5,
            surface = "resilient",
            lemma = "resilient",
            translation = translation,
            context = "context",
            occurredAt = OLD_TS
        )
        database.outboxDao().insert(
            OutboxEntity(
                kind = OutboxKind.MANUAL_LOOKUP,
                payloadJson = OutboxPayloads.encode(OutboxPayload.Lookup(event)),
                createdAt = OLD_TS
            )
        )
    }

    private companion object {
        const val OLD_TS = "2026-01-01T00:00:00Z"
        const val ENRICHED_AT = "2026-01-02T00:00:00Z"
    }
}

internal fun vocabEntity(entryKey: String): VocabEntryEntity = VocabEntryEntity(
    entryKey = entryKey,
    kind = "word",
    lemma = "resilient",
    targetLang = "ru",
    surfaceForms = listOf("resilient"),
    count = 2,
    firstSeen = "2026-01-01T00:00:00Z",
    lastSeen = "2026-01-02T00:00:00Z",
    latestTranslation = "sturdy",
    latestCefrLevel = "B2",
    latestPhraseType = null,
    latestContext = "context",
    latestArticleId = "a1",
    latestArticleTitle = "Article",
    latestSource = "tap",
    updatedAt = "2026-01-02T00:00:00Z"
)

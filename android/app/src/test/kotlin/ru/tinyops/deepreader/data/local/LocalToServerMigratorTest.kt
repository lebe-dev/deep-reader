package ru.tinyops.deepreader.data.local

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import ru.tinyops.deepreader.core.model.LookupBatchRequest
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.db.LocalLookupDedupeEntity
import ru.tinyops.deepreader.data.db.PendingTranslationEntity
import ru.tinyops.deepreader.data.db.ProgressEntity
import ru.tinyops.deepreader.data.db.ThreadCollapseEntity
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.repo.OutboxWriter
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.repo.TranscriptionQueueCleaner
import ru.tinyops.deepreader.data.sync.FakeLocalPipelineScheduler
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.SyncHarness
import ru.tinyops.deepreader.data.sync.TEST_TOKEN
import ru.tinyops.deepreader.data.sync.articleJson
import ru.tinyops.deepreader.data.sync.articleMetaEntity
import ru.tinyops.deepreader.data.sync.articlePayloadEntity
import ru.tinyops.deepreader.data.sync.configJson
import ru.tinyops.deepreader.data.sync.settingsJson
import ru.tinyops.deepreader.di.NetworkModule

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalToServerMigratorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness
    private lateinit var scheduler: FakeSyncWorkScheduler
    private lateinit var localScheduler: FakeLocalPipelineScheduler
    private lateinit var scope: CoroutineScope
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var migrator: LocalToServerMigrator
    private var transcriptionClears = 0

    private val database get() = harness.database
    private val serverUrl get() = harness.server.url("/").toString().trimEnd('/')
    private val session get() = CandidateSession(
        serverUrl = serverUrl,
        authToken = TEST_TOKEN,
        username = "eugene",
        initialized = false
    )

    @Before
    fun setUp() = runBlocking {
        harness = SyncHarness(File(tempFolder.root, "migrate"))
        scheduler = FakeSyncWorkScheduler()
        localScheduler = FakeLocalPipelineScheduler()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        settingsRepository = SettingsRepository(database, OutboxWriter(database, scheduler), harness.authStore)
        migrator = buildMigrator(ImportUploadStrategy(ServerIngestUploadStrategy()))
        harness.authStore.setMode(AppMode.LOCAL)
    }

    @After
    fun tearDown() {
        scope.cancel()
        harness.close()
    }

    @Test
    fun mergeUploadsArticlesAndReplaysStateAgainstServerIds() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("local-1").copy(pinned = true))
        database.progressDao().upsert(ProgressEntity("local-1", 42, true, PROGRESS_TS))
        database.threadCollapseDao().upsert(ThreadCollapseEntity("local-1", listOf(4, 9), COLLAPSE_TS))
        harness.enqueue("""{"id":"srv-1","status":"queued"}""", code = 201)
        harness.enqueueNoContent()
        harness.enqueue("""{"applied":true}""")
        harness.enqueue("""{"applied":true}""")
        harness.enqueue(configJson(articles = "[${articleJson("srv-1")}]"))

        val report = migrator.merge(session, overwriteServerSettings = false) { }

        assertTrue(report.finalized)
        assertEquals(1, report.articlesUploaded)
        assertEquals(0, report.articlesFailed)
        val upload = harness.takeRequest()
        assertEquals("POST", upload.method)
        assertEquals("/api/articles", upload.requestUrl?.encodedPath)
        assertTrue(upload.body.readUtf8().contains("https://example.com/local-1"))
        val pin = harness.takeRequest()
        assertEquals("/api/articles/srv-1/pin", pin.requestUrl?.encodedPath)
        assertTrue(pin.body.readUtf8().contains("\"pinned\":true"))
        val progress = harness.takeRequest()
        assertEquals("/api/articles/srv-1/progress", progress.requestUrl?.encodedPath)
        assertTrue(progress.body.readUtf8().contains("\"position\":42"))
        val collapse = harness.takeRequest()
        assertEquals("/api/articles/srv-1/collapse", collapse.requestUrl?.encodedPath)
        assertTrue(collapse.body.readUtf8().contains("\"collapsed\":[4,9]"))
        assertEquals("/api/config", harness.takeRequest().requestUrl?.encodedPath)
        assertNull(database.articleMetaDao().getById("local-1"))
        assertNotNull(database.articleMetaDao().getById("srv-1"))
        val auth = harness.authStore.snapshot()
        assertEquals(AppMode.SERVER, auth.mode)
        assertEquals(serverUrl, auth.serverUrl)
        assertEquals(TEST_TOKEN, auth.authToken)
        assertEquals("eugene", auth.username)
        assertEquals(1, scheduler.periodicRequests)
        assertEquals(0, database.outboxDao().count())
    }

    @Test
    fun mergeImportsTheEnrichedPayloadAndReplaysStateOnTheReturnedId() = runBlocking<Unit> {
        database.articleMetaDao().upsert(articleMetaEntity("local-1").copy(pinned = true))
        database.articlePayloadDao().upsert(
            articlePayloadEntity("local-1").copy(
                originalText = "The quick fox",
                tokens = listOf(Token(0, "The", 0, 3, "the"), Token(1, "quick", 4, 9, "quick")),
                enrichment = Enrichment(
                    difficultWords = listOf(DifficultWord(1, "quick", "bystryy", "B2"))
                ),
                summary = "Abstract",
                llmModel = "local-model",
                enrichmentCoverage = 0.5
            )
        )
        database.progressDao().upsert(ProgressEntity("local-1", 42, true, PROGRESS_TS))
        harness.enqueue(articleJson("srv-1", status = ArticleStatus.ENRICHED), code = 201)
        harness.enqueueNoContent()
        harness.enqueue("""{"applied":true}""")
        harness.enqueue(configJson(articles = "[${articleJson("srv-1", status = ArticleStatus.ENRICHED)}]"))

        val report = migrator.merge(session, overwriteServerSettings = false) { }

        assertTrue(report.finalized)
        assertEquals(1, report.articlesUploaded)
        val import = harness.takeRequest()
        assertEquals("POST", import.method)
        assertEquals("/api/articles/import", import.requestUrl?.encodedPath)
        val body = import.body.readUtf8()
        assertTrue(body.contains("\"original_text\":\"The quick fox\""))
        assertTrue(body.contains("\"tokens\":[{\"index\":0,\"text\":\"The\""))
        assertTrue(body.contains("\"difficult_words\":[{\"token_index\":1"))
        assertTrue(body.contains("\"summary\":\"Abstract\""))
        assertTrue(body.contains("\"llm_model\":\"local-model\""))
        assertTrue(body.contains("\"pinned\":true"))
        assertEquals("/api/articles/srv-1/pin", harness.takeRequest().requestUrl?.encodedPath)
        assertEquals("/api/articles/srv-1/progress", harness.takeRequest().requestUrl?.encodedPath)
        assertEquals("/api/config", harness.takeRequest().requestUrl?.encodedPath)
        assertNull(database.articleMetaDao().getById("local-1"))
        assertNotNull(database.articleMetaDao().getById("srv-1"))
    }

    @Test
    fun mergeUsesTheServerIdReturnedByADeduplicationHit() = runBlocking<Unit> {
        database.articleMetaDao().upsert(articleMetaEntity("local-1").copy(pinned = true))
        database.articlePayloadDao().upsert(
            articlePayloadEntity("local-1").copy(
                originalText = "The quick fox",
                tokens = listOf(Token(0, "The", 0, 3, "the"))
            )
        )
        harness.enqueue(articleJson("srv-9", status = ArticleStatus.ENRICHED), code = 200)
        harness.enqueueNoContent()
        harness.enqueue(configJson(articles = "[${articleJson("srv-9", status = ArticleStatus.ENRICHED)}]"))

        val report = migrator.merge(session, overwriteServerSettings = false) { }

        assertTrue(report.finalized)
        assertEquals(1, report.articlesUploaded)
        assertEquals("/api/articles/import", harness.takeRequest().requestUrl?.encodedPath)
        assertEquals("/api/articles/srv-9/pin", harness.takeRequest().requestUrl?.encodedPath)
        assertEquals("/api/config", harness.takeRequest().requestUrl?.encodedPath)
        assertNotNull(database.articleMetaDao().getById("srv-9"))
    }

    @Test
    fun mergeFallsBackToIngestWhenTheServerHasNoImportEndpoint() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("local-1"))
        database.articlePayloadDao().upsert(
            articlePayloadEntity("local-1").copy(
                originalText = "First body",
                tokens = listOf(Token(0, "First", 0, 5))
            )
        )
        database.articleMetaDao().upsert(articleMetaEntity("local-2"))
        database.articlePayloadDao().upsert(
            articlePayloadEntity("local-2").copy(
                originalText = "Second body",
                tokens = listOf(Token(0, "Second", 0, 6))
            )
        )
        harness.enqueue("""{"error":"not found"}""", code = 404)
        harness.enqueue("""{"id":"srv-1","status":"queued"}""", code = 201)
        harness.enqueue("""{"id":"srv-2","status":"queued"}""", code = 201)
        harness.enqueue(configJson(articles = "[${articleJson("srv-1")},${articleJson("srv-2")}]"))

        val report = migrator.merge(session, overwriteServerSettings = false) { }

        assertTrue(report.finalized)
        assertEquals(2, report.articlesUploaded)
        assertEquals("/api/articles/import", harness.takeRequest().requestUrl?.encodedPath)
        val ingestBodies = listOf(harness.takeRequest(), harness.takeRequest()).map { request ->
            assertEquals("/api/articles", request.requestUrl?.encodedPath)
            request.body.readUtf8()
        }
        assertTrue(ingestBodies.any { it.contains("https://example.com/local-1") })
        assertTrue(ingestBodies.any { it.contains("https://example.com/local-2") })
        assertEquals("/api/config", harness.takeRequest().requestUrl?.encodedPath)
        assertEquals(4, harness.server.requestCount)
    }

    @Test
    fun importStrategySendsOversizedArticlesThroughIngest() = runBlocking {
        harness.enqueue("""{"id":"srv-1","status":"queued"}""", code = 201)
        val strategy = ImportUploadStrategy(ServerIngestUploadStrategy())

        val serverId = strategy.upload(
            harness.api,
            articleMetaEntity("local-1"),
            articlePayloadEntity("local-1").copy(
                originalText = "a".repeat(OVERSIZED_TEXT_BYTES),
                tokens = listOf(Token(0, "a", 0, 1))
            )
        )

        assertEquals("srv-1", serverId)
        val upload = harness.takeRequest()
        assertEquals("/api/articles", upload.requestUrl?.encodedPath)
        assertEquals(1, harness.server.requestCount)
    }

    @Test
    fun rejectedImportLeavesTheInstallStandalone() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("local-1"))
        database.articlePayloadDao().upsert(
            articlePayloadEntity("local-1").copy(
                originalText = "The quick fox",
                tokens = listOf(Token(0, "The", 0, 3, "the"))
            )
        )
        harness.enqueue("""{"error":"token offsets do not match"}""", code = 400)

        val report = migrator.merge(session, overwriteServerSettings = false) { }

        assertFalse(report.finalized)
        assertEquals(1, report.articlesFailed)
        assertEquals(0, report.articlesUploaded)
        assertNotNull(database.articleMetaDao().getById("local-1"))
        assertEquals(AppMode.LOCAL, harness.authStore.snapshot().mode)
        assertEquals(1, harness.server.requestCount)
    }

    @Test
    fun mergeUploadsPastedTextWithoutAnAddress() = runBlocking {
        database.articleMetaDao().upsert(
            articleMetaEntity("local-1").copy(sourceUrl = "", title = "Pasted", pinned = false)
        )
        database.articlePayloadDao().upsert(articlePayloadEntity("local-1").copy(originalText = "Pasted body"))
        harness.enqueue("""{"id":"srv-1","status":"queued"}""", code = 201)
        harness.enqueue(configJson(articles = "[${articleJson("srv-1")}]"))

        val report = migrator.merge(session, overwriteServerSettings = false) { }

        assertTrue(report.finalized)
        val upload = harness.takeRequest()
        val body = upload.body.readUtf8()
        assertTrue(body.contains("\"text\":\"Pasted body\""))
        assertTrue(body.contains("\"title\":\"Pasted\""))
        assertEquals("/api/config", harness.takeRequest().requestUrl?.encodedPath)
    }

    @Test
    fun ingestUploadsAnAudioTranscriptAsText() = runBlocking {
        harness.enqueue("""{"id":"srv-1","status":"queued"}""", code = 201)
        val meta = articleMetaEntity("local-1").copy(
            sourceUrl = "https://www.youtube.com/watch?v=vid00000001",
            sourceType = SourceType.AUDIO,
            author = "Channel"
        )
        val payload = articlePayloadEntity("local-1").copy(
            originalText = "## Intro\nThe transcript body",
            contentFormat = "markdown",
            sourceType = SourceType.AUDIO,
            author = "Channel"
        )

        val serverId = ServerIngestUploadStrategy().upload(harness.api, meta, payload)

        assertEquals("srv-1", serverId)
        val upload = harness.takeRequest()
        assertEquals("POST", upload.method)
        assertEquals("/api/articles", upload.requestUrl?.encodedPath)
        val body = upload.body.readUtf8()
        assertTrue(body.contains("\"text\":\"## Intro\\nThe transcript body\""))
        assertTrue(body.contains("\"title\":\"Article local-1\""))
        assertTrue(body.contains("\"url\":\"https://www.youtube.com/watch?v=vid00000001\""))
        assertTrue(body.contains("\"author\":\"Channel\""))
        assertTrue(body.contains("\"source_type\":\"audio\""))
    }

    @Test
    fun mergeUploadsAnAudioTranscriptEvenWhenTheImportFails() = runBlocking<Unit> {
        database.articleMetaDao().upsert(
            articleMetaEntity("local-1").copy(
                sourceUrl = "https://www.youtube.com/watch?v=vid00000001",
                sourceType = SourceType.AUDIO,
                author = "Channel"
            )
        )
        database.articlePayloadDao().upsert(
            articlePayloadEntity("local-1").copy(
                originalText = "Transcript body",
                contentFormat = "markdown",
                sourceType = SourceType.AUDIO,
                author = "Channel",
                tokens = listOf(Token(0, "Transcript", 0, 10, "transcript"))
            )
        )
        harness.enqueue("""{"error":"not found"}""", code = 404)
        harness.enqueue("""{"id":"srv-1","status":"queued"}""", code = 201)
        harness.enqueue(configJson(articles = "[${articleJson("srv-1")}]"))

        val report = migrator.merge(session, overwriteServerSettings = false) { }

        assertTrue(report.finalized)
        assertEquals("/api/articles/import", harness.takeRequest().requestUrl?.encodedPath)
        val ingest = harness.takeRequest()
        assertEquals("/api/articles", ingest.requestUrl?.encodedPath)
        val body = ingest.body.readUtf8()
        assertTrue(body.contains("\"text\":\"Transcript body\""))
        assertTrue(body.contains("\"source_type\":\"audio\""))
        assertEquals("/api/config", harness.takeRequest().requestUrl?.encodedPath)
    }

    @Test
    fun mergeUploadsVocabularyInBatchesOfTwoHundredWithStableIds() = runBlocking {
        val entries = (1..201).map { index ->
            vocabEntity("word:ru:w$index").copy(
                count = 1,
                surfaceForms = listOf("w$index"),
                latestTranslation = "t$index",
                latestArticleId = "local-1"
            )
        }
        entries.forEach { database.vocabDao().upsert(it) }
        harness.enqueue("""{"accepted":200}""")
        harness.enqueue("""{"accepted":1}""")
        harness.enqueue(configJson())

        val report = migrator.merge(session, overwriteServerSettings = false) { }

        assertTrue(report.finalized)
        assertEquals(201, report.vocabEventsAccepted)
        val first = harness.takeRequest()
        assertEquals("/api/lookups", first.requestUrl?.encodedPath)
        val firstBatch = DeepReaderJson.decodeFromString<LookupBatchRequest>(first.body.readUtf8())
        assertEquals(200, firstBatch.events.size)
        val secondBatch = DeepReaderJson.decodeFromString<LookupBatchRequest>(harness.takeRequest().body.readUtf8())
        assertEquals(1, secondBatch.events.size)
        val expected = buildMigrationLookupEvents(entries.first()).single()
        val uploaded = (firstBatch.events + secondBatch.events).first { it.entryKey == expected.entryKey }
        assertEquals(expected.id, uploaded.id)
        assertEquals(expected.spread(), uploaded.spanStart)
        assertEquals("t1", uploaded.translation)
        assertEquals(buildMigrationLookupEvents(entries.first()), buildMigrationLookupEvents(entries.first()))
        assertEquals("/api/config", harness.takeRequest().requestUrl?.encodedPath)
    }

    @Test
    fun mergeUploadsSettingsOnlyWhenRequested() = runBlocking {
        harness.enqueue(settingsJson())
        harness.enqueue(configJson())

        val report = migrator.merge(session, overwriteServerSettings = true) { }

        assertTrue(report.finalized)
        assertTrue(report.settingsApplied)
        val patch = harness.takeRequest()
        assertEquals("PATCH", patch.method)
        assertEquals("/api/settings", patch.requestUrl?.encodedPath)
        val body = patch.body.readUtf8()
        assertTrue(body.contains("\"cefr_level\""))
        assertFalse(body.contains("llm_model"))
        assertEquals("/api/config", harness.takeRequest().requestUrl?.encodedPath)
    }

    @Test
    fun aRejectedVocabularyUploadLeavesTheInstallStandalone() = runBlocking {
        database.vocabDao().upsert(vocabEntity("word:ru:resilient"))
        harness.enqueue("""{"error":"unauthorized"}""", code = 401)

        val report = migrator.merge(session, overwriteServerSettings = false) { }

        assertTrue(report.vocabFailed)
        assertFalse(report.finalized)
        assertEquals(AppMode.LOCAL, harness.authStore.snapshot().mode)
        assertEquals(1, harness.server.requestCount)
    }

    @Test
    fun aRejectedSettingsUploadIsReportedButTheSwitchStillCompletes() = runBlocking {
        harness.enqueue("""{"error":"invalid"}""", code = 400)
        harness.enqueue(configJson())

        val report = migrator.merge(session, overwriteServerSettings = true) { }

        assertTrue(report.finalized)
        assertFalse(report.settingsApplied)
        assertEquals(AppMode.SERVER, harness.authStore.snapshot().mode)
    }

    @Test
    fun mergeLeavesSettingsAloneWhenNotRequested() = runBlocking {
        harness.enqueue(configJson())

        val report = migrator.merge(session, overwriteServerSettings = false) { }

        assertTrue(report.finalized)
        assertFalse(report.settingsApplied)
        assertEquals("/api/config", harness.takeRequest().requestUrl?.encodedPath)
        assertEquals(1, harness.server.requestCount)
    }

    @Test
    fun replaceWithServerClearsTheLocalLibrary() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("local-1"))
        database.articlePayloadDao().upsert(articlePayloadEntity("local-1"))
        database.progressDao().upsert(ProgressEntity("local-1", 7, false, PROGRESS_TS))
        database.threadCollapseDao().upsert(ThreadCollapseEntity("local-1", listOf(1), COLLAPSE_TS))
        database.vocabDao().upsert(vocabEntity("word:ru:resilient"))
        database.pendingTranslationDao().insert(
            PendingTranslationEntity(
                entryKey = "word:ru:resilient",
                kind = "word",
                surface = "resilient",
                lemma = "resilient",
                context = "context",
                createdAt = PROGRESS_TS
            )
        )
        database.localLookupDedupeDao().insert(LocalLookupDedupeEntity("local-1", "word", 0))
        harness.enqueue(configJson())

        val report = migrator.replaceWithServer(session) { }

        assertTrue(report.finalized)
        assertEquals(0, database.articleMetaDao().count())
        assertEquals(0, database.articlePayloadDao().count())
        assertEquals(0, database.progressDao().getAll().size)
        assertEquals(0, database.threadCollapseDao().getAll().size)
        assertEquals(0, database.vocabDao().count())
        assertEquals(0, database.pendingTranslationDao().count())
        assertFalse(database.localLookupDedupeDao().contains("local-1", "word", 0))
        assertEquals(1, transcriptionClears)
        assertEquals(AppMode.SERVER, harness.authStore.snapshot().mode)
        assertEquals("/api/config", harness.takeRequest().requestUrl?.encodedPath)
    }

    @Test
    fun failedArticleLeavesTheInstallStandalone() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("local-1"))
        harness.enqueue("""{"error":"cannot fetch that page"}""", code = 422)

        val report = migrator.merge(session, overwriteServerSettings = false) { }

        assertFalse(report.finalized)
        assertEquals(1, report.articlesFailed)
        assertEquals(0, report.articlesUploaded)
        assertNotNull(database.articleMetaDao().getById("local-1"))
        assertEquals(AppMode.LOCAL, harness.authStore.snapshot().mode)
        assertEquals(1, harness.server.requestCount)
    }

    @Test
    fun cancellationDuringUploadKeepsTheInstallStandalone() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("local-1"))
        val started = CompletableDeferred<Unit>()
        val cancelling = buildMigrator(
            ArticleUploadStrategy { _, _, _ ->
                started.complete(Unit)
                awaitCancellation()
            }
        )

        val job = launch(Dispatchers.IO) { cancelling.merge(session, overwriteServerSettings = false) { } }
        started.await()
        job.cancelAndJoin()

        assertNotNull(database.articleMetaDao().getById("local-1"))
        assertEquals(AppMode.LOCAL, harness.authStore.snapshot().mode)
        assertEquals(0, harness.server.requestCount)
    }

    private fun buildMigrator(uploads: ArticleUploadStrategy): LocalToServerMigrator = LocalToServerMigrator(
        apiFactory = MigrationApiFactory(NetworkModule.providePlainOkHttpClient(), DeepReaderJson),
        database = database,
        authStore = harness.authStore,
        settingsRepository = settingsRepository,
        syncEngine = harness.engine,
        syncWorkScheduler = scheduler,
        localPipelineScheduler = localScheduler,
        uploads = uploads,
        transcriptionCleaner = TranscriptionQueueCleaner { transcriptionClears++ }
    )

    private fun LookupEvent.spread(): Int = entryKey.hashCode() and 0x1FFFFFFF

    private companion object {
        const val PROGRESS_TS = "2026-01-01T00:00:00Z"
        const val COLLAPSE_TS = "2026-01-02T00:00:00Z"
        const val OVERSIZED_TEXT_BYTES = 4 * 1024 * 1024
    }
}

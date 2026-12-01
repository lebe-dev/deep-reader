package ru.tinyops.deepreader.data.work

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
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
import ru.tinyops.deepreader.core.enrich.TokenSpan
import ru.tinyops.deepreader.core.enrich.chunkSpans
import ru.tinyops.deepreader.core.lemma.EnglishLemmatizer
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.model.SentenceTranslation
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.pipeline.PipelineDefaults
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.core.tokenize.Tokenizer
import ru.tinyops.deepreader.data.api.AuthInterceptor
import ru.tinyops.deepreader.data.api.BaseUrlInterceptor
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.NetworkSession
import ru.tinyops.deepreader.data.api.NetworkSessionProvider
import ru.tinyops.deepreader.data.db.ArticleMetaEntity
import ru.tinyops.deepreader.data.db.ArticlePayloadEntity
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.LocalPipelineMode
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.images.ArticleImageFetcher
import ru.tinyops.deepreader.data.images.ArticleImagePrefetcher
import ru.tinyops.deepreader.data.local.ChatCompletionsClient
import ru.tinyops.deepreader.data.local.ExtractorChain
import ru.tinyops.deepreader.data.local.HackerNewsExtractor
import ru.tinyops.deepreader.data.local.LocalExtractorRouter
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
import ru.tinyops.deepreader.data.local.MarkdownNewExtractor
import ru.tinyops.deepreader.data.local.ReadabilityExtractor
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.EncryptedProviderSecretsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedAuthDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedProviderSecretsDataStore
import ru.tinyops.deepreader.data.repo.OutboxWriter
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.sync.FakeNetworkMonitor
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.PassThroughCipher
import ru.tinyops.deepreader.di.NetworkModule
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryArea
import ru.tinyops.deepreader.telemetry.TelemetryConfig
import ru.tinyops.deepreader.telemetry.TelemetrySink

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalPipelineWorkerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: DeepReaderDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var prefs: DevicePrefsStore
    private lateinit var settings: SettingsRepository
    private lateinit var chat: ChatCompletionsClient
    private lateinit var router: LocalExtractorRouter
    private lateinit var imagePrefetcher: ArticleImagePrefetcher
    private lateinit var scheduler: RecordingLocalPipelineScheduler
    private lateinit var notifications: LocalPipelineNotifications
    private lateinit var authStore: EncryptedAuthStore
    private lateinit var outboxWriter: OutboxWriter
    private lateinit var api: DeepReaderApi
    private lateinit var telemetrySink: RecordingTelemetrySink

    private val threadServer = MockWebServer()
    private val markdownServer = MockWebServer()
    private val webServer = MockWebServer()
    private val chatServer = MockWebServer()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, DeepReaderDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        prefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device_prefs.preferences_pb"), scope)
        )
        threadServer.start()
        markdownServer.start()
        webServer.start()
        chatServer.start()

        val secrets = EncryptedProviderSecretsStore(
            createEncryptedProviderSecretsDataStore(File(tempFolder.root, "secrets.enc"), PassThroughCipher, scope)
        )
        val providerStore = LocalLlmProviderStore(database.localProviderDao(), secrets)
        chat = ChatCompletionsClient(providerStore, prefs, OkHttpClient(), DeepReaderJson)
        val auth = EncryptedAuthStore(
            createEncryptedAuthDataStore(File(tempFolder.root, "auth.bin"), PassThroughCipher, scope)
        )
        authStore = auth
        settings = SettingsRepository(database, OutboxWriter(database, FakeSyncWorkScheduler()), auth)
        outboxWriter = OutboxWriter(database, FakeSyncWorkScheduler())
        api = NetworkModule.provideDeepReaderApi(OkHttpClient(), DeepReaderJson)
        telemetrySink = RecordingTelemetrySink()

        val client = OkHttpClient()
        val hackerNews = HackerNewsExtractor(client, DeepReaderJson)
            .withBaseUrl(threadServer.url("/api/v1").toString())
        val chain = ExtractorChain(
            MarkdownNewExtractor(client, DeepReaderJson),
            ReadabilityExtractor(client),
            prefs,
            database.markdownUsageDao()
        )
        router = LocalExtractorRouter(hackerNews, chain)
        imagePrefetcher = ArticleImagePrefetcher(prefs, FakeNetworkMonitor(), ArticleImageFetcher { })
        scheduler = RecordingLocalPipelineScheduler()
        notifications = LocalPipelineNotifications(context)

        runBlocking {
            authStore.enterLocalMode()
            prefs.setLocalMarkdownBaseUrl(markdownServer.url("/").toString())
            prefs.setLocalMarkdownDailyLimit(5)
            prefs.setLocalNormalizeEnabled(false)
            providerStore.create(
                LlmProviderCreateRequest(
                    name = "Local",
                    baseUrl = chatServer.url("/v1").toString(),
                    model = TEST_MODEL,
                    forceJsonObject = false,
                    apiKey = "sk-test-1234"
                )
            )
        }
    }

    @After
    fun tearDown() {
        database.close()
        scope.cancel()
        threadServer.shutdown()
        markdownServer.shutdown()
        webServer.shutdown()
        chatServer.shutdown()
    }

    @Test
    fun aHackerNewsThreadIsFetchedAndEnriched() = runBlocking {
        threadServer.enqueue(MockResponse().setResponseCode(200).setBody(THREAD_BODY))
        chatServer.enqueue(completion(summaryAnswer("A discussion about compilers.")))
        chatServer.enqueue(completion(enrichmentAnswer(Enrichment())))
        insertArticle(sourceUrl = THREAD_URL)

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val meta = requireNotNull(database.articleMetaDao().getById(ARTICLE_ID))
        assertEquals(ArticleStatus.ENRICHED, meta.status)
        assertEquals("Ask HN: Compilers", meta.title)
        assertEquals(SourceType.COMMENTS, meta.sourceType)
        assertEquals("news.ycombinator.com", meta.sourceDomain)
        assertTrue(meta.tokenCount > 0)
        assertEquals(PipelineDefaults.ENRICHMENT_VERSION, meta.enrichmentVersion)
        assertEquals("", meta.progressStage)
        assertEquals(TEST_MODEL, meta.llmModel)

        val payload = requireNotNull(database.articlePayloadDao().getById(ARTICLE_ID))
        assertTrue(payload.originalText.contains("#### alice"))
        assertEquals(SourceType.COMMENTS, payload.sourceType)
        assertNotNull(payload.enrichment)
        assertEquals(payload.tokens.size, meta.tokenCount)
        assertEquals(2, chatServer.requestCount)
        assertEquals(1, threadServer.requestCount)
        assertEquals(0, markdownServer.requestCount)
        assertEquals(0, webServer.requestCount)
    }

    @Test
    fun aFailedConversionIsRefundedAndTheReadabilityFallbackIsEnriched() = runBlocking {
        markdownServer.enqueue(MockResponse().setResponseCode(500))
        webServer.enqueue(htmlResponse())
        chatServer.enqueue(completion(summaryAnswer("How compilers work.")))
        chatServer.enqueue(completion(enrichmentAnswer(Enrichment())))
        insertArticle(sourceUrl = webServer.url("/article").toString())

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val meta = requireNotNull(database.articleMetaDao().getById(ARTICLE_ID))
        assertEquals(ArticleStatus.ENRICHED, meta.status)
        assertEquals("How Compilers Work", meta.title)
        assertEquals(SourceType.ARTICLE, meta.sourceType)
        assertEquals(0, database.markdownUsageDao().get(today())?.unitsUsed ?: 0)
        assertEquals(1, markdownServer.requestCount)
        assertEquals(1, webServer.requestCount)
        assertEquals(2, chatServer.requestCount)
    }

    @Test
    fun serverModeLocalFetchQueuesTheUploadWithoutEnriching() = runBlocking {
        authStore.enterServerMode("http://localhost", "token", "user")
        markdownServer.enqueue(MockResponse().setResponseCode(500))
        webServer.enqueue(htmlResponse())
        insertArticle(
            sourceUrl = webServer.url("/article").toString(),
            localPipeline = LocalPipelineMode.FETCH
        )

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val meta = requireNotNull(database.articleMetaDao().getById(ARTICLE_ID))
        assertEquals(ArticleStatus.FETCHED, meta.status)
        assertEquals(LocalPipelineMode.FETCH, meta.localPipeline)
        assertEquals(0, chatServer.requestCount)
        val entries = database.outboxDao().getAll()
        assertEquals(1, entries.size)
        assertEquals(OutboxKind.IMPORT_ARTICLE, entries.single().kind)
        val payload = OutboxPayloads.decode(entries.single().payloadJson) as OutboxPayload.ImportArticle
        assertEquals(ARTICLE_ID, payload.articleId)
        assertEquals(false, payload.enriched)
        // The upload is the follow-up; the pipeline must not reschedule itself for it.
        assertEquals(0, scheduler.continuationRequests)
    }

    @Test
    fun anArticleAddedDuringARunIsQueuedAsAContinuation() = runBlocking {
        markdownServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val lateUrl = markdownServer.url("/late").toString()
                runBlocking { insertArticle(id = SECOND_ARTICLE_ID, sourceUrl = lateUrl) }
                return MockResponse().setResponseCode(500)
            }
        }
        webServer.enqueue(htmlResponse())
        chatServer.enqueue(completion(summaryAnswer("How compilers work.")))
        chatServer.enqueue(completion(enrichmentAnswer(Enrichment())))
        insertArticle(sourceUrl = webServer.url("/article").toString())

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        assertEquals(1, scheduler.continuationRequests)
        assertEquals(0, scheduler.pipelineRequests)
        assertEquals(ArticleStatus.QUEUED, requireNotNull(database.articleMetaDao().getById(SECOND_ARTICLE_ID)).status)
    }

    @Test
    fun aFailedServerExtractFallsBackToTheOnDeviceExtractor() = runBlocking {
        authStore.enterServerMode(webServer.url("/").toString(), "token", "user")
        val session = NetworkSession(serverUrl = webServer.url("/").toString(), authToken = "token")
        val sessionProvider = object : NetworkSessionProvider {
            override suspend fun session(): NetworkSession = session
        }
        api = NetworkModule.provideDeepReaderApi(
            OkHttpClient.Builder()
                .addInterceptor(BaseUrlInterceptor(sessionProvider))
                .addInterceptor(AuthInterceptor(sessionProvider))
                .build(),
            DeepReaderJson
        )
        webServer.enqueue(MockResponse().setResponseCode(500))
        markdownServer.enqueue(MockResponse().setResponseCode(500))
        webServer.enqueue(htmlResponse())
        chatServer.enqueue(completion(summaryAnswer("How compilers work.")))
        chatServer.enqueue(completion(enrichmentAnswer(Enrichment())))
        insertArticle(
            sourceUrl = webServer.url("/article").toString(),
            localPipeline = LocalPipelineMode.ENRICH
        )

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val meta = requireNotNull(database.articleMetaDao().getById(ARTICLE_ID))
        assertEquals(ArticleStatus.ENRICHED, meta.status)
        assertEquals("How Compilers Work", meta.title)
        assertEquals(2, webServer.requestCount)
        assertEquals(1, markdownServer.requestCount)
    }

    @Test
    fun aBotWallIsBlockedWithoutSpendingACompletion() = runBlocking {
        markdownServer.enqueue(MockResponse().setResponseCode(200).setBody(botWallBody()))
        insertArticle(sourceUrl = webServer.url("/challenge").toString())

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val meta = requireNotNull(database.articleMetaDao().getById(ARTICLE_ID))
        assertEquals(ArticleStatus.BLOCKED, meta.status)
        assertEquals("", meta.progressStage)
        assertTrue(meta.error.contains("bot-verification"))
        assertEquals(0, chatServer.requestCount)
        assertEquals(1, markdownServer.requestCount)
    }

    @Test
    fun pastedTextRunsStraightIntoTheEnrichStage() = runBlocking {
        chatServer.enqueue(completion(summaryAnswer("A short note.")))
        chatServer.enqueue(completion(enrichmentAnswer(Enrichment())))
        insertArticle(sourceUrl = "", status = ArticleStatus.FETCHED, title = "Pasted note")
        insertPayload(status = ArticleStatus.FETCHED, title = "Pasted note", text = PASTED_TEXT)

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val meta = requireNotNull(database.articleMetaDao().getById(ARTICLE_ID))
        assertEquals(ArticleStatus.ENRICHED, meta.status)
        assertEquals(2, chatServer.requestCount)
        assertEquals(0, threadServer.requestCount)
        assertEquals(0, markdownServer.requestCount)
        assertEquals(0, webServer.requestCount)
    }

    @Test
    fun aFailedChunkKeepsTheCompletedOnesAndARetryResumesFromIt() = runBlocking {
        val tokens = tokensOf(TWO_SENTENCES)
        val chunks = chunkSpans(TWO_SENTENCES, tokens, CHUNK_TOKENS)
        assertEquals(2, chunks.size)
        prefs.setLocalChunkTokensDefault(CHUNK_TOKENS)

        chatServer.enqueue(completion(summaryAnswer("Two short sentences.")))
        chatServer.enqueue(completion(enrichmentAnswer(sentenceAnswer(chunks[0], "First chunk."))))
        chatServer.enqueue(completion("not json"))
        insertArticle(sourceUrl = "", status = ArticleStatus.FETCHED, title = "Chunked")
        insertPayload(status = ArticleStatus.FETCHED, title = "Chunked", text = TWO_SENTENCES, tokens = tokens)

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val failed = requireNotNull(database.articleMetaDao().getById(ARTICLE_ID))
        assertEquals(ArticleStatus.ENRICH_FAILED, failed.status)
        assertEquals("not json", failed.rawResponse)
        assertTrue(failed.error.isNotBlank())
        val report = telemetrySink.captures.single { it.attributes["operation"] == "pipeline_article" }
        assertEquals(TelemetryArea.WORK, report.area)
        assertEquals(ArticleStatus.ENRICH_FAILED, report.attributes["status"])
        val partial = requireNotNull(database.articlePayloadDao().getById(ARTICLE_ID))
        assertEquals(1, requireNotNull(partial.enrichment).sentences.size)
        assertEquals(3, chatServer.requestCount)

        markRetryReady()
        chatServer.enqueue(completion(enrichmentAnswer(sentenceAnswer(chunks[1], "Second chunk."))))

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val enriched = requireNotNull(database.articleMetaDao().getById(ARTICLE_ID))
        assertEquals(ArticleStatus.ENRICHED, enriched.status)
        assertEquals("", enriched.rawResponse)
        assertEquals("", enriched.error)
        val finished = requireNotNull(database.articlePayloadDao().getById(ARTICLE_ID))
        assertEquals(2, requireNotNull(finished.enrichment).sentences.size)
        assertEquals(1.0, finished.enrichmentCoverage)
        assertEquals(4, chatServer.requestCount)
    }

    @Test
    fun topUpFillsOnlyTheUncoveredSentencesAndKeepsPriorAnnotations() = runBlocking {
        val tokens = tokensOf(TWO_SENTENCES)
        val chunks = chunkSpans(TWO_SENTENCES, tokens, CHUNK_TOKENS)
        assertEquals(2, chunks.size)
        prefs.setLocalChunkTokensDefault(CHUNK_TOKENS)

        chatServer.enqueue(completion(enrichmentAnswer(sentenceAnswer(chunks[1], "Second chunk."))))
        insertArticle(sourceUrl = "", status = ArticleStatus.TOPUP_QUEUED, title = "Chunked")
        insertPayload(
            status = ArticleStatus.TOPUP_QUEUED,
            title = "Chunked",
            text = TWO_SENTENCES,
            tokens = tokens,
            enrichment = sentenceAnswer(chunks[0], "First chunk.")
        )

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val meta = requireNotNull(database.articleMetaDao().getById(ARTICLE_ID))
        assertEquals(ArticleStatus.ENRICHED, meta.status)
        assertEquals(1.0, meta.enrichmentCoverage)
        val sentences = requireNotNull(
            requireNotNull(database.articlePayloadDao().getById(ARTICLE_ID)).enrichment
        ).sentences
        assertEquals(2, sentences.size)
        assertTrue(sentences.any { it.startIndex == chunks[0].startIndex && it.translation == "First chunk." })
        assertTrue(sentences.any { it.startIndex == chunks[1].startIndex && it.translation == "Second chunk." })
        assertEquals(1, chatServer.requestCount)
    }

    @Test
    fun retrySkipsCompletedChunkWithUncoveredHeadingTokensAndStopsAtFirstFailedChunk() = runBlocking {
        val tokens = tokensOf(THREE_SECTIONS)
        val chunks = chunkSpans(THREE_SECTIONS, tokens, CHUNK_TOKENS)
        assertEquals(3, chunks.size)
        prefs.setLocalChunkTokensDefault(CHUNK_TOKENS)

        val partialFirstChunk = Enrichment(
            sentences = listOf(
                SentenceTranslation(
                    startIndex = chunks[0].startIndex + 2,
                    endIndex = chunks[0].endIndex,
                    translation = "First body."
                )
            )
        )
        chatServer.enqueue(completion(summaryAnswer("Three sections.")))
        chatServer.enqueue(completion(enrichmentAnswer(partialFirstChunk)))
        chatServer.enqueue(completion("not json"))
        insertArticle(sourceUrl = "", status = ArticleStatus.FETCHED, title = "Sections")
        insertPayload(status = ArticleStatus.FETCHED, title = "Sections", text = THREE_SECTIONS, tokens = tokens)

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val failed = requireNotNull(database.articleMetaDao().getById(ARTICLE_ID))
        assertEquals(ArticleStatus.ENRICH_FAILED, failed.status)
        // Summary + chunk 0 + failed chunk 1; chunk 2 was not attempted after chunk 1 failed.
        assertEquals(3, chatServer.requestCount)

        markRetryReady()
        chatServer.enqueue(completion(enrichmentAnswer(sentenceAnswer(chunks[1], "Second section."))))
        chatServer.enqueue(completion(enrichmentAnswer(sentenceAnswer(chunks[2], "Third section."))))

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val enriched = requireNotNull(database.articleMetaDao().getById(ARTICLE_ID))
        assertEquals(ArticleStatus.ENRICHED, enriched.status)
        assertEquals("", requireNotNull(database.articlePayloadDao().getById(ARTICLE_ID)).completedSpansJson)
        // Only chunk 1 and chunk 2 ran on retry; summary and chunk 0 were not repeated.
        assertEquals(5, chatServer.requestCount)
    }

    @Test
    fun retryAfterFailedTopUpResumesTopUpInsteadOfFullChunkEnrichment() = runBlocking {
        val tokens = tokensOf(TWO_SENTENCES)
        val chunks = chunkSpans(TWO_SENTENCES, tokens, CHUNK_TOKENS)
        assertEquals(2, chunks.size)
        prefs.setLocalChunkTokensDefault(CHUNK_TOKENS)

        val partialFirstChunk = Enrichment(
            sentences = listOf(
                SentenceTranslation(
                    startIndex = chunks[0].startIndex + 2,
                    endIndex = chunks[0].endIndex,
                    translation = "Partial first chunk."
                ),
                SentenceTranslation(
                    startIndex = chunks[1].startIndex,
                    endIndex = chunks[1].endIndex,
                    translation = "Second chunk."
                )
            )
        )
        chatServer.enqueue(completion("not json"))
        insertArticle(sourceUrl = "", status = ArticleStatus.TOPUP_QUEUED, title = "Chunked")
        insertPayload(
            status = ArticleStatus.TOPUP_QUEUED,
            title = "Chunked",
            text = TWO_SENTENCES,
            tokens = tokens,
            enrichment = partialFirstChunk
        )

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val failed = requireNotNull(database.articleMetaDao().getById(ARTICLE_ID))
        assertEquals(ArticleStatus.ENRICH_FAILED, failed.status)
        assertEquals(ArticleStatus.TOPUP_QUEUED, failed.retryStage)
        assertEquals(1, chatServer.requestCount)

        // Simulate ArticleRepository.requeueLocal preserving top-up stage on retry.
        database.articleMetaDao().upsert(
            failed.copy(
                status = ArticleStatus.TOPUP_QUEUED,
                error = "",
                rawResponse = "",
                progressStage = ""
            )
        )
        chatServer.enqueue(completion(enrichmentAnswer(sentenceAnswer(chunks[0], "Filled first chunk."))))

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val enriched = requireNotNull(database.articleMetaDao().getById(ARTICLE_ID))
        assertEquals(ArticleStatus.ENRICHED, enriched.status)
        assertEquals("", enriched.retryStage)
        // No summary call ran on retry because top-up resumed directly.
        assertEquals(2, chatServer.requestCount)
    }

    private fun worker(): LocalPipelineWorker = TestListenableWorkerBuilder<LocalPipelineWorker>(
        ApplicationProvider.getApplicationContext()
    )
        .setWorkerFactory(
            object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters
                ): ListenableWorker? = if (workerClassName == LocalPipelineWorker::class.java.name) {
                    LocalPipelineWorker(
                        appContext,
                        workerParameters,
                        database,
                        router,
                        chat,
                        settings,
                        prefs,
                        imagePrefetcher,
                        scheduler,
                        notifications,
                        api,
                        authStore,
                        outboxWriter,
                        SentryReporter(TELEMETRY_CONFIG, telemetrySink)
                    )
                } else {
                    null
                }
            }
        )
        .build()

    private suspend fun insertArticle(
        sourceUrl: String,
        status: String = ArticleStatus.QUEUED,
        title: String = "",
        localPipeline: String = LocalPipelineMode.NONE,
        id: String = ARTICLE_ID
    ) {
        database.articleMetaDao().upsert(
            ArticleMetaEntity(
                id = id,
                sourceUrl = sourceUrl,
                title = title,
                author = "",
                sourceDomain = "",
                sourceType = SourceType.ARTICLE,
                status = status,
                pinned = false,
                createdAt = "2026-01-01T00:00:00Z",
                enrichedAt = null,
                enrichmentVersion = PipelineDefaults.ENRICHMENT_VERSION,
                tokenCount = 0,
                enrichmentCoverage = 0.0,
                summary = "",
                llmModel = "",
                progressStage = "",
                error = "",
                publicUrl = "",
                localPipeline = localPipeline
            )
        )
    }

    private suspend fun insertPayload(
        status: String,
        title: String,
        text: String,
        tokens: List<Token> = tokensOf(text),
        enrichment: Enrichment? = null
    ) {
        database.articlePayloadDao().upsert(
            ArticlePayloadEntity(
                id = ARTICLE_ID,
                status = status,
                title = title,
                author = "",
                lang = "en",
                originalText = text,
                contentFormat = "plain",
                sourceType = SourceType.ARTICLE,
                summary = "",
                tokens = tokens,
                enrichment = enrichment,
                enrichmentVersion = PipelineDefaults.ENRICHMENT_VERSION,
                enrichmentCoverage = 0.0,
                llmModel = "",
                progressStage = "",
                syncedUpdatedAt = ""
            )
        )
    }

    /** Mirrors the retry endpoint: a failed article goes back to the enrich stage. */
    private suspend fun markRetryReady() {
        val meta = requireNotNull(database.articleMetaDao().getById(ARTICLE_ID))
        database.articleMetaDao().upsert(
            meta.copy(
                status = ArticleStatus.FETCHED,
                error = "",
                rawResponse = "",
                enrichedAt = null,
                progressStage = ""
            )
        )
    }

    private fun tokensOf(text: String): List<Token> = EnglishLemmatizer.annotate(Tokenizer.tokenize(text))

    private fun sentenceAnswer(span: TokenSpan, translation: String): Enrichment = Enrichment(
        sentences = listOf(SentenceTranslation(span.startIndex, span.endIndex, translation))
    )

    private fun enrichmentAnswer(enrichment: Enrichment): String =
        DeepReaderJson.encodeToString(Enrichment.serializer(), enrichment)

    private fun summaryAnswer(summary: String): String = buildJsonObject {
        put("summary", summary)
    }.toString()

    private fun completion(content: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(
            buildJsonObject {
                putJsonArray("choices") {
                    addJsonObject {
                        putJsonObject("message") {
                            put("role", "assistant")
                            put("content", content)
                        }
                    }
                }
                putJsonObject("usage") {
                    put("prompt_tokens", 10)
                    put("completion_tokens", 5)
                    put("total_tokens", 15)
                }
            }.toString()
        )

    private fun htmlResponse(): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "text/html; charset=utf-8")
        .setBody(HTML_PAGE)

    private fun botWallBody(): String = buildJsonObject {
        put("success", true)
        put("url", "https://example.com/challenge")
        put("title", "Just a moment...")
        put("content", "Just a moment... enable JavaScript and cookies to continue.")
        put("method", "auto")
    }.toString()

    private fun today(): String = LocalDate.now(ZoneOffset.UTC).toString()

    private class RecordingLocalPipelineScheduler : LocalPipelineScheduler {
        var pipelineRequests = 0
        var continuationRequests = 0
        var translationRequests = 0
        var cancellations = 0

        override fun schedulePipeline() {
            pipelineRequests++
        }

        override fun schedulePipelineContinuation() {
            continuationRequests++
        }

        override fun scheduleTranslation() {
            translationRequests++
        }

        override fun cancelAllLocalWork() {
            cancellations++
        }

        override val isPipelineRunning = MutableStateFlow(false)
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
        const val ARTICLE_ID = "a1"
        const val SECOND_ARTICLE_ID = "a2"
        const val THREAD_URL = "https://news.ycombinator.com/item?id=42"
        const val TEST_MODEL = "test-model"
        const val CHUNK_TOKENS = 10

        val TELEMETRY_CONFIG = TelemetryConfig(
            dsn = "https://public@example.invalid/1",
            environment = "test",
            release = "test"
        )

        const val PASTED_TEXT = "A compiler turns source text into a program. " +
            "The last stage emits instructions for the target machine."

        const val TWO_SENTENCES = "The first chapter explains how a compiler reads source text and checks " +
            "every grammar rule. The second chapter covers optimization passes that remove dead code and " +
            "fold constants."

        const val THREE_SECTIONS = "## Intro\nA compiler reads source text and checks every grammar rule carefully. " +
            "Optimization passes remove dead code and fold constant expressions early. " +
            "Register allocation maps values into machine registers before emitting code."

        val THREAD_BODY = """
            {
              "id": 42,
              "type": "story",
              "author": "pg",
              "title": "Ask HN: Compilers",
              "url": "https://example.com/compilers",
              "points": 120,
              "children": [
                {
                  "id": 43,
                  "type": "comment",
                  "author": "alice",
                  "text": "<p>Hello &amp; welcome to the discussion.</p>",
                  "children": []
                }
              ]
            }
        """.trimIndent()

        val HTML_PAGE = """
            <!doctype html>
            <html lang="en">
            <head>
              <title>How Compilers Work</title>
              <meta name="author" content="Jane Doe">
              <link rel="canonical" href="https://example.com/canonical/compilers">
            </head>
            <body>
              <article>
                <h1>How Compilers Work</h1>
                <p>A compiler turns source code into a program a machine can run. The first stage
                reads the text and checks it against the grammar of the language. Errors in the
                syntax stop the process before any output is produced.</p>
                <p>The second stage lowers the checked program into an intermediate form.
                Optimizations happen here: dead code is removed, constants are folded, and loops
                are simplified. A good optimizer keeps the meaning of the program intact.</p>
                <p>The final stage emits instructions for the target machine. Register allocation
                decides which values stay in processor registers and which ones go to memory. The
                result is an executable file the operating system can load.</p>
              </article>
            </body>
            </html>
        """.trimIndent()
    }
}

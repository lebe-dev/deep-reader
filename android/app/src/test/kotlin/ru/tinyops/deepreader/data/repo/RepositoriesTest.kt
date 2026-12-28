package ru.tinyops.deepreader.data.repo

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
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
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.DifficultWord
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.ReEnrichMode
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.SettingsPatch
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.model.TranslateRequest
import ru.tinyops.deepreader.core.pipeline.PipelineDefaults
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.core.serialization.TimestampUtils
import ru.tinyops.deepreader.data.api.ArticleFetchResult
import ru.tinyops.deepreader.data.db.ArticlePayloadEntity
import ru.tinyops.deepreader.data.db.LocalLookupDedupeEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.db.ProgressEntity
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.local.ChatCompletionsClient
import ru.tinyops.deepreader.data.local.ChatError
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedProviderSecretsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedProviderSecretsDataStore
import ru.tinyops.deepreader.data.sync.FakeLocalPipelineScheduler
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.PassThroughCipher
import ru.tinyops.deepreader.data.sync.SyncHarness
import ru.tinyops.deepreader.data.sync.articleMetaEntity
import ru.tinyops.deepreader.data.sync.articlePayloadEntity
import ru.tinyops.deepreader.data.sync.articlePayloadJson
import ru.tinyops.deepreader.data.sync.configJson
import ru.tinyops.deepreader.data.sync.lookupEventJson
import ru.tinyops.deepreader.data.sync.vocabJson

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("LargeClass")
class RepositoriesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness
    private lateinit var scheduler: FakeSyncWorkScheduler
    private lateinit var localScheduler: FakeLocalPipelineScheduler
    private lateinit var articles: ArticleRepository
    private lateinit var vocabulary: VocabRepository
    private lateinit var settings: SettingsRepository
    private lateinit var providerRepository: LlmProviderRepository
    private lateinit var localProviders: LocalLlmProviderStore
    private lateinit var secrets: EncryptedProviderSecretsStore
    private lateinit var chat: ChatCompletionsClient
    private lateinit var scope: CoroutineScope

    private val database get() = harness.database

    @Before
    fun setUp() {
        harness = SyncHarness(File(tempFolder.root, "repos"))
        scheduler = FakeSyncWorkScheduler()
        localScheduler = FakeLocalPipelineScheduler()
        val writer = OutboxWriter(database, scheduler)
        settings = SettingsRepository(database, writer, harness.authStore)
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        secrets = EncryptedProviderSecretsStore(
            createEncryptedProviderSecretsDataStore(File(tempFolder.root, "secrets.enc"), PassThroughCipher, scope)
        )
        localProviders = LocalLlmProviderStore(database.localProviderDao(), secrets)
        val prefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device.preferences_pb"), scope)
        )
        chat = ChatCompletionsClient(localProviders, prefs, OkHttpClient(), DeepReaderJson)
        articles = ArticleRepository(database, harness.api, writer, harness.authStore, prefs, localScheduler)
        vocabulary = VocabRepository(database, harness.api, writer, harness.authStore, settings, chat, localScheduler)
        providerRepository = LlmProviderRepository(harness.api, harness.authStore, prefs, localProviders)
    }

    @After
    fun tearDown() {
        scope.cancel()
        harness.close()
    }

    @Test
    fun addByUrlQueuesTheWriteAndSchedulesADrain() = runBlocking {
        articles.addByUrl("https://example.com")

        assertEquals(listOf(OutboxKind.ADD_ARTICLE), queuedKinds())
        assertEquals(1, scheduler.drainRequests)
        assertEquals("https://example.com", queued<OutboxPayload.AddArticle>().url)
    }

    @Test
    fun addTextQueuesTheBodyTitleAndUrl() = runBlocking {
        articles.addText(text = "body", title = "T", url = "https://example.com")

        val payload = queued<OutboxPayload.AddText>()
        assertEquals("body", payload.text)
        assertEquals("T", payload.title)
        assertEquals("https://example.com", payload.url)
    }

    @Test
    fun setPinnedWritesTheRowOptimistically() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("a"))

        articles.setPinned("a", pinned = true)

        assertTrue(database.articleMetaDao().getById("a")?.pinned == true)
        assertEquals(OutboxKind.PIN, queuedKinds().single())
    }

    @Test
    fun deleteRemovesEveryRowKeyedByTheArticle() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("a"))
        database.articlePayloadDao().upsert(articlePayloadEntity("a"))
        database.progressDao().upsert(ProgressEntity("a", 1, false, "2026-01-01T00:00:00Z"))

        articles.delete("a")

        assertNull(database.articleMetaDao().getById("a"))
        assertNull(database.articlePayloadDao().getById("a"))
        assertNull(database.progressDao().getById("a"))
        assertEquals(OutboxKind.DELETE_ARTICLE, queuedKinds().single())
    }

    @Test
    fun retryRestartsAnEnrichmentFailureFromFetched() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("a", status = ArticleStatus.ENRICH_FAILED))

        articles.retry("a")

        assertEquals(ArticleStatus.FETCHED, database.articleMetaDao().getById("a")?.status)
        assertEquals(OutboxKind.RETRY, queuedKinds().single())
    }

    @Test
    fun retryRestartsAFetchFailureFromQueued() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("a", status = ArticleStatus.FETCH_FAILED))

        articles.retry("a")

        assertEquals(ArticleStatus.QUEUED, database.articleMetaDao().getById("a")?.status)
    }

    @Test
    fun retrySkipsFetchStageWhenStoredTextAlreadyExistsAndResumesFailedTopUp() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        database.articleMetaDao().upsert(articleMetaEntity("a", status = ArticleStatus.FETCH_FAILED))
        database.articlePayloadDao().upsert(articlePayloadEntity("a").copy(status = ArticleStatus.FETCH_FAILED))

        articles.retry("a")

        assertEquals(ArticleStatus.FETCHED, database.articleMetaDao().getById("a")?.status)
        assertEquals(ArticleStatus.FETCHED, database.articlePayloadDao().getById("a")?.status)

        database.articleMetaDao().upsert(
            articleMetaEntity("a", status = ArticleStatus.ENRICH_FAILED).copy(retryStage = ArticleStatus.TOPUP_QUEUED)
        )
        database.articlePayloadDao().upsert(articlePayloadEntity("a").copy(status = ArticleStatus.ENRICH_FAILED))

        articles.retry("a")

        assertEquals(ArticleStatus.TOPUP_QUEUED, database.articleMetaDao().getById("a")?.status)
        assertEquals(ArticleStatus.TOPUP_QUEUED, database.articlePayloadDao().getById("a")?.status)
    }

    @Test
    fun reEnrichTopupKeepsTheBodyAndMarksTheArticleQueued() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("a", status = ArticleStatus.ENRICHED))
        database.articlePayloadDao().upsert(articlePayloadEntity("a"))

        articles.reEnrich("a", ReEnrichMode.TOPUP)

        assertEquals(ArticleStatus.TOPUP_QUEUED, database.articleMetaDao().getById("a")?.status)
        assertEquals("a", database.articlePayloadDao().getById("a")?.id)
        assertEquals(OutboxKind.REENRICH, queuedKinds().single())
    }

    @Test
    fun reEnrichFullKeepsTheBodyReadableUntilTheRefresh() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("a", status = ArticleStatus.ENRICHED))
        database.articlePayloadDao().upsert(articlePayloadEntity("a"))

        articles.reEnrich("a", ReEnrichMode.FULL)

        assertEquals(ArticleStatus.FETCHED, database.articleMetaDao().getById("a")?.status)
        assertEquals("a", database.articlePayloadDao().getById("a")?.id)
    }

    @Test
    fun observeCachedArticleIdsReportsOnlyCachedBodies() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("a"))
        database.articleMetaDao().upsert(articleMetaEntity("b"))
        database.articlePayloadDao().upsert(articlePayloadEntity("a"))

        assertEquals(setOf("a"), articles.observeCachedArticleIds().first())
    }

    @Test
    fun cancelPendingAddDropsOnlyTheQueuedAdd() = runBlocking {
        articles.addByUrl("https://example.com/post")
        articles.addText(text = "body", title = "T")
        articles.setPinned("a", pinned = true)
        val adds = database.outboxDao().getAll().filter { it.kind == OutboxKind.ADD_ARTICLE }

        articles.cancelPendingAdd(adds.single().id)

        assertEquals(listOf(OutboxKind.ADD_TEXT, OutboxKind.PIN), queuedKinds())
    }

    @Test
    fun cancelPendingAddIgnoresOtherOutboxEntries() = runBlocking {
        articles.setPinned("a", pinned = true)
        val pin = database.outboxDao().getAll().single()

        articles.cancelPendingAdd(pin.id)

        assertEquals(listOf(OutboxKind.PIN), queuedKinds())
    }

    @Test
    fun saveProgressWritesThePositionAndQueuesIt() = runBlocking {
        articles.saveProgress("a", position = 42, isRead = false)

        assertEquals(42, database.progressDao().getById("a")?.position)
        val payload = queued<OutboxPayload.ProgressState>()
        assertEquals("a", payload.articleId)
        assertEquals(42, payload.position)
    }

    @Test
    fun aNewerLocalRowSurvivesAnOlderSave() = runBlocking {
        database.progressDao().upsert(ProgressEntity("a", 9, true, "2099-01-01T00:00:00Z"))

        articles.saveProgress("a", position = 1, isRead = false)

        assertEquals(9, database.progressDao().getById("a")?.position)
        assertEquals(OutboxKind.PROGRESS, queuedKinds().single())
    }

    @Test
    fun setReadRewindsThePosition() = runBlocking {
        articles.setRead("a", isRead = true)

        assertEquals(0, database.progressDao().getById("a")?.position)
        assertTrue(database.progressDao().getById("a")?.isRead == true)
    }

    @Test
    fun setCollapsedStoresTheWholeSet() = runBlocking {
        articles.setCollapsed("a", listOf(4, 19))

        assertEquals(listOf(4, 19), database.threadCollapseDao().getById("a")?.collapsed)
        val payload = queued<OutboxPayload.CollapseState>()
        assertEquals(listOf(4, 19), payload.collapsed)
    }

    @Test
    fun manualSaveWithoutATranslationQueuesAManualLookup() = runBlocking {
        vocabulary.saveManualTerm(lookupEvent(translation = "", source = "manual"))

        assertEquals(OutboxKind.MANUAL_LOOKUP, queuedKinds().single())
        val entry = database.vocabDao().getByKey("word:ru:resilient")
        assertEquals("", entry?.latestTranslation)
        assertEquals(0, entry?.count)
    }

    @Test
    fun manualSaveWithAKnownTranslationQueuesAPlainLookup() = runBlocking {
        vocabulary.saveManualTerm(lookupEvent(translation = "устойчивый"))

        assertEquals(OutboxKind.LOOKUP, queuedKinds().single())
        assertEquals("устойчивый", database.vocabDao().getByKey("word:ru:resilient")?.latestTranslation)
    }

    @Test
    fun recordLookupUpsertsTheEntryAndQueuesATap() = runBlocking {
        vocabulary.recordLookup(lookupEvent())

        val entry = database.vocabDao().getByKey("word:ru:resilient")
        assertEquals("resilient", entry?.lemma)
        assertEquals("устойчивый", entry?.latestTranslation)
        assertEquals(0, entry?.count)
        assertEquals(OutboxKind.LOOKUP, queuedKinds().single())
        assertEquals(1, scheduler.drainRequests)
    }

    @Test
    fun recordLookupOnAKnownWordKeepsTheServerCount() = runBlocking {
        harness.enqueue(configJson(vocab = "[${vocabJson(count = 3)}]"))
        harness.engine.pull()

        vocabulary.recordLookup(lookupEvent())

        val entry = database.vocabDao().getByKey("word:ru:resilient")
        assertEquals(3, entry?.count)
        assertEquals(listOf("resilient"), entry?.surfaceForms)
        assertEquals(OutboxKind.LOOKUP, queuedKinds().single())
    }

    @Test
    fun deleteRemovesTheEntryLocallyAndQueuesIt() = runBlocking {
        vocabulary.saveManualTerm(lookupEvent())

        vocabulary.delete("word:ru:resilient")

        assertNull(database.vocabDao().getByKey("word:ru:resilient"))
        assertEquals(OutboxKind.VOCAB_DELETE, queuedKinds().last())
    }

    @Test
    fun settingsUpdateMergesIntoTheCachedSnapshot() = runBlocking {
        harness.enqueue(configJson(serverTime = "2026-08-01T00:00:00Z"))
        harness.engine.pull()

        settings.update(SettingsPatch(cefrLevel = "C1"))

        assertEquals("C1", settings.current()?.cefrLevel)
        assertEquals(OutboxKind.SETTINGS, queuedKinds().single())
    }

    @Test
    fun settingsFallBackToTheSeededDefaultsWithoutARow() = runBlocking {
        assertEquals(SettingsDefaults.defaultSettings(), settings.current())
        assertEquals(SettingsDefaults.defaultSettings(), settings.settings.first())
    }

    @Test
    fun settingsFallBackToTheSeededDefaultsWithAnEmptyRow() = runBlocking {
        database.syncStateDao().upsert(SyncStateEntity(cursor = "2026-08-01T00:00:00Z"))

        assertEquals(SettingsDefaults.defaultSettings(), settings.current())
    }

    @Test
    fun localModeProviderCallsStayOfflineAndUseTheLocalStore() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)

        val created = providerRepository.create(providerCreateRequest(apiKey = "sk-local-1234"))
        providerRepository.activate(created.id)
        val listed = providerRepository.list()

        assertEquals(created.id, listed.single().id)
        assertTrue(listed.single().isActive)
        assertEquals("sk-...1234", listed.single().keyPreview)
        assertEquals("sk-local-1234", localProviders.activeProvider()?.apiKey)
        assertEquals(0, harness.server.requestCount)
        assertTrue(database.outboxDao().getAll().isEmpty())
    }

    @Test
    fun serverModeProviderCallsGoToTheApi() = runBlocking {
        harness.enqueue(body = providerJson(id = "p1", name = "OpenRouter"), code = 201)

        val created = providerRepository.create(providerCreateRequest(apiKey = "sk-remote-1234"))

        val request = harness.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/llm-providers", request.path)
        assertEquals("p1", created.id)
        assertTrue(database.localProviderDao().list().isEmpty())
        assertNull(secrets.getKey("p1"))
    }

    @Test
    fun localProviderDeleteRemovesTheStoredSecret() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        val created = providerRepository.create(providerCreateRequest(apiKey = "sk-local-1234"))

        providerRepository.delete(created.id)

        assertTrue(providerRepository.list().isEmpty())
        assertNull(secrets.getKey(created.id))
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun providerCallsFollowAModeSwitchWithoutARestart() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        providerRepository.create(providerCreateRequest(apiKey = "sk-local-1234"))

        harness.authStore.setMode(AppMode.SERVER)
        harness.enqueue(providersResponse())
        assertTrue(providerRepository.list().isEmpty())

        assertEquals("GET", harness.takeRequest().method)
        assertEquals(1, database.localProviderDao().list().size)
    }

    @Test
    fun settingsUpdateSeedsDefaultsAndKeepsThePatch() = runBlocking {
        settings.update(SettingsPatch(cefrLevel = "C1"))

        val expected = SettingsDefaults.defaultSettings().copy(cefrLevel = "C1")
        assertEquals(expected, database.syncStateDao().get()?.settings)
        assertEquals(expected, settings.current())
        assertEquals(OutboxKind.SETTINGS, queuedKinds().single())
        assertEquals(1, scheduler.drainRequests)
    }

    @Test
    fun refreshPayloadCachesACompleteBody() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("a", ArticleStatus.ENRICHED, "2026-02-03T00:00:00Z", 3))
        harness.enqueue(articlePayloadJson("a", enrichmentVersion = 3))

        articles.refreshPayload("a")

        assertEquals("2026-02-03T00:00:00Z", database.articlePayloadDao().getById("a")?.syncedUpdatedAt)
        assertEquals(
            "2026-02-03T00:00:00Z",
            harness.takeRequest().requestUrl?.queryParameter("v")
        )
    }

    @Test
    fun refreshPayloadDoesNotCacheABodySupersededByAReEnrichment() = runBlocking {
        database.articleMetaDao().upsert(articleMetaEntity("a", ArticleStatus.ENRICHED, "2026-02-03T00:00:00Z", 3))
        harness.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                runBlocking {
                    database.articleMetaDao().upsert(
                        articleMetaEntity("a", ArticleStatus.ENRICHED, "2026-02-04T00:00:00Z", 4)
                    )
                }
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(articlePayloadJson("a", enrichmentVersion = 3))
            }
        }

        articles.refreshPayload("a")

        assertNull(database.articlePayloadDao().getById("a"))
    }

    @Test
    fun localAddByUrlStoresAQueuedRowAndSchedulesThePipeline() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)

        articles.addByUrl("https://Example.com/post?utm_source=news#top")

        val meta = database.articleMetaDao().getAll().single()
        assertEquals(ArticleStatus.QUEUED, meta.status)
        assertTrue(meta.pinned)
        assertEquals("https://example.com/post", meta.sourceUrl)
        assertEquals("example.com", meta.sourceDomain)
        assertEquals(UrlNormalizer.urlHash("https://example.com/post"), meta.urlHash)
        assertEquals(PipelineDefaults.ENRICHMENT_VERSION, meta.enrichmentVersion)
        assertEquals(meta.createdAt, meta.updatedAt)
        assertEquals(1, localScheduler.pipelineRequests)
        assertTrue(database.outboxDao().getAll().isEmpty())
        assertEquals(0, scheduler.drainRequests)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun localAddByUrlKeepsTheExistingRowForTheSameCanonicalUrl() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)

        articles.addByUrl("https://example.com/post")
        articles.addByUrl("https://example.com/post?utm_medium=share")

        assertEquals(1, database.articleMetaDao().count())
        assertEquals(1, localScheduler.pipelineRequests)
    }

    @Test
    fun concurrentAddsOfTheSameUrlCreateOneRow() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)

        (1..8).map {
            launch(Dispatchers.Default) { articles.addByUrl("https://example.com/post") }
        }.joinAll()

        assertEquals(1, database.articleMetaDao().count())
    }

    @Test
    fun localAddTextStoresTheTokenizedBodyAndSchedulesThePipeline() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        val text = "Hello resilient world.\nSecond line"

        articles.addText(text = text, title = "")

        val meta = database.articleMetaDao().getAll().single()
        val payload = requireNotNull(database.articlePayloadDao().getById(meta.id))
        assertEquals(ArticleStatus.FETCHED, meta.status)
        assertEquals("Hello resilient world.", meta.title)
        assertTrue(payload.tokens.isNotEmpty())
        assertEquals(payload.tokens.size, meta.tokenCount)
        assertEquals(text, payload.originalText)
        assertEquals(ArticleStatus.FETCHED, payload.status)
        assertNull(payload.enrichment)
        assertEquals(ContentFormat.PLAIN, payload.contentFormat)
        assertEquals(UrlNormalizer.urlHash("text:$text"), meta.urlHash)
        assertEquals("", meta.sourceUrl)
        assertEquals(1, localScheduler.pipelineRequests)
        assertTrue(database.outboxDao().getAll().isEmpty())
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun localAddTextUsesTheUrlHashWhenALinkIsGiven() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)

        articles.addText(text = "Body", title = "Title", url = "https://example.com/post")

        val meta = database.articleMetaDao().getAll().single()
        assertEquals(UrlNormalizer.urlHash("https://example.com/post"), meta.urlHash)
        assertEquals("https://example.com/post", meta.sourceUrl)
        assertEquals("example.com", meta.sourceDomain)
        assertEquals("Title", meta.title)

        articles.addText(text = "Body", title = "Title", url = "https://example.com/post")
        assertEquals(1, database.articleMetaDao().count())
    }

    @Test
    fun localAddTextDetectsMarkdownContent() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)

        articles.addText(text = "# Heading\n\n- one\n- two", title = "Heading")

        val meta = database.articleMetaDao().getAll().single()
        val payload = requireNotNull(database.articlePayloadDao().getById(meta.id))
        assertEquals(ContentFormat.MARKDOWN, payload.contentFormat)
    }

    @Test
    fun localAddTextStripsFrontmatterWithLeadingWhitespaceAndUsesMetadata() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        val raw = """

            ---
            title: "Clipped"
            author:
              - "[[Kyle Chayka]]"
            source: "https://example.com/p?utm_source=x"
            ---

            Body text.
        """.trimIndent()

        articles.addText(text = raw, title = "")

        val meta = database.articleMetaDao().getAll().single()
        val payload = requireNotNull(database.articlePayloadDao().getById(meta.id))
        assertEquals("Clipped", meta.title)
        assertEquals("Kyle Chayka", meta.author)
        assertEquals("https://example.com/p", meta.sourceUrl)
        assertEquals("Body text.", payload.originalText)
        assertEquals(ContentFormat.MARKDOWN, payload.contentFormat)
    }

    @Test
    fun localAddTextIgnoresFrontmatterOnlyInput() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)

        articles.addText(text = "---\ntitle: Empty\n---\n", title = "")

        assertEquals(0, database.articleMetaDao().count())
    }

    @Test
    fun handoffAudioTranscriptQueuesAnAudioAddText() = runBlocking {
        articles.handoffAudioTranscript(
            text = "## Intro\nTranscript",
            title = "Video",
            url = "https://www.youtube.com/watch?v=vid00000001",
            author = "Channel"
        )

        val payload = queued<OutboxPayload.AddText>()
        assertEquals("## Intro\nTranscript", payload.text)
        assertEquals("Video", payload.title)
        assertEquals("https://www.youtube.com/watch?v=vid00000001", payload.url)
        assertEquals("Channel", payload.author)
        assertEquals(SourceType.AUDIO, payload.sourceType)
        assertEquals(listOf(OutboxKind.ADD_TEXT), queuedKinds())
        assertEquals(1, scheduler.drainRequests)
        assertEquals(0, database.articleMetaDao().count())
    }

    @Test
    fun localAudioHandoffStoresAMarkdownTranscriptWithItsChannel() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        val transcript = "  ## Intro\nHello world.\n\n[00:05](https://youtu.be/vid00000001?t=5)  "

        articles.handoffAudioTranscript(
            text = transcript,
            title = "Video",
            url = "https://www.youtube.com/watch?v=vid00000001",
            author = "Channel"
        )

        val meta = database.articleMetaDao().getAll().single()
        val payload = requireNotNull(database.articlePayloadDao().getById(meta.id))
        assertEquals(SourceType.AUDIO, meta.sourceType)
        assertEquals("Channel", meta.author)
        assertEquals("Video", meta.title)
        assertEquals("www.youtube.com", meta.sourceDomain)
        assertEquals(ArticleStatus.FETCHED, meta.status)
        assertEquals(UrlNormalizer.urlHash("text:" + transcript.trim()), meta.urlHash)
        assertEquals(transcript.trim(), payload.originalText)
        assertEquals(ContentFormat.MARKDOWN, payload.contentFormat)
        assertEquals(SourceType.AUDIO, payload.sourceType)
        assertEquals("Channel", payload.author)
        assertEquals(payload.tokens.size, meta.tokenCount)
        assertEquals(1, localScheduler.pipelineRequests)
        assertTrue(database.outboxDao().getAll().isEmpty())
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun localAudioHandoffDeduplicatesByTranscriptAndNotByVideoUrl() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        val url = "https://www.youtube.com/watch?v=vid00000001"

        articles.handoffAudioTranscript(text = "First transcript", title = "Video", url = url, author = "Channel")
        articles.handoffAudioTranscript(text = "First transcript", title = "Video", url = url, author = "Channel")
        assertEquals(1, database.articleMetaDao().count())

        articles.handoffAudioTranscript(text = "Second transcript", title = "Video", url = url, author = "Channel")
        assertEquals(2, database.articleMetaDao().count())
    }

    @Test
    fun localMutationsStayInRoomWithoutOutboxRows() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        database.articleMetaDao().upsert(
            articleMetaEntity("a").copy(updatedAt = "2026-01-01T00:00:00Z")
        )

        articles.setPinned("a", pinned = true)
        articles.saveProgress("a", position = 7, isRead = false)
        articles.setCollapsed("a", listOf(3))

        val meta = requireNotNull(database.articleMetaDao().getById("a"))
        assertTrue(meta.pinned)
        assertTrue(TimestampUtils.isNewer(meta.updatedAt, "2026-01-01T00:00:00Z"))
        assertEquals(7, database.progressDao().getById("a")?.position)
        assertEquals(listOf(3), database.threadCollapseDao().getById("a")?.collapsed)
        assertTrue(database.outboxDao().getAll().isEmpty())
        assertEquals(0, scheduler.drainRequests)
    }

    @Test
    fun localDeleteRemovesEveryRowWithoutAnOutboxEntry() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        database.articleMetaDao().upsert(articleMetaEntity("a"))
        database.articlePayloadDao().upsert(articlePayloadEntity("a"))
        database.localLookupDedupeDao().insert(LocalLookupDedupeEntity(articleId = "a", kind = "word", spanStart = 0))

        articles.delete("a")

        assertNull(database.articleMetaDao().getById("a"))
        assertNull(database.articlePayloadDao().getById("a"))
        assertFalse(database.localLookupDedupeDao().contains("a", "word", 0))
        assertTrue(database.outboxDao().getAll().isEmpty())
        assertEquals(0, scheduler.drainRequests)
    }

    @Test
    fun localRetryClearsTheFailureAndSchedulesThePipeline() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        database.articleMetaDao().upsert(
            articleMetaEntity("a", status = ArticleStatus.ENRICH_FAILED).copy(
                error = "provider failed",
                rawResponse = "{broken}"
            )
        )

        articles.retry("a")

        val meta = requireNotNull(database.articleMetaDao().getById("a"))
        assertEquals(ArticleStatus.FETCHED, meta.status)
        assertEquals("", meta.error)
        assertEquals("", meta.rawResponse)
        assertEquals(1, localScheduler.pipelineRequests)
        assertTrue(database.outboxDao().getAll().isEmpty())
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun localRetryOfAFetchFailureRequeuesTheFetch() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        database.articleMetaDao().upsert(articleMetaEntity("a", status = ArticleStatus.FETCH_FAILED))

        articles.retry("a")

        assertEquals(ArticleStatus.QUEUED, database.articleMetaDao().getById("a")?.status)
        assertEquals(1, localScheduler.pipelineRequests)
    }

    @Test
    fun localTopUpKeepsTheStoredAnnotations() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        database.articleMetaDao().upsert(articleMetaEntity("a", status = ArticleStatus.ENRICHED))
        database.articlePayloadDao().upsert(annotatedPayload("a"))

        articles.reEnrich("a", ReEnrichMode.TOPUP)

        assertEquals(ArticleStatus.TOPUP_QUEUED, database.articleMetaDao().getById("a")?.status)
        val payload = requireNotNull(database.articlePayloadDao().getById("a"))
        assertEquals("устойчивый", payload.enrichment?.difficultWords?.single()?.translation)
        assertEquals(1, localScheduler.pipelineRequests)
        assertTrue(database.outboxDao().getAll().isEmpty())
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun localFullReEnrichKeepsTheTextButReleasesTheAnnotations() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        database.articleMetaDao().upsert(articleMetaEntity("a", status = ArticleStatus.ENRICHED))
        database.articlePayloadDao().upsert(annotatedPayload("a"))

        articles.reEnrich("a", ReEnrichMode.FULL)

        val meta = requireNotNull(database.articleMetaDao().getById("a"))
        val payload = requireNotNull(database.articlePayloadDao().getById("a"))
        assertEquals(ArticleStatus.FETCHED, meta.status)
        assertEquals("the resilient fox", payload.originalText)
        assertNull(payload.enrichment)
        assertEquals(1, localScheduler.pipelineRequests)
    }

    @Test
    fun localRefreshPayloadReadsTheCacheWithoutTheNetwork() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        database.articleMetaDao().upsert(articleMetaEntity("a", status = ArticleStatus.ENRICHED))
        database.articlePayloadDao().upsert(articlePayloadEntity("a"))

        val result = articles.refreshPayload("a", noStore = true)

        assertTrue(result is ArticleFetchResult.Ready)
        assertEquals("a", (result as ArticleFetchResult.Ready).payload.id)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun localRefreshPayloadReportsTheStatusOfAPendingArticle() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        database.articleMetaDao().upsert(articleMetaEntity("a", status = ArticleStatus.QUEUED))

        val result = articles.refreshPayload("a")

        assertTrue(result is ArticleFetchResult.Processing)
        assertEquals(ArticleStatus.QUEUED, (result as ArticleFetchResult.Processing).payload.status)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun localLookupCountsOncePerSpanAndStaysOffline() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        val event = lookupEvent()

        vocabulary.recordLookup(event)
        vocabulary.recordLookup(event)

        val entry = requireNotNull(database.vocabDao().getByKey("word:ru:resilient"))
        assertEquals(1, entry.count)
        assertEquals(event.occurredAt, entry.updatedAt)
        assertEquals(0, scheduler.drainRequests)
        assertTrue(database.outboxDao().getAll().isEmpty())

        vocabulary.recordLookup(event.copy(spanStart = 4, spanEnd = 4))

        assertEquals(2, database.vocabDao().getByKey("word:ru:resilient")?.count)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun localLookupWithoutATranslationQueuesTheTranslationWorker() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)

        vocabulary.saveManualTerm(lookupEvent(translation = "", source = "manual"))

        assertEquals(1, database.pendingTranslationDao().count())
        assertEquals(1, localScheduler.translationRequests)
        assertTrue(database.outboxDao().getAll().isEmpty())
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun localManualSaveWithAKnownTranslationSkipsTheTranslationQueue() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)

        vocabulary.saveManualTerm(lookupEvent(translation = "устойчивый"))

        assertEquals(0, database.pendingTranslationDao().count())
        assertEquals(0, localScheduler.translationRequests)
        assertEquals(1, database.vocabDao().getByKey("word:ru:resilient")?.count)
    }

    @Test
    fun localDeleteRemovesThePendingTranslationToo() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        vocabulary.saveManualTerm(lookupEvent(translation = ""))

        vocabulary.delete("word:ru:resilient")

        assertNull(database.vocabDao().getByKey("word:ru:resilient"))
        assertEquals(0, database.pendingTranslationDao().count())
        assertTrue(database.outboxDao().getAll().isEmpty())
    }

    @Test
    fun localTranslateUsesTheOnDeviceClient() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        val request = TranslateRequest(
            kind = "word",
            text = "resilient",
            lemma = "resilient",
            context = "the resilient fox"
        )

        assertFailsWith<ChatError.NoActiveProviderError> { vocabulary.translate(request) }
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun localSettingsUpdateStampsTheRowAndStaysOffline() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)

        settings.update(SettingsPatch(cefrLevel = "C1"))

        val stored = requireNotNull(database.syncStateDao().get()?.settings)
        assertEquals("C1", stored.cefrLevel)
        assertTrue(TimestampUtils.isNewer(stored.updatedAt, SettingsDefaults.defaultSettings().updatedAt))
        assertTrue(database.outboxDao().getAll().isEmpty())
        assertEquals(0, scheduler.drainRequests)
        assertEquals(0, harness.server.requestCount)
    }

    private fun annotatedPayload(id: String): ArticlePayloadEntity = articlePayloadEntity(id).copy(
        originalText = "the resilient fox",
        enrichment = Enrichment(
            difficultWords = listOf(
                DifficultWord(tokenIndex = 1, lemma = "resilient", translation = "устойчивый", cefrLevel = "B2")
            )
        )
    )

    private suspend fun queuedKinds(): List<OutboxKind> = database.outboxDao().getAll().map { it.kind }

    private suspend inline fun <reified T : OutboxPayload> queued(): T =
        OutboxPayloads.decode(database.outboxDao().getAll().last().payloadJson) as T

    private fun lookupEvent(translation: String = "устойчивый", source: String? = null): LookupEvent =
        DeepReaderJson.decodeFromString(
            lookupEventJson(id = "evt-1", translation = translation, source = source)
        )
}

private fun providerCreateRequest(apiKey: String? = null): LlmProviderCreateRequest = LlmProviderCreateRequest(
    name = "Local",
    baseUrl = "http://localhost:11434/v1",
    model = "llama3",
    forceJsonObject = false,
    apiKey = apiKey
)

private fun providersResponse(vararg providers: String): String = """{"providers":[${providers.joinToString(",")}]}"""

private fun providerJson(id: String, name: String = "OpenRouter"): String = """
    {
      "id": "$id", "name": "$name", "base_url": "https://openrouter.ai/api/v1", "model": "openai/gpt-4o-mini",
      "is_active": true, "force_json_object": false, "has_key": true, "key_preview": "sk-...1234",
      "created_at": "2026-08-01T00:00:00Z", "updated_at": "2026-08-01T00:00:00Z"
    }
""".trimIndent()

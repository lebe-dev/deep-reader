package ru.tinyops.deepreader.data.repo

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.ReEnrichMode
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.SettingsPatch
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.db.ProgressEntity
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.EncryptedProviderSecretsStore
import ru.tinyops.deepreader.data.prefs.createEncryptedProviderSecretsDataStore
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
class RepositoriesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness
    private lateinit var scheduler: FakeSyncWorkScheduler
    private lateinit var articles: ArticleRepository
    private lateinit var vocabulary: VocabRepository
    private lateinit var settings: SettingsRepository
    private lateinit var providerRepository: LlmProviderRepository
    private lateinit var localProviders: LocalLlmProviderStore
    private lateinit var secrets: EncryptedProviderSecretsStore
    private lateinit var scope: CoroutineScope

    private val database get() = harness.database

    @Before
    fun setUp() {
        harness = SyncHarness(File(tempFolder.root, "repos"))
        scheduler = FakeSyncWorkScheduler()
        val writer = OutboxWriter(database, scheduler)
        articles = ArticleRepository(database, harness.api, writer)
        vocabulary = VocabRepository(database, harness.api, writer)
        settings = SettingsRepository(database, writer)
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        secrets = EncryptedProviderSecretsStore(
            createEncryptedProviderSecretsDataStore(File(tempFolder.root, "secrets.enc"), PassThroughCipher, scope)
        )
        localProviders = LocalLlmProviderStore(database.localProviderDao(), secrets)
        providerRepository = LlmProviderRepository(harness.api, harness.authStore, localProviders)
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

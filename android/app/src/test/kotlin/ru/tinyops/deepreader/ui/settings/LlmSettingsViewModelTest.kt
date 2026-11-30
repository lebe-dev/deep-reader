package ru.tinyops.deepreader.ui.settings

import androidx.lifecycle.viewModelScope
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.model.ServerInfo
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.pipeline.PipelineDefaults
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.local.ChatCompletionsClient
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedProviderSecretsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedProviderSecretsDataStore
import ru.tinyops.deepreader.data.repo.LlmProviderRepository
import ru.tinyops.deepreader.data.repo.OutboxWriter
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.sync.FakeNetworkMonitor
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.PassThroughCipher
import ru.tinyops.deepreader.data.sync.SyncHarness
import ru.tinyops.deepreader.data.sync.settingsJson
import ru.tinyops.deepreader.ui.components.utf8ByteCount

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class LlmSettingsViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var harness: SyncHarness
    private lateinit var scope: CoroutineScope
    private lateinit var network: FakeNetworkMonitor
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var devicePrefs: DevicePrefsStore
    private lateinit var localStore: LocalLlmProviderStore
    private lateinit var viewModel: LlmSettingsViewModel

    private val database get() = harness.database

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        harness = SyncHarness(File(tempFolder.root, "llm"))
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        network = FakeNetworkMonitor(online = true)
        settingsRepository = SettingsRepository(
            database,
            OutboxWriter(database, FakeSyncWorkScheduler()),
            harness.authStore
        )
        devicePrefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device.preferences_pb"), scope)
        )
        localStore = LocalLlmProviderStore(
            database.localProviderDao(),
            EncryptedProviderSecretsStore(
                createEncryptedProviderSecretsDataStore(File(tempFolder.root, "secrets.enc"), PassThroughCipher, scope)
            )
        )
        val chatClient = ChatCompletionsClient(localStore, devicePrefs, OkHttpClient(), DeepReaderJson)
        viewModel = LlmSettingsViewModel(
            providerRepository = LlmProviderRepository(harness.api, harness.authStore, devicePrefs, localStore),
            settingsRepository = settingsRepository,
            networkMonitor = network,
            authStore = harness.authStore,
            chatClient = chatClient,
            devicePrefsStore = devicePrefs,
            markdownUsageDao = database.markdownUsageDao(),
            database = database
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
    fun providerListLoadsFromTheServerAndStaysOutOfTheOutbox() = runBlocking {
        harness.enqueue(providersResponse(providerJson(id = "p1")))

        viewModel.refreshProviders()

        val state = viewModel.state.value
        assertEquals(1, state.providers.size)
        assertEquals("OpenRouter", state.providers.single().name)
        assertTrue(state.providersLoaded)
        assertFalse(state.providersOffline)
        val request = harness.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/llm-providers", request.path)
        assertTrue(database.outboxDao().getAll().isEmpty())
    }

    @Test
    fun offlineProviderListMakesNoRequest() = runBlocking {
        network.isOnline.value = false

        viewModel.refreshProviders()

        val state = viewModel.state.value
        assertFalse(state.online)
        assertTrue(state.providersOffline)
        assertFalse(state.providersLoaded)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun standaloneProviderCrudWorksWithNoNetwork() = runBlocking {
        network.isOnline.value = false
        harness.authStore.setMode(AppMode.LOCAL)

        viewModel.refreshProviders()
        val loaded = viewModel.state.value
        assertTrue(loaded.providersLoaded)
        assertFalse(loaded.providersOffline)
        assertEquals(AppMode.LOCAL, loaded.mode)
        assertEquals(0, harness.server.requestCount)

        createProvider(name = "Local", baseUrl = "http://localhost:11434/v1")

        val created = viewModel.state.value
        assertNull(created.providerForm)
        assertEquals(LlmNotice.ProviderSaved, created.notice)
        assertTrue(created.providers.single().isActive)
        assertTrue(database.outboxDao().getAll().isEmpty())
        assertEquals(0, harness.server.requestCount)

        val id = created.providers.single().id
        viewModel.openEditProvider(id)
        viewModel.onEvent(LlmSettingsEvent.SetFormName("Renamed"))
        viewModel.saveProvider()
        assertEquals("Renamed", viewModel.state.value.providers.single().name)

        viewModel.deleteProvider(id)
        assertTrue(viewModel.state.value.providers.isEmpty())
        assertEquals(LlmNotice.ProviderDeleted, viewModel.state.value.notice)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun standaloneConnectionTestReportsTheAnsweringModel() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        network.isOnline.value = false
        viewModel.refreshProviders()
        val provider = createStoredProvider(baseUrl = harness.server.url("/v1").toString().trimEnd('/'))
        harness.enqueue("""{"choices":[{"message":{"role":"assistant","content":"pong"}}]}""")

        viewModel.testProvider(provider.id)

        assertEquals(LlmNotice.ProviderTested("llama3"), viewModel.state.value.notice)
        assertNull(viewModel.state.value.testingProviderId)
        assertEquals("/v1/chat/completions", harness.takeRequest().path)
    }

    @Test
    fun standaloneConnectionFailureIsReported() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        viewModel.refreshProviders()
        val provider = createStoredProvider(baseUrl = harness.server.url("/v1").toString().trimEnd('/'))
        harness.enqueue("""{"error":"nope"}""", code = 500)

        viewModel.testProvider(provider.id)

        assertEquals(LlmNotice.ProviderTestFailed, viewModel.state.value.notice)
        assertNull(viewModel.state.value.testingProviderId)
    }

    @Test
    fun connectionTestIsIgnoredInServerMode() = runBlocking {
        harness.enqueue(providersResponse(providerJson(id = "p1")))
        viewModel.refreshProviders()
        harness.takeRequest()

        viewModel.testProvider("p1")

        assertEquals(1, harness.server.requestCount)
        assertNull(viewModel.state.value.notice)
    }

    @Test
    fun localPipelinePreferencesAreStoredOnTheDevice() = runBlocking {
        viewModel.applyLocalMarkdownNew(false)
        viewModel.applyLocalNormalize(false)
        viewModel.applyLocalChunkTokens("600")
        viewModel.applyLocalMaxRetries("5")
        viewModel.applyLocalRequestTimeout("90")

        val prefs = devicePrefs.current()
        assertFalse(prefs.localMarkdownNewEnabled)
        assertFalse(prefs.localNormalizeEnabled)
        assertEquals(600, prefs.localChunkTokensDefault)
        assertEquals(5, prefs.localMaxRetries)
        assertEquals(90, prefs.localRequestTimeoutSeconds)
        assertTrue(database.outboxDao().getAll().isEmpty())

        viewModel.applyLocalChunkTokens("10")
        assertEquals(LlmNotice.InvalidLocalValue, viewModel.state.value.notice)
        viewModel.applyLocalMaxRetries("11")
        assertEquals(LlmNotice.InvalidLocalValue, viewModel.state.value.notice)
        viewModel.applyLocalRequestTimeout("4")
        assertEquals(LlmNotice.InvalidLocalValue, viewModel.state.value.notice)
    }

    @Test
    fun creatingAProviderPostsTheWriteOnlyKeyAndClearsTheForm() = runBlocking {
        harness.enqueue(
            body = providerJson(id = "p2", name = "Local", baseUrl = "http://localhost:11434/v1", model = "llama3"),
            code = 201
        )

        viewModel.onEvent(LlmSettingsEvent.OpenCreateProvider)
        viewModel.onEvent(LlmSettingsEvent.SetFormName("Local"))
        viewModel.onEvent(LlmSettingsEvent.SetFormBaseUrl("https://openrouter.ai/api/v1"))
        viewModel.onEvent(LlmSettingsEvent.FillOpenRouterBaseUrl)
        viewModel.onEvent(LlmSettingsEvent.SetFormModel("llama3"))
        viewModel.onEvent(LlmSettingsEvent.SetFormApiKey("sk-secret"))
        viewModel.onEvent(LlmSettingsEvent.SetFormForceJsonObject(true))
        viewModel.onEvent(LlmSettingsEvent.SetFormReasoningEffort("high"))
        viewModel.saveProvider()

        val request = harness.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/llm-providers", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"api_key\":\"sk-secret\""))
        assertTrue(body.contains("\"force_json_object\":true"))
        assertTrue(body.contains("\"reasoning_effort\":\"high\""))
        assertTrue(body.contains("\"base_url\":\"https://openrouter.ai/api/v1\""))
        assertNull(viewModel.state.value.providerForm)
        assertEquals(LlmNotice.ProviderSaved, viewModel.state.value.notice)
        assertEquals(1, viewModel.state.value.providers.size)
        assertFalse(viewModel.state.value.toString().contains("sk-secret"))
        assertTrue(database.outboxDao().getAll().isEmpty())
        assertEquals(1, harness.server.requestCount)
    }

    @Test
    fun editingWithABlankKeyOmitsItFromTheRequest() = runBlocking {
        harness.enqueue(providersResponse(providerJson(id = "p1")))
        viewModel.refreshProviders()
        harness.takeRequest()
        harness.enqueue(providerJson(id = "p1", name = "Renamed"))

        viewModel.openEditProvider("p1")
        assertEquals("", viewModel.state.value.providerForm?.apiKey)
        viewModel.onEvent(LlmSettingsEvent.SetFormName("Renamed"))
        viewModel.saveProvider()

        val request = harness.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/api/llm-providers/p1", request.path)
        val body = request.body.readUtf8()
        assertFalse(body.contains("api_key"))
        assertTrue(body.contains("\"name\":\"Renamed\""))
        assertEquals("Renamed", viewModel.state.value.providers.single().name)
        assertEquals(LlmNotice.ProviderSaved, viewModel.state.value.notice)
    }

    @Test
    fun editingWithANewKeySendsIt() = runBlocking {
        harness.enqueue(providersResponse(providerJson(id = "p1")))
        viewModel.refreshProviders()
        harness.takeRequest()
        harness.enqueue(providerJson(id = "p1"))

        viewModel.openEditProvider("p1")
        viewModel.onEvent(LlmSettingsEvent.SetFormApiKey("sk-new"))
        viewModel.saveProvider()

        val body = harness.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"api_key\":\"sk-new\""))
    }

    @Test
    fun activatingAProviderMovesTheActiveFlag() = runBlocking {
        harness.enqueue(
            providersResponse(
                providerJson(id = "p1", isActive = true),
                providerJson(id = "p2", isActive = false)
            )
        )
        viewModel.refreshProviders()
        harness.takeRequest()
        harness.enqueueNoContent()

        viewModel.activateProvider("p2")

        val request = harness.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/llm-providers/p2/activate", request.path)
        val providers = viewModel.state.value.providers
        assertTrue(providers.single { it.id == "p2" }.isActive)
        assertFalse(providers.single { it.id == "p1" }.isActive)
        assertEquals(LlmNotice.ProviderActivated, viewModel.state.value.notice)
    }

    @Test
    fun deletingAProviderReloadsTheList() = runBlocking {
        harness.enqueue(providersResponse(providerJson(id = "p1")))
        viewModel.refreshProviders()
        harness.takeRequest()
        harness.enqueueNoContent()
        harness.enqueue(providersResponse())

        viewModel.deleteProvider("p1")

        val delete = harness.takeRequest()
        assertEquals("DELETE", delete.method)
        assertEquals("/api/llm-providers/p1", delete.path)
        val reload = harness.takeRequest()
        assertEquals("GET", reload.method)
        assertEquals("/api/llm-providers", reload.path)
        assertTrue(viewModel.state.value.providers.isEmpty())
        assertEquals(LlmNotice.ProviderDeleted, viewModel.state.value.notice)
    }

    @Test
    fun chunkTokensAcceptZeroOrTheSupportedWindow() = runBlocking {
        seedSettings()

        viewModel.applyChunkTokens("abc")
        assertEquals(LlmNotice.InvalidChunkTokens, viewModel.state.value.notice)
        viewModel.applyChunkTokens("-5")
        assertEquals(LlmNotice.InvalidChunkTokens, viewModel.state.value.notice)
        viewModel.applyChunkTokens("49")
        assertEquals(LlmNotice.InvalidChunkTokens, viewModel.state.value.notice)
        viewModel.applyChunkTokens("2001")
        assertEquals(LlmNotice.InvalidChunkTokens, viewModel.state.value.notice)
        assertTrue(settingsKinds().isEmpty())

        viewModel.applyChunkTokens("50")
        assertEquals(50, settingsRepository.current()?.chunkTokens)
        viewModel.applyChunkTokens("")
        assertEquals(0, settingsRepository.current()?.chunkTokens)
        viewModel.applyChunkTokens("2000")
        assertEquals(2000, settingsRepository.current()?.chunkTokens)
        assertEquals(3, settingsKinds().count { it == OutboxKind.SETTINGS })
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun skipSummaryIsQueuedThroughTheOutbox() = runBlocking {
        seedSettings()

        viewModel.applySkipSummary(true)
        assertEquals(true, settingsRepository.current()?.skipSummary)
        viewModel.applySkipSummary(true)
        assertEquals(1, settingsKinds().count { it == OutboxKind.SETTINGS })
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun promptsAreCappedAtEightThousandUtf8Bytes() = runBlocking {
        seedSettings()

        val ascii = "a".repeat(8000)
        viewModel.applyPrompt(LlmPromptKind.ENRICHMENT, ascii)
        assertEquals(ascii, settingsRepository.current()?.enrichmentPrompt)
        viewModel.applyPrompt(LlmPromptKind.ENRICHMENT, "a".repeat(8001))
        assertEquals(LlmNotice.PromptTooLong, viewModel.state.value.notice)
        assertEquals(1, settingsKinds().count { it == OutboxKind.SETTINGS })

        val multibyte = "й".repeat(4000)
        assertEquals(8000, utf8ByteCount(multibyte))
        viewModel.applyPrompt(LlmPromptKind.SUMMARY, multibyte)
        assertEquals(multibyte, settingsRepository.current()?.summaryPrompt)
        viewModel.applyPrompt(LlmPromptKind.SUMMARY, "й".repeat(4001))
        assertEquals(LlmNotice.PromptTooLong, viewModel.state.value.notice)
        assertEquals(2, settingsKinds().count { it == OutboxKind.SETTINGS })
    }

    @Test
    fun resettingAPromptClearsTheOverride() = runBlocking {
        seedSettings()
        viewModel.applyPrompt(LlmPromptKind.NORMALIZE, "custom")
        assertEquals("custom", settingsRepository.current()?.normalizePrompt)

        viewModel.resetPrompt(LlmPromptKind.NORMALIZE)

        assertEquals("", settingsRepository.current()?.normalizePrompt)
        assertEquals(2, settingsKinds().count { it == OutboxKind.SETTINGS })
    }

    @Test
    fun providerValidationRejectsAnIncompleteForm() = runBlocking {
        viewModel.onEvent(LlmSettingsEvent.OpenCreateProvider)
        viewModel.onEvent(LlmSettingsEvent.SetFormName("Local"))
        viewModel.onEvent(LlmSettingsEvent.SetFormBaseUrl("localhost:11434"))
        viewModel.onEvent(LlmSettingsEvent.SetFormModel("llama3"))

        viewModel.saveProvider()
        assertEquals(LlmProviderFormError.INVALID_BASE_URL, viewModel.state.value.providerForm?.error)

        viewModel.onEvent(LlmSettingsEvent.SetFormBaseUrl("http://localhost:11434/v1"))
        viewModel.onEvent(LlmSettingsEvent.SetFormName(" "))
        viewModel.saveProvider()
        assertEquals(LlmProviderFormError.REQUIRED_FIELDS, viewModel.state.value.providerForm?.error)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun promptDefaultsComeFromTheCorePipelineWithoutServerInfo() {
        assertEquals(PipelineDefaults.DEFAULT_NORMALIZE_PROMPT, LlmPromptKind.NORMALIZE.defaultFrom(null))
        assertEquals(PipelineDefaults.DEFAULT_TRANSLATE_PROMPT, LlmPromptKind.TRANSLATE.defaultFrom(null))
        assertEquals(PipelineDefaults.DEFAULT_SUMMARY_PROMPT, LlmPromptKind.SUMMARY.defaultFrom(null))
        assertEquals(PipelineDefaults.DEFAULT_ENRICHMENT_PROMPT, LlmPromptKind.ENRICHMENT.defaultFrom(null))
    }

    @Test
    fun blankServerInfoFallsBackToTheCorePipelineDefaults() {
        val serverInfo = serverInfoJson(normalizePromptDefault = "", summaryPromptDefault = " ")

        assertEquals(PipelineDefaults.DEFAULT_NORMALIZE_PROMPT, LlmPromptKind.NORMALIZE.defaultFrom(serverInfo))
        assertEquals(PipelineDefaults.DEFAULT_SUMMARY_PROMPT, LlmPromptKind.SUMMARY.defaultFrom(serverInfo))
        assertEquals("server translate", LlmPromptKind.TRANSLATE.defaultFrom(serverInfo))
    }

    private suspend fun createProvider(name: String, baseUrl: String) {
        viewModel.onEvent(LlmSettingsEvent.OpenCreateProvider)
        viewModel.onEvent(LlmSettingsEvent.SetFormName(name))
        viewModel.onEvent(LlmSettingsEvent.SetFormBaseUrl(baseUrl))
        viewModel.onEvent(LlmSettingsEvent.SetFormModel("llama3"))
        viewModel.onEvent(LlmSettingsEvent.SetFormApiKey("sk-local"))
        viewModel.saveProvider()
    }

    private suspend fun createStoredProvider(baseUrl: String) = localStore.create(
        LlmProviderCreateRequest(
            name = "Local",
            baseUrl = baseUrl,
            model = "llama3",
            forceJsonObject = false,
            apiKey = null
        )
    )

    private suspend fun seedSettings() {
        val settings = DeepReaderJson.decodeFromString<Settings>(settingsJson())
        database.syncStateDao().upsert(SyncStateEntity(settings = settings))
    }

    private suspend fun settingsKinds(): List<OutboxKind> = database.outboxDao().getAll().map { it.kind }
}

private fun serverInfoJson(
    normalizePromptDefault: String = "",
    translatePromptDefault: String = "server translate",
    summaryPromptDefault: String = "",
    enrichmentPromptDefault: String = ""
): ServerInfo = DeepReaderJson.decodeFromString(
    """
    {
      "http_port": 8080, "database_path": "deep_reader.db", "trust_proxy": false,
      "trusted_proxies": [], "login_max_attempts": 5, "login_attempt_window": "15m",
      "login_lockout_duration": "15m", "llm_api_base_url": "https://openrouter.ai/api/v1",
      "llm_model": "gpt-4o-mini", "llm_max_concurrent": 2, "llm_request_timeout": "2m",
      "llm_max_retries": 3, "llm_chunk_tokens": 400, "readability_timeout": "30s",
      "enrichment_version": 1, "enrichment_prompt_default": "$enrichmentPromptDefault",
      "summary_prompt_default": "$summaryPromptDefault", "normalize_prompt_default": "$normalizePromptDefault",
      "translate_prompt_default": "$translatePromptDefault", "bot_wall_signatures_default": "",
      "markdown_enabled": true, "markdown_base_url": "https://markdown.new", "markdown_timeout": "30s",
      "markdown_daily_limit": 500, "markdown_cost_per_article": 1, "log_level": "info",
      "log_format": "json", "sentry_dsn": "", "sentry_frontend_dsn": "", "sentry_environment": "",
      "version": "1.2.0-dev"
    }
    """.trimIndent()
)

private fun providersResponse(vararg providers: String): String = """{"providers":[${providers.joinToString(",")}]}"""
private fun providerJson(
    id: String,
    name: String = "OpenRouter",
    baseUrl: String = "https://openrouter.ai/api/v1",
    model: String = "openai/gpt-4o-mini",
    isActive: Boolean = true,
    forceJsonObject: Boolean = false,
    keyPreview: String = "****1234"
): String = """
    {
      "id": "$id", "name": "$name", "base_url": "$baseUrl", "model": "$model",
      "is_active": $isActive, "force_json_object": $forceJsonObject,
      "has_key": true, "key_preview": "$keyPreview",
      "created_at": "2026-08-01T00:00:00Z", "updated_at": "2026-08-01T00:00:00Z"
    }
""".trimIndent()

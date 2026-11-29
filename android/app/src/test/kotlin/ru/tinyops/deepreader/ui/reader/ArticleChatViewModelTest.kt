package ru.tinyops.deepreader.ui.reader

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.ChatRole
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.db.ArticlePayloadEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.local.ChatCompletionsClient
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedProviderSecretsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedProviderSecretsDataStore
import ru.tinyops.deepreader.data.repo.ChatRepository
import ru.tinyops.deepreader.data.repo.OutboxWriter
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.sync.FakeNetworkMonitor
import ru.tinyops.deepreader.data.sync.PassThroughCipher
import ru.tinyops.deepreader.data.sync.SyncHarness
import ru.tinyops.deepreader.data.sync.articleMetaEntity
import ru.tinyops.deepreader.di.NetworkModule
import ru.tinyops.deepreader.ui.words.MainDispatcherRule

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ArticleChatViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(dispatcher)

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness
    private lateinit var scope: CoroutineScope
    private lateinit var localProviders: LocalLlmProviderStore
    private lateinit var chatRepository: ChatRepository
    private lateinit var networkMonitor: FakeNetworkMonitor
    private lateinit var viewModel: ArticleChatViewModel

    @Before
    fun setUp() {
        harness = SyncHarness(File(tempFolder.root, "chat-vm"))
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val outboxWriter = OutboxWriter(harness.database, harness.scheduler)
        val settingsRepository = SettingsRepository(harness.database, outboxWriter, harness.authStore)
        localProviders = LocalLlmProviderStore(
            harness.database.localProviderDao(),
            EncryptedProviderSecretsStore(
                createEncryptedProviderSecretsDataStore(
                    File(tempFolder.root, "secrets.enc"),
                    PassThroughCipher,
                    scope
                )
            )
        )
        val prefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device.preferences_pb"), scope)
        )
        val localClient = ChatCompletionsClient(
            providers = localProviders,
            prefs = prefs,
            client = NetworkModule.providePlainOkHttpClient(),
            json = DeepReaderJson
        )
        chatRepository = ChatRepository(
            database = harness.database,
            authStore = harness.authStore,
            settingsRepository = settingsRepository,
            outboxWriter = outboxWriter,
            localChatClient = localClient,
            apiClient = harness.apiClient
        )
        networkMonitor = FakeNetworkMonitor(online = true)
    }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        scope.cancel()
        harness.close()
    }

    @Test
    fun serverModeStreamsSseAndClearQueuesOutboxWrite() = runTest(dispatcher) {
        harness.database.articleMetaDao().upsert(articleMetaEntity("a1"))
        val sseBody = buildString {
            append("event: delta\n")
            append("""data: {"delta":"First "}""")
            append("\n\n")
            append("event: delta\n")
            append("""data: {"delta":"part."}""")
            append("\n\n")
            append("event: done\n")
            append(
                """data: {"chat":{"article_id":"a1","messages":[""" +
                    """{"id":"u1","role":"user","content":"Why?",""" +
                    """"quote":"Claim","created_at":"2026-01-01T00:00:00Z"},""" +
                    """{"id":"a2","role":"assistant","content":"First part.",""" +
                    """"model":"gpt-4o","created_at":"2026-01-01T00:00:01Z"}""" +
                    """],"updated_at":"2026-01-01T00:00:01Z"}}"""
            )
            append("\n\n")
        }
        harness.server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )

        startViewModel()
        viewModel.sendQuestion("Why?", "Claim")
        awaitCondition { viewModel.state.value.messages.size == 2 && !viewModel.state.value.isStreaming }

        val messages = viewModel.state.value.messages
        assertEquals("Claim", messages[0].quote)
        assertEquals("First part.", messages[1].content)
        assertEquals("gpt-4o", viewModel.state.value.latestModel)

        viewModel.clearChat()
        awaitCondition { viewModel.state.value.messages.isEmpty() }
        val queued = harness.database.outboxDao().getByKind(OutboxKind.CHAT)
        assertEquals(1, queued.size)
    }

    @Test
    fun localModeStreamsDirectlyFromActiveProviderAndPersistsLocally() = runTest(dispatcher) {
        harness.authStore.enterLocalMode()
        localProviders.create(
            LlmProviderCreateRequest(
                name = "Local",
                baseUrl = harness.server.url("/v1").toString().trimEnd('/'),
                model = "llama-local",
                forceJsonObject = false,
                apiKey = "sk-local"
            )
        )
        harness.database.articleMetaDao().upsert(articleMetaEntity("a1"))
        harness.database.articlePayloadDao().upsert(
            ArticlePayloadEntity(
                id = "a1",
                status = ArticleStatus.ENRICHED,
                title = "Local Article",
                author = "Author",
                lang = "en",
                originalText = "SQLite uses WAL mode for concurrency.",
                contentFormat = "plain",
                sourceType = "article",
                summary = "Summary",
                tokens = emptyList(),
                enrichment = null,
                enrichmentVersion = 1,
                enrichmentCoverage = 1.0,
                llmModel = "llama-local",
                progressStage = "",
                syncedUpdatedAt = ""
            )
        )
        val openAiSse = buildString {
            append("""data: {"choices":[{"delta":{"content":"Local "}}]}""")
            append("\n\n")
            append("""data: {"choices":[{"delta":{"content":"answer!"}}]}""")
            append("\n\n")
            append("data: [DONE]\n\n")
        }
        harness.server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(openAiSse)
        )

        startViewModel()
        viewModel.sendQuestion("How does concurrency work?", "SQLite uses WAL mode")
        awaitCondition { viewModel.state.value.messages.size == 2 && !viewModel.state.value.isStreaming }

        val stored = viewModel.state.value.messages
        assertEquals(ChatRole.USER, stored[0].role)
        assertEquals("SQLite uses WAL mode", stored[0].quote)
        assertEquals("Local answer!", stored[1].content)
        assertEquals("llama-local", stored[1].model)

        viewModel.clearChat()
        awaitCondition { viewModel.state.value.messages.isEmpty() }
        assertTrue(harness.database.outboxDao().getByKind(OutboxKind.CHAT).isEmpty())
    }

    private fun kotlinx.coroutines.test.TestScope.startViewModel() {
        viewModel = ArticleChatViewModel(
            savedStateHandle = SavedStateHandle(mapOf(ReaderViewModel.ARTICLE_ID_ARG to "a1")),
            chatRepository = chatRepository,
            networkMonitor = networkMonitor,
            authStore = harness.authStore,
            localProviders = localProviders
        )
        backgroundScope.launch { viewModel.state.collect() }
    }

    private suspend fun awaitCondition(predicate: () -> Boolean) {
        withContext(Dispatchers.Default.limitedParallelism(1)) {
            withTimeout(5_000) {
                while (!predicate()) {
                    dispatcher.scheduler.runCurrent()
                    delay(10)
                }
            }
        }
    }
}

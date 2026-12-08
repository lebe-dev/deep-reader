package ru.tinyops.deepreader.ui.settings

import androidx.lifecycle.viewModelScope
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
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
import ru.tinyops.deepreader.core.model.ApiTokenScope
import ru.tinyops.deepreader.core.model.ServerInfo
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.repo.ApiTokensRepository
import ru.tinyops.deepreader.data.sync.FakeNetworkMonitor
import ru.tinyops.deepreader.data.sync.SyncHarness
import ru.tinyops.deepreader.data.sync.configJson

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ApiSettingsViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var harness: SyncHarness
    private lateinit var scope: CoroutineScope
    private lateinit var networkMonitor: FakeNetworkMonitor
    private lateinit var repository: ApiTokensRepository
    private val server: MockWebServer get() = harness.server

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        scope = CoroutineScope(SupervisorJob() + dispatcher)
        harness = SyncHarness(tempFolder.newFolder())
        networkMonitor = FakeNetworkMonitor(online = true)
        repository = ApiTokensRepository(harness.api)
    }

    @After
    fun tearDown() {
        harness.close()
        scope.cancel()
        Dispatchers.resetMain()
    }

    private fun createViewModel(): ApiSettingsViewModel = ApiSettingsViewModel(
        repository = repository,
        networkMonitor = networkMonitor,
        authStore = harness.authStore,
        database = harness.database
    )

    @Test
    fun repositoryPerformsCrudAgainstApiTokensEndpoints() = runBlocking {
        val requests = mutableListOf<Pair<String, String>>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                requests += "${request.method} ${request.path}" to body
                return when {
                    request.method == "GET" && request.path == "/api/tokens" -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """
                            [
                              {
                                "id": "tok-1",
                                "name": "CLI",
                                "prefix": "dr_abc123",
                                "scope": "read",
                                "created_at": "2026-12-01T10:00:00Z",
                                "updated_at": "2026-12-01T10:00:00Z",
                                "last_used_at": null
                              }
                            ]
                            """.trimIndent()
                        )
                    request.method == "POST" && request.path == "/api/tokens" -> MockResponse()
                        .setResponseCode(201)
                        .setBody(
                            """
                            {
                              "token": "dr_new_secret",
                              "item": {
                                "id": "tok-2",
                                "name": "MCP",
                                "prefix": "dr_new",
                                "scope": "write",
                                "created_at": "2026-12-02T10:00:00Z",
                                "updated_at": "2026-12-02T10:00:00Z",
                                "last_used_at": null
                              }
                            }
                            """.trimIndent()
                        )
                    request.method == "PATCH" && request.path == "/api/tokens/tok-2" -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """
                            {
                              "id": "tok-2",
                              "name": "MCP Read",
                              "prefix": "dr_new",
                              "scope": "read",
                              "created_at": "2026-12-02T10:00:00Z",
                              "updated_at": "2026-12-02T11:00:00Z",
                              "last_used_at": null
                            }
                            """.trimIndent()
                        )
                    request.method == "DELETE" && request.path == "/api/tokens/tok-2" ->
                        MockResponse().setResponseCode(204)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val listed = repository.list()
        assertEquals(1, listed.size)
        assertEquals("tok-1", listed.single().id)

        val created = repository.create("MCP", ApiTokenScope.WRITE)
        assertEquals("dr_new_secret", created.token)
        assertEquals(ApiTokenScope.WRITE, created.item.scope)

        val updated = repository.update("tok-2", name = "MCP Read", scope = ApiTokenScope.READ)
        assertEquals("MCP Read", updated.name)
        assertEquals(ApiTokenScope.READ, updated.scope)

        repository.revoke("tok-2")

        assertEquals(
            listOf(
                "GET /api/tokens",
                "POST /api/tokens",
                "PATCH /api/tokens/tok-2",
                "DELETE /api/tokens/tok-2"
            ),
            requests.map { it.first }
        )
        assertTrue(requests[1].second.contains("\"scope\":\"write\""))
        assertTrue(requests[2].second.contains("\"name\":\"MCP Read\""))
    }

    @Test
    fun serverSettingsIncludesPublicApiAndMcpRows() {
        val baseInfo = DeepReaderJson.decodeFromString<ru.tinyops.deepreader.core.model.ConfigResponse>(
            configJson()
        ).serverInfo
        val info: ServerInfo = baseInfo.copy(publicApiEnabled = true, mcpEnabled = false)

        val rows = serverGroups(info).flatMap { it.rows }.associate { it.label to it.value }

        assertEquals("true", rows["PUBLIC_API_ENABLED"])
        assertEquals("false", rows["MCP_ENABLED"])
    }

    @Test
    fun viewModelObservesServerFlagsOriginAndLoadsTokens() = runBlocking {
        val baseInfo = DeepReaderJson.decodeFromString<ru.tinyops.deepreader.core.model.ConfigResponse>(
            configJson()
        ).serverInfo
        harness.database.syncStateDao().upsert(
            SyncStateEntity(
                cursor = "2026-12-01T10:00:00Z",
                serverInfo = baseInfo.copy(publicApiEnabled = true, mcpEnabled = false)
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                [
                  {
                    "id": "tok-1",
                    "name": "Existing",
                    "prefix": "dr_ex1",
                    "scope": "read",
                    "created_at": "2026-12-01T10:00:00Z",
                    "updated_at": "2026-12-01T10:00:00Z",
                    "last_used_at": null
                  }
                ]
                """.trimIndent()
            )
        )

        val viewModel = createViewModel()
        val loadedState = awaitState(viewModel) {
            it.publicApiEnabled && it.loaded && it.serverOrigin.isNotEmpty()
        }

        assertTrue(loadedState.publicApiEnabled)
        assertFalse(loadedState.mcpEnabled)
        assertEquals(server.url("/").toString().trimEnd('/'), loadedState.serverOrigin)
        assertTrue(loadedState.loaded)
        assertEquals(listOf("tok-1"), loadedState.tokens.map { it.id })
        viewModel.viewModelScope.cancel()
    }

    private suspend fun awaitState(
        viewModel: ApiSettingsViewModel,
        predicate: (ApiSettingsUiState) -> Boolean
    ): ApiSettingsUiState = withTimeout(5_000) {
        while (!predicate(viewModel.state.value)) {
            dispatcher.scheduler.advanceUntilIdle()
            delay(10)
        }
        viewModel.state.value
    }

    @Test
    fun viewModelCreatesUpdatesAndRevokesTokens() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        val viewModel = createViewModel()
        awaitState(viewModel) { it.loaded && !it.loading }

        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """
                {
                  "token": "dr_tok2_plaintext",
                  "item": {
                    "id": "tok-2",
                    "name": "Agent",
                    "prefix": "dr_tok2",
                    "scope": "write",
                    "created_at": "2026-12-02T10:00:00Z",
                    "updated_at": "2026-12-02T10:00:00Z",
                    "last_used_at": null
                  }
                }
                """.trimIndent()
            )
        )
        viewModel.create("Agent", ApiTokenScope.WRITE)
        assertEquals("dr_tok2_plaintext", viewModel.state.value.revealedToken)
        assertEquals(ApiSettingsNotice.TokenCreated, viewModel.state.value.notice)
        assertEquals(listOf("tok-2"), viewModel.state.value.tokens.map { it.id })

        viewModel.dismissRevealedToken()
        assertNull(viewModel.state.value.revealedToken)

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "id": "tok-2",
                  "name": "Agent Read",
                  "prefix": "dr_tok2",
                  "scope": "read",
                  "created_at": "2026-12-02T10:00:00Z",
                  "updated_at": "2026-12-02T12:00:00Z",
                  "last_used_at": null
                }
                """.trimIndent()
            )
        )
        viewModel.update("tok-2", "Agent Read", ApiTokenScope.READ)
        assertEquals("Agent Read", viewModel.state.value.tokens.first().name)
        assertEquals(ApiTokenScope.READ, viewModel.state.value.tokens.first().scope)
        assertEquals(ApiSettingsNotice.TokenUpdated, viewModel.state.value.notice)

        server.enqueue(MockResponse().setResponseCode(204))
        viewModel.revoke("tok-2")
        assertTrue(viewModel.state.value.tokens.isEmpty())
        assertEquals(ApiSettingsNotice.TokenRevoked, viewModel.state.value.notice)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun mcpHelpersBuildEndpointAndBearerConfigSnippet() {
        assertEquals("https://reader.example.com/api/mcp", mcpEndpointUrl("https://reader.example.com/"))
        val snippet = mcpConfigJson("https://reader.example.com/")
        assertTrue(snippet.contains("\"url\": \"https://reader.example.com/api/mcp\""))
        assertTrue(snippet.contains("\"Authorization\": \"Bearer <YOUR_TOKEN>\""))
    }
}

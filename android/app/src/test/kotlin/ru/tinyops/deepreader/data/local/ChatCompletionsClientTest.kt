package ru.tinyops.deepreader.data.local

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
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
import ru.tinyops.deepreader.core.model.DEFAULT_REASONING_EFFORT
import ru.tinyops.deepreader.core.model.LlmProvider
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedProviderSecretsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedProviderSecretsDataStore
import ru.tinyops.deepreader.data.sync.PassThroughCipher

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatCompletionsClientTest {
    @Test
    fun fixedTemperatureFamiliesAreDetectedBeforeRequest() {
        listOf("gpt-6-luna", "openai/gpt-6-luna", "gpt-5", "o3-mini", "o1", "o4-mini")
            .forEach { assertFalse(modelSupportsTemperature(it)) }
        listOf("gpt-4o-mini", "claude-sonnet-4", "o10", "my-o3-model")
            .forEach { assertTrue(modelSupportsTemperature(it)) }
    }

    @Test
    fun fixedTemperatureModelOmitsFieldOnFirstCompletion() = runTest {
        createProvider(model = "openai/gpt-6-luna")
        server.enqueue(completion(summaryAnswer("Ready")))

        assertEquals("Ready", client.summarize("Title", "Body", settings).value)
        assertFalse(nextRequestBody().contains("temperature"))
        assertEquals(1, server.requestCount)
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var database: DeepReaderDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var providerStore: LocalLlmProviderStore
    private lateinit var client: ChatCompletionsClient

    private val settings: Settings = SettingsDefaults.defaultSettings()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            DeepReaderDatabase::class.java
        )
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val prefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device_prefs.preferences_pb"), scope)
        )
        val secrets = EncryptedProviderSecretsStore(
            createEncryptedProviderSecretsDataStore(File(tempFolder.root, "secrets.enc"), PassThroughCipher, scope)
        )
        providerStore = LocalLlmProviderStore(database.localProviderDao(), secrets)
        client = ChatCompletionsClient(providerStore, prefs, OkHttpClient(), DeepReaderJson)
    }

    @After
    fun tearDown() {
        database.close()
        scope.cancel()
        server.shutdown()
    }

    @Test
    fun aMissingProviderIsReportedAsATypedError() = runTest {
        assertFailsWith<ChatError.NoActiveProviderError> {
            client.summarize("Title", "Body", settings)
        }
        assertFailsWith<ChatError.NoActiveProviderError> {
            client.testConnection("missing")
        }
    }

    @Test
    fun aKeylessProviderSendsNoAuthorizationHeader() = runTest {
        createProvider(apiKey = null)
        server.enqueue(completion(summaryAnswer("A short summary.")))

        val result = client.summarize("Title", "Body", settings)

        assertEquals("A short summary.", result.value)
        assertEquals(10, result.usage.promptTokens)
        assertEquals(5, result.usage.completionTokens)
        assertEquals(15, result.usage.totalTokens)
        assertEquals(TEST_MODEL, result.model)
        val request = nextRequest()
        assertNull(request.getHeader("Authorization"))
        assertEquals("/v1/chat/completions", request.path)
    }

    @Test
    fun aStoredKeyIsSentAsABearerToken() = runTest {
        createProvider(apiKey = "sk-secret-9876")
        server.enqueue(completion(summaryAnswer("Stored")))

        client.summarize("Title", "Body", settings)

        assertEquals("Bearer sk-secret-9876", nextRequest().getHeader("Authorization"))
    }

    @Test
    fun aRejectedJsonSchemaIsRetriedWithJsonObject() = runTest {
        createProvider()
        server.enqueue(
            MockResponse().setResponseCode(400)
                .setBody("""{"error":{"message":"response_format json_schema is unsupported"}}""")
        )
        server.enqueue(completion(summaryAnswer("Retried")))

        val result = client.summarize("Title", "Body", settings)

        assertEquals("Retried", result.value)
        assertTrue(nextRequestBody().contains("\"type\":\"json_schema\""))
        val retryBody = nextRequestBody()
        assertTrue(retryBody.contains("\"type\":\"json_object\""))
        assertFalse(retryBody.contains("json_schema"))
    }

    @Test
    fun aMissingEndpointForStructuredOutputIsRetriedWithJsonObject() = runTest {
        createProvider()
        server.enqueue(
            MockResponse().setResponseCode(404)
                .setBody("""{"error":{"message":"No endpoints available for this model"}}""")
        )
        server.enqueue(completion(summaryAnswer("Routed")))

        val result = client.summarize("Title", "Body", settings)

        assertEquals("Routed", result.value)
        assertEquals(2, server.requestCount)
        assertTrue(nextRequestBody().contains("\"type\":\"json_schema\""))
        assertTrue(nextRequestBody().contains("\"type\":\"json_object\""))
    }

    @Test
    fun forceJsonObjectSkipsTheSchemaAttempt() = runTest {
        createProvider(forceJsonObject = true)
        server.enqueue(completion(summaryAnswer("Direct")))

        val result = client.summarize("Title", "Body", settings)

        assertEquals("Direct", result.value)
        assertEquals(1, server.requestCount)
        val body = nextRequestBody()
        assertTrue(body.contains("\"type\":\"json_object\""))
        assertFalse(body.contains("json_schema"))
    }

    @Test
    fun aRejectedTemperatureIsRetriedWithoutItAndRemembered() = runTest {
        createProvider()
        server.enqueue(temperatureRejection())
        server.enqueue(completion(summaryAnswer("Warm")))

        val first = client.summarize("Title", "Body", settings)

        assertEquals("Warm", first.value)
        val withTemperature = nextRequestBody()
        assertTrue(withTemperature.contains("\"temperature\":0.2"))
        val withoutTemperature = nextRequestBody()
        assertFalse(withoutTemperature.contains("temperature"))
        assertTrue(withoutTemperature.contains("\"type\":\"json_schema\""))
        assertEquals(2, server.requestCount)

        server.enqueue(completion(summaryAnswer("Second")))
        client.summarize("Title", "Body", settings)

        assertFalse(nextRequestBody().contains("temperature"))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun theTemperatureDecisionIsScopedToTheBaseUrlAndModel() = runTest {
        createProvider(model = "first-model")
        server.enqueue(temperatureRejection())
        server.enqueue(completion(summaryAnswer("First")))
        client.summarize("Title", "Body", settings)

        val other = createProvider(name = "Other", model = "second-model")
        providerStore.activate(other.id)
        server.enqueue(temperatureRejection())
        server.enqueue(completion(summaryAnswer("Other")))

        val result = client.summarize("Title", "Body", settings)

        assertEquals("Other", result.value)
        assertEquals(4, server.requestCount)
        val firstOfSecondModel = nextBodyAfter(2)
        assertTrue(firstOfSecondModel.contains("\"temperature\":0.2"))
    }

    @Test
    fun aRejectedReasoningEffortIsRetriedWithoutItAndRemembered() = runTest {
        createProvider(reasoningEffort = "high")
        server.enqueue(reasoningRejection())
        server.enqueue(completion(summaryAnswer("Reasoned")))

        val first = client.summarize("Title", "Body", settings)

        assertEquals("Reasoned", first.value)
        val withReasoning = nextRequestBody()
        assertTrue(withReasoning.contains("\"reasoning_effort\":\"high\""))
        val withoutReasoning = nextRequestBody()
        assertFalse(withoutReasoning.contains("reasoning_effort"))
        assertTrue(withoutReasoning.contains("\"type\":\"json_schema\""))
        assertEquals(2, server.requestCount)

        server.enqueue(completion(summaryAnswer("Second")))
        client.summarize("Title", "Body", settings)

        assertFalse(nextRequestBody().contains("reasoning_effort"))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun theDefaultReasoningEffortIsSent() = runTest {
        createProvider()
        server.enqueue(completion(summaryAnswer("Default")))

        client.summarize("Title", "Body", settings)

        assertTrue(nextRequestBody().contains("\"reasoning_effort\":\"medium\""))
    }

    @Test
    fun serverErrorsAreRetryable() = runTest {
        createProvider()
        server.enqueue(MockResponse().setResponseCode(500))

        val error = assertFailsWith<ChatError.ApiError> { client.summarize("Title", "Body", settings) }

        assertEquals(500, error.statusCode)
        assertTrue(error.retryable)
    }

    @Test
    fun rateLimitsAreRetryable() = runTest {
        createProvider()
        server.enqueue(MockResponse().setResponseCode(429))

        val error = assertFailsWith<ChatError.ApiError> { client.summarize("Title", "Body", settings) }

        assertTrue(error.retryable)
    }

    @Test
    fun otherClientErrorsArePermanent() = runTest {
        createProvider()
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"bad request"}}"""))

        val error = assertFailsWith<ChatError.ApiError> { client.summarize("Title", "Body", settings) }

        assertEquals(400, error.statusCode)
        assertFalse(error.retryable)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aMalformedCompleteAnswerIsPermanent() = runTest {
        createProvider()
        server.enqueue(completion("not json"))

        val error = assertFailsWith<ChatError.DecodeError> { client.summarize("Title", "Body", settings) }

        assertFalse(error.retryable)
        assertEquals("not json", error.raw)
    }

    @Test
    fun anEmptyAnswerIsRetryable() = runTest {
        createProvider()
        server.enqueue(completion(""))

        val error = assertFailsWith<ChatError.DecodeError> { client.summarize("Title", "Body", settings) }

        assertTrue(error.retryable)
    }

    @Test
    fun aTruncatedEnvelopeIsRetryable() = runTest {
        createProvider()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":["""))

        val error = assertFailsWith<ChatError.DecodeError> { client.summarize("Title", "Body", settings) }

        assertTrue(error.retryable)
    }

    @Test
    fun aTransportFailureIsRetryable() = runTest {
        val port = ServerSocket(0).use { it.localPort }
        createProvider(baseUrl = "http://127.0.0.1:$port/v1")

        val error = assertFailsWith<ChatError.TransportError> { client.summarize("Title", "Body", settings) }

        assertTrue(error.retryable)
    }

    @Test
    fun aFailingResponseBodyIsCapturedUpToEightKilobytes() = runTest {
        createProvider()
        server.enqueue(MockResponse().setResponseCode(500).setBody("x".repeat(10 * 1024)))

        val error = assertFailsWith<ChatError.ApiError> { client.summarize("Title", "Body", settings) }

        assertEquals(8 * 1024, error.body.length)
    }

    @Test
    fun theConnectionTestTargetsTheRequestedProvider() = runTest {
        val first = createProvider(name = "First", model = "first-model")
        val second = createProvider(name = "Second", model = "second-model")
        providerStore.activate(second.id)
        server.enqueue(completion("OK"))

        val model = client.testConnection(first.id)

        assertEquals("first-model", model)
        val body = nextRequestBody()
        assertTrue(body.contains("\"model\":\"first-model\""))
        assertFalse(body.contains("response_format"))
        assertFalse(body.contains("temperature"))
    }

    private suspend fun createProvider(
        name: String = "Local",
        model: String = TEST_MODEL,
        forceJsonObject: Boolean = false,
        reasoningEffort: String = DEFAULT_REASONING_EFFORT,
        apiKey: String? = "sk-test-1234",
        baseUrl: String = server.url("/v1").toString()
    ): LlmProvider = providerStore.create(
        LlmProviderCreateRequest(
            name = name,
            baseUrl = baseUrl,
            model = model,
            forceJsonObject = forceJsonObject,
            reasoningEffort = reasoningEffort,
            apiKey = apiKey
        )
    )

    private fun nextRequest(): RecordedRequest =
        requireNotNull(server.takeRequest(2, TimeUnit.SECONDS)) { "No request reached the server" }

    private fun nextRequestBody(): String = nextRequest().body.readUtf8()

    private fun nextBodyAfter(skip: Int): String {
        var body = ""
        repeat(skip + 1) { body = nextRequestBody() }
        return body
    }

    private fun completion(content: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(completionBody(content))

    private fun completionBody(content: String): String = buildJsonObject {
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

    private fun summaryAnswer(summary: String): String = buildJsonObject {
        put("summary", summary)
    }.toString()

    private fun temperatureRejection(): MockResponse = MockResponse()
        .setResponseCode(400)
        .setBody(
            """{"error":{"message":"Unsupported value: 'temperature' does not support 0.2 """ +
                """with this model. Only the default (1) value is supported."}}"""
        )

    private fun reasoningRejection(): MockResponse = MockResponse()
        .setResponseCode(400)
        .setBody(
            """{"error":{"message":"Unsupported parameter: 'reasoning_effort' is not supported """ +
                """with this model."}}"""
        )

    private companion object {
        const val TEST_MODEL = "test-model"
    }
}

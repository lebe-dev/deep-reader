package ru.tinyops.deepreader.data.api

import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import ru.tinyops.deepreader.core.model.AddArticleRequest
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.di.NetworkModule
import ru.tinyops.deepreader.telemetry.NoOpTelemetrySink
import ru.tinyops.deepreader.telemetry.SentryOkHttpInterceptor
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryConfig

class DeepReaderApiTest {
    private lateinit var server: MockWebServer
    private lateinit var session: FakeNetworkSession
    private lateinit var api: DeepReaderApi

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        session = FakeNetworkSession(serverUrl = server.url("/").toString())
        api = buildApi(session)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun pointsRequestsAtTheStoredServer() = runBlocking {
        server.enqueue(jsonBody(HEALTH_BODY))

        assertEquals("ok", api.health().status)
        assertEquals("/healthz", takeRequest(server).path)
    }

    @Test
    fun switchesServerAndKeepsItsPathPrefix() = runBlocking {
        val other = MockWebServer()
        other.start()
        try {
            other.enqueue(jsonBody(HEALTH_BODY))
            session.serverUrl = other.url("/deep-reader").toString()

            api.health()

            assertEquals("/deep-reader/healthz", takeRequest(other).path)
        } finally {
            other.shutdown()
        }
    }

    @Test
    fun failsAsOfflineWithoutAConfiguredServer(): Unit = runBlocking {
        session.serverUrl = null

        assertFailsWith<ApiError.OfflineError> { safeApiCall { api.health() } }
    }

    @Test
    fun treatsAnInvalidServerUrlAsOffline(): Unit = runBlocking {
        session.serverUrl = "not a url"

        assertFailsWith<ApiError.OfflineError> { safeApiCall { api.health() } }
    }

    @Test
    fun injectsTheBearerToken() = runBlocking {
        session.authToken = "secret-token"
        server.enqueue(jsonBody("[]"))

        assertTrue(api.listPasskeys().isEmpty())

        assertEquals("Bearer secret-token", takeRequest(server).getHeader("Authorization"))
    }

    @Test
    fun omitsTheBearerTokenWhenSignedOut() = runBlocking {
        session.authToken = null
        server.enqueue(jsonBody("[]"))

        api.listPasskeys()

        assertNull(takeRequest(server).getHeader("Authorization"))
    }

    @Test
    fun probesACandidateServerAnonymously() = runBlocking {
        val candidate = MockWebServer()
        candidate.start()
        try {
            session.authToken = "secret-token"
            candidate.enqueue(jsonBody(UNAUTHENTICATED_CONFIG_BODY))

            val result = api.probeServer(candidate.url("/").toString())

            val request = takeRequest(candidate)
            assertEquals("/api/config", request.path)
            assertNull(request.getHeader("Authorization"))
            assertNull(request.getHeader(BaseUrlInterceptor.OVERRIDE_HEADER))
            assertTrue(result is ConfigResult.Unauthenticated)
        } finally {
            candidate.shutdown()
        }
    }

    @Test
    fun rejectsAProbeThatIsNotADeepReaderServer(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html></html>"))

        val error = assertFailsWith<ApiError.ServerError> {
            api.probeServer(server.url("/").toString())
        }

        assertEquals(200, error.status)
    }

    @Test
    fun decodesTheAnonymousConfigShape() = runBlocking {
        server.enqueue(jsonBody(UNAUTHENTICATED_CONFIG_BODY))

        val result = assertIs<ConfigResult.Unauthenticated>(api.fetchConfig())

        assertTrue(result.auth.initialized)
        assertFalse(result.auth.authenticated)
        assertFalse(result.auth.passkeyEnabled)
        assertEquals("2026-07-31T12:00:00Z", result.serverTime)
    }

    @Test
    fun decodesTheAuthenticatedConfigAndGoNullLists() = runBlocking {
        server.enqueue(jsonBody(fixture("config_null_lists.json")))

        val result = assertIs<ConfigResult.Authenticated>(api.fetchConfig("2026-07-31T00:00:00Z"))

        val config = result.config
        assertEquals("B1", config.settings.cefrLevel)
        assertTrue(config.articles.isEmpty())
        assertTrue(config.progress.isEmpty())
        assertTrue(config.vocab.isEmpty())
        assertTrue(config.collapsed.isEmpty())
        assertTrue(config.serverInfo.trustedProxies.isEmpty())
        assertEquals("2026-07-31T00:00:00Z", takeRequest(server).requestUrl?.queryParameter("since"))
    }

    @Test
    fun fetchesAnEnrichedPayloadAndPassesCacheControlThrough() = runBlocking {
        server.enqueue(
            jsonBody(fixture("article_enriched.json"))
                .setHeader("Cache-Control", "private, max-age=31536000, immutable")
        )

        val response = api.getArticle("a1", version = "v1", cacheControl = CACHE_CONTROL_NO_STORE)

        assertEquals(200, response.code())
        assertEquals("private, max-age=31536000, immutable", response.headers()["Cache-Control"])
        response.body()?.close()

        val request = takeRequest(server)
        assertEquals("/api/articles/a1", request.requestUrl?.encodedPath)
        assertEquals("v1", request.requestUrl?.queryParameter("v"))
        assertEquals(CACHE_CONTROL_NO_STORE, request.getHeader("Cache-Control"))
    }

    @Test
    fun readsAnEnrichedPayloadAsReady() = runBlocking {
        server.enqueue(jsonBody(fixture("article_enriched.json")))

        val result = assertIs<ArticleFetchResult.Ready>(api.fetchArticle("a1"))

        val payload = result.payload
        assertEquals("enriched", payload.status)
        assertEquals(4, payload.tokens.size)
        val enrichment = assertNotNull(payload.enrichment)
        assertEquals(1, enrichment.difficultWords.size)
        assertTrue(enrichment.phrases.isEmpty())
        assertTrue(enrichment.sentences.isEmpty())
        assertTrue(enrichment.glossary.isEmpty())
    }

    @Test
    fun readsAConflictAsProcessingAndDecodesNullTokens() = runBlocking {
        server.enqueue(jsonBody(fixture("article_processing.json")).setResponseCode(409))

        val result = assertIs<ArticleFetchResult.Processing>(api.fetchArticle("a2"))

        assertEquals("enriching", result.payload.status)
        assertEquals("Translating (3/5)", result.payload.progressStage)
        assertTrue(result.payload.tokens.isEmpty())
    }

    @Test
    fun classifiesAMissingArticleAsAClientError() = runBlocking {
        server.enqueue(
            jsonBody("""{"error":"article not found"}""").setResponseCode(404)
        )

        val error = assertFailsWith<ApiError.ClientError> { api.fetchArticle("missing") }

        assertEquals(404, error.status)
        assertTrue(error.body.contains("article not found"))
    }

    @Test
    fun classifiesTransportFailuresAsOffline(): Unit = runBlocking {
        val unreachable = MockWebServer()
        unreachable.start()
        val url = unreachable.url("/").toString()
        unreachable.shutdown()
        session.serverUrl = url

        assertFailsWith<ApiError.OfflineError> { api.fetchArticle("a1") }
    }

    @Test
    fun classifiesUnauthorizedAndKeepsTheBody() = runBlocking {
        server.enqueue(jsonBody("""{"error":"invalid username or password"}""").setResponseCode(401))

        val error = assertFailsWith<ApiError.UnauthorizedError> { safeApiCall { api.logout() } }

        assertTrue(error.body.contains("invalid username or password"))
    }

    @Test
    fun classifiesRateLimitingWithRetryAfter() = runBlocking {
        server.enqueue(
            jsonBody("""{"error":"rate limit exceeded; slow down"}""")
                .setResponseCode(429)
                .setHeader("Retry-After", "7")
        )

        val error = assertFailsWith<ApiError.RateLimitedError> { safeApiCall { api.getStats() } }

        assertEquals(7L, error.retryAfterSeconds)
    }

    @Test
    fun classifiesRateLimitingWithoutRetryAfter() = runBlocking {
        server.enqueue(jsonBody("""{"error":"rate limit exceeded"}""").setResponseCode(429))

        val error = assertFailsWith<ApiError.RateLimitedError> { safeApiCall { api.getStats() } }

        assertNull(error.retryAfterSeconds)
    }

    @Test
    fun classifiesOtherClientErrors() = runBlocking {
        server.enqueue(jsonBody("""{"error":"invalid body"}""").setResponseCode(400))

        val error = assertFailsWith<ApiError.ClientError> {
            safeApiCall { api.addArticle(AddArticleRequest(url = "not a url")) }
        }

        assertEquals(400, error.status)
        assertEquals("""{"error":"invalid body"}""", error.body)
    }

    @Test
    fun classifiesServerErrors() = runBlocking {
        server.enqueue(jsonBody("""{"error":"internal server error"}""").setResponseCode(500))

        val error = assertFailsWith<ApiError.ServerError> { safeApiCall { api.getStats() } }

        assertEquals(500, error.status)
    }

    @Test
    fun acceptsAnEmptyNoContentResponse() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))

        api.logout()

        assertEquals("/api/logout", takeRequest(server).path)
    }

    private fun takeRequest(from: MockWebServer): RecordedRequest =
        assertNotNull(from.takeRequest(5, TimeUnit.SECONDS), "no request reached the server")

    private fun buildApi(sessionProvider: NetworkSessionProvider): DeepReaderApi {
        val client = NetworkModule.provideApiOkHttpClient(
            NetworkModule.providePlainOkHttpClient(),
            BaseUrlInterceptor(sessionProvider),
            AuthInterceptor(sessionProvider),
            SentryOkHttpInterceptor(SentryReporter(TelemetryConfig.disabled(), NoOpTelemetrySink))
        )
        return NetworkModule.provideDeepReaderApi(client, DeepReaderJson)
    }

    private fun jsonBody(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private fun fixture(name: String): String =
        assertNotNull(javaClass.getResource("/api/$name"), "missing fixture $name").readText()

    private companion object {
        const val HEALTH_BODY = """{"status":"ok","version":"1.2.0-dev"}"""
        const val UNAUTHENTICATED_CONFIG_BODY = """
            {
              "auth": {"initialized": true, "authenticated": false, "passkey_enabled": false},
              "sentry": {"dsn": "", "environment": "", "release": ""},
              "server_time": "2026-07-31T12:00:00Z"
            }
        """
    }
}

private class FakeNetworkSession(
    @Volatile var serverUrl: String? = null,
    @Volatile var authToken: String? = null
) : NetworkSessionProvider {
    override suspend fun session(): NetworkSession = NetworkSession(serverUrl, authToken)
}

package ru.tinyops.deepreader.data.api

import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test

class ApiInterceptorsTest {
    private class FakeSessionProvider(initial: NetworkSession) : NetworkSessionProvider {
        var session: NetworkSession = initial

        override suspend fun session(): NetworkSession = session
    }

    private lateinit var server: MockWebServer
    private lateinit var provider: FakeSessionProvider
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        provider = FakeSessionProvider(NetworkSession())
        val baseUrlInterceptor = BaseUrlInterceptor(provider)
        val authInterceptor = AuthInterceptor(provider)
        client = OkHttpClient.Builder()
            .addInterceptor(baseUrlInterceptor)
            .addInterceptor(authInterceptor)
            .build()
        server.enqueue(MockResponse().setResponseCode(200))
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun rewritesTheRequestOntoTheConnectedServer() {
        provider.session = NetworkSession(serverUrl = server.url("/base").toString(), authToken = "token")

        execute("http://localhost/api/articles?since=1")

        val recorded = server.takeRequest()
        assertEquals("/base/api/articles?since=1", recorded.path)
        assertEquals("Bearer token", recorded.getHeader("Authorization"))
    }

    @Test
    fun leavesTheTokenOffWhenTheSessionHasNone() {
        provider.session = NetworkSession(serverUrl = server.url("/base").toString(), authToken = " ")

        execute("http://localhost/api/articles")

        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun keepsUnauthenticatedEndpointsAnonymous() {
        provider.session = NetworkSession(serverUrl = server.url("/base").toString(), authToken = "token")
        val paths = listOf(
            "/healthz",
            "/api/login",
            "/api/setup",
            "/api/passkeys/login/begin",
            "/api/passkeys/login/finish"
        )

        for (path in paths) {
            server.enqueue(MockResponse().setResponseCode(200))
            execute("http://localhost$path")
            assertNull(server.takeRequest().getHeader("Authorization"), path)
        }
    }

    @Test
    fun probesACandidateServerWithoutTheTokenOrTheOverrideHeader() {
        provider.session = NetworkSession(serverUrl = server.url("/base").toString(), authToken = "token")
        val probeUrl = server.url("/candidate").toString()

        execute("http://localhost/api/status", overrideServerUrl = probeUrl)

        val recorded = server.takeRequest()
        assertEquals("/candidate/api/status", recorded.path)
        assertNull(recorded.getHeader("Authorization"))
        assertNull(recorded.getHeader(BaseUrlInterceptor.OVERRIDE_HEADER))
    }

    @Test
    fun failsWhenNoServerIsConfigured() {
        assertFailsWith<IOException> {
            execute("http://localhost/api/articles")
        }
    }

    @Test
    fun failsForAnUnparsableStoredServerUrl() {
        provider.session = NetworkSession(serverUrl = "not a url", authToken = null)

        assertFailsWith<IOException> {
            execute("http://localhost/api/articles")
        }
    }

    private fun execute(url: String, overrideServerUrl: String? = null) {
        val builder = Request.Builder().url(url)
        if (overrideServerUrl != null) {
            builder.header(BaseUrlInterceptor.OVERRIDE_HEADER, overrideServerUrl)
        }
        runBlocking {
            client.newCall(builder.build()).execute().close()
        }
    }
}

package ru.tinyops.deepreader.telemetry

import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test

class SentryOkHttpInterceptorTest {
    private class RecordingSink : TelemetrySink {
        val breadcrumbs = mutableListOf<Triple<String, String, Map<String, Any>>>()

        override fun captureException(error: Throwable, area: TelemetryArea, attributes: Map<String, Any>) = Unit

        override fun captureMessage(message: String, area: TelemetryArea, attributes: Map<String, Any>) = Unit

        override fun addBreadcrumb(category: String, message: String, data: Map<String, Any>) {
            breadcrumbs += Triple(category, message, data)
        }
    }

    private lateinit var server: MockWebServer
    private lateinit var sink: RecordingSink
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        sink = RecordingSink()
        client = clientFor(
            SentryReporter(
                TelemetryConfig(dsn = "https://public@example.invalid/1", environment = "test", release = "test"),
                sink
            )
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun collapsesArticleAndVocabularyIdentifiers() {
        val ulid = "01ARZ3NDEKTSV4RRFFQ69G5FAV"
        val uuid = "3f2504e0-4f89-11d3-9a0c-0305e82c3301"
        val paths = listOf(
            "/api/articles/$ulid" to "GET /api/articles/:id",
            "/api/articles/$uuid/pin" to "GET /api/articles/:id/pin",
            "/api/articles/42" to "GET /api/articles/:id",
            "/api/vocab/${"a".repeat(41)}" to "GET /api/vocab/:id"
        )

        for ((path, _) in paths) {
            server.enqueue(MockResponse().setResponseCode(200))
            execute(request(path))
        }

        assertEquals(paths.map { it.second }, sink.breadcrumbs.map { it.second })
        assertTrue(sink.breadcrumbs.all { it.first == SentryReporter.CATEGORY_HTTP })
        assertTrue(sink.breadcrumbs.all { it.third["status_code"] == 200 })
    }

    @Test
    fun neverRecordsTheQueryString() {
        server.enqueue(MockResponse().setResponseCode(200))

        execute(request("/api/config?since=2026-01-01T00:00:00Z&token=secret"))

        val message = sink.breadcrumbs.single().second
        assertEquals("GET /api/config", message)
        assertTrue(!message.contains("secret"))
    }

    @Test
    fun marksTransportFailuresWithTheNormalizedPath() {
        val ulid = "01ARZ3NDEKTSV4RRFFQ69G5FAV"
        val url = server.url("/api/articles/$ulid")
        server.shutdown()

        assertFailsWith<IOException> {
            client.newCall(Request.Builder().url(url).build()).execute().close()
        }

        val breadcrumb = sink.breadcrumbs.single()
        assertEquals("GET /api/articles/:id", breadcrumb.second)
        assertEquals(true, breadcrumb.third["failed"])
    }

    @Test
    fun skipsTelemetryTrafficAndDisabledReporters() {
        val disabledSink = RecordingSink()
        val disabledClient = clientFor(SentryReporter(TelemetryConfig.disabled(), disabledSink))
        server.enqueue(MockResponse().setResponseCode(200))
        disabledClient.newCall(request("/api/config")).execute().close()

        server.enqueue(MockResponse().setResponseCode(200))
        execute(
            request("/api/envelope")
                .newBuilder()
                .header("X-Sentry-Auth", "Sentry sentry_key=abc")
                .build()
        )

        assertTrue(disabledSink.breadcrumbs.isEmpty())
        assertTrue(sink.breadcrumbs.isEmpty())
    }

    private fun clientFor(reporter: SentryReporter): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(SentryOkHttpInterceptor(reporter))
        .build()

    private fun request(path: String): Request = Request.Builder().url(server.url(path)).build()

    private fun execute(request: Request) {
        client.newCall(request).execute().close()
    }
}

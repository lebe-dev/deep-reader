package ru.tinyops.deepreader.telemetry

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.sentry.Breadcrumb
import io.sentry.SentryEvent
import io.sentry.protocol.Message
import io.sentry.protocol.Request
import io.sentry.protocol.SentryException
import io.sentry.protocol.User
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.data.api.ApiError

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SentryReporterTest {
    @Test
    fun blankDsnDisablesEveryReporterCall() {
        val sink = RecordingSink()
        val reporter = SentryReporter(config(dsn = ""), sink)

        assertFalse(reporter.isEnabled)
        reporter.capture("sync", RuntimeException("boom"))
        reporter.captureWarning("sync", "persist() returned false")
        reporter.breadcrumb(SentryReporter.CATEGORY_HTTP, "GET /api/articles")
        reporter.navigationBreadcrumb("library")

        assertTrue(sink.exceptions.isEmpty())
        assertTrue(sink.messages.isEmpty())
        assertTrue(sink.breadcrumbs.isEmpty())
    }

    @Test
    fun blankDsnSkipsSdkInitialization() {
        val context: Context = ApplicationProvider.getApplicationContext()

        assertFalse(SentryInitializer.install(context, enabled = true, config = config(dsn = "")))
    }

    @Test
    fun optedOutUserNeverStartsTheSdk() {
        val context: Context = ApplicationProvider.getApplicationContext()

        assertFalse(SentryInitializer.install(context, enabled = false, config = config()))
        assertFalse(SentryInitializer.setEnabled(context, enabled = false, config = config()))
    }

    @Test
    fun enabledReporterForwardsAreaAndRedactedAttributes() {
        val sink = RecordingSink()
        val reporter = SentryReporter(config(), sink)

        reporter.capture(
            area = "api",
            error = RuntimeException("boom"),
            attributes = mapOf(
                "kind" to "add_text",
                "http_status" to 400,
                "password" to "hunter2",
                "url" to "https://example.com/private",
                "prompt" to "private prompt"
            )
        )

        val captured = sink.exceptions.single()
        assertEquals(TelemetryArea.API, captured.area)
        assertEquals(setOf("kind", "http_status"), captured.attributes.keys)
        assertEquals("add_text", captured.attributes["kind"])
        assertEquals(400, captured.attributes["http_status"])
    }

    @Test
    fun warningAndNavigationBreadcrumbAreRedactedAndScoped() {
        val sink = RecordingSink()
        val reporter = SentryReporter(config(), sink)

        reporter.captureWarning("reader", "failed on https://example.com/x?token=abc", mapOf("password" to "hunter2"))
        reporter.navigationBreadcrumb("reader/{articleId}")

        val warning = sink.messages.single()
        assertEquals(TelemetryArea.READER, warning.area)
        assertEquals("failed on [redacted-url]", warning.message)
        assertTrue(warning.attributes.isEmpty())

        val breadcrumb = sink.breadcrumbs.single()
        assertEquals(SentryReporter.CATEGORY_NAVIGATION, breadcrumb.category)
        assertEquals("reader/{articleId}", breadcrumb.message)
    }

    @Test
    fun everyDeclaredAreaRoundTrips() {
        listOf("api", "db", "sync", "reader", "vocab", "auth", "ui", "work").forEach { tag ->
            assertEquals(tag, TelemetryArea.fromTag(tag).tag)
        }
        assertEquals(TelemetryArea.UI, TelemetryArea.fromTag("unknown-area"))
    }

    @Test
    fun offlineAndCancelledOperationsAreNotErrors() {
        val sink = RecordingSink()
        val reporter = SentryReporter(config(), sink)

        reporter.capture("sync", ApiError.OfflineError())
        reporter.capture("api", IOException("socket closed"))
        reporter.capture("auth", CancellationException("dismissed"))
        reporter.capture("auth", GetCredentialCancellationException())
        reporter.capture("auth", CreateCredentialCancellationException())

        assertTrue(sink.exceptions.isEmpty(), "expected no telemetry for expected control flow")

        reporter.capture("sync", ApiError.ServerError(status = 500))
        assertEquals(1, sink.exceptions.size)
    }

    @Test
    fun payloadSummaryCarriesOnlyKindSortedKeysAndByteSize() {
        val reporter = SentryReporter(config(), RecordingSink())
        val payload = """{"url":"https://example.com/secret","password":"hunter2","text":"private article body"}"""

        val summary = reporter.payloadSummary("add_text", payload)

        assertEquals(setOf("kind", "payload_keys", "payload_bytes"), summary.keys)
        assertEquals("add_text", summary["kind"])
        assertEquals(listOf("password", "text", "url"), summary["payload_keys"])
        assertEquals(payload.toByteArray(Charsets.UTF_8).size, summary["payload_bytes"])

        val rendered = summary.toString()
        assertFalse(rendered.contains("hunter2"))
        assertFalse(rendered.contains("example.com"))
        assertFalse(rendered.contains("private article body"))
    }

    @Test
    fun payloadSummaryToleratesNonObjectPayloads() {
        val reporter = SentryReporter(config(), RecordingSink())

        assertEquals(emptyList<String>(), reporter.payloadSummary("lookup", "[1,2,3]")["payload_keys"])
        assertEquals(emptyList<String>(), reporter.payloadSummary("lookup", "not json")["payload_keys"])
        assertEquals(
            "not json".toByteArray(Charsets.UTF_8).size,
            reporter.payloadSummary("lookup", "not json")["payload_bytes"]
        )
    }

    @Test
    fun beforeSendScrubsRequestExtrasAndUser() {
        val event = SentryEvent(RuntimeException("GET https://example.com/x?token=abc failed"))
        event.request = Request().apply {
            url = "https://example.com/api/articles/1?password=hunter2"
            queryString = "password=hunter2"
            data = mapOf("password" to "hunter2")
            cookies = "session=abc"
            headers = mutableMapOf("Authorization" to "Bearer secret", "Content-Type" to "application/json")
        }
        event.setExtra("prompt", "private prompt")
        event.setExtra("text", "private article body")
        event.setExtra("note", "x".repeat(5000))
        event.setExtra("http_status", 500)
        event.setExtra("nested", mapOf("token" to "abc", "kind" to "add"))
        event.user = User().apply {
            username = "alice"
            email = "alice@example.com"
            ipAddress = "203.0.113.7"
        }

        val scrubbed = SentryScrubber.scrub(event)

        assertNull(scrubbed.request?.url)
        assertNull(scrubbed.request?.queryString)
        assertNull(scrubbed.request?.data)
        assertNull(scrubbed.request?.cookies)
        assertEquals(mapOf("Content-Type" to "application/json"), scrubbed.request?.headers)
        assertNull(scrubbed.getExtra("prompt"))
        assertNull(scrubbed.getExtra("text"))
        assertTrue((scrubbed.getExtra("note") as String).contains("[truncated]"))
        assertEquals(500, scrubbed.getExtra("http_status"))
        assertFalse((scrubbed.getExtra("nested") as Map<*, *>).containsKey("token"))
        assertEquals("alice", scrubbed.user?.username)
        assertNull(scrubbed.user?.email)
        assertNull(scrubbed.user?.ipAddress)
    }

    @Test
    fun beforeSendRedactsUrlsInMessagesAndExceptions() {
        val event = SentryEvent().apply {
            message = Message().apply { formatted = "GET https://example.com/a?token=abc with Bearer secret-token" }
            exceptions = listOf(
                SentryException().apply { value = "failed on https://example.com/b?password=hunter2" }
            )
        }

        val scrubbed = SentryScrubber.scrub(event)

        assertEquals("GET [redacted-url] with Bearer [redacted]", scrubbed.message?.formatted)
        assertFalse(scrubbed.exceptions?.single()?.value.orEmpty().contains("https://"))
        assertFalse(scrubbed.exceptions?.single()?.value.orEmpty().contains("hunter2"))
    }

    @Test
    fun beforeBreadcrumbDropsSecretsAndTruncatesLongData() {
        val breadcrumb = Breadcrumb().apply {
            category = SentryReporter.CATEGORY_HTTP
            message = "GET https://example.com/a?token=abc"
            setData("Authorization", "Bearer secret")
            setData("status_code", 500)
            setData("note", "x".repeat(5000))
        }

        val scrubbed = SentryScrubber.scrubBreadcrumb(breadcrumb)

        assertEquals("GET [redacted-url]", scrubbed.message)
        assertFalse(scrubbed.data.containsKey("Authorization"))
        assertEquals(500, scrubbed.data["status_code"])
        assertTrue((scrubbed.data["note"] as String).contains("[truncated]"))
    }

    @Test
    fun httpInterceptorRecordsOnlyMethodPathAndStatus() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(500).setBody("private response body"))
        server.start()
        try {
            val sink = RecordingSink()
            val reporter = SentryReporter(config(), sink)
            val client = OkHttpClient.Builder()
                .addInterceptor(SentryOkHttpInterceptor(reporter))
                .build()
            val request = okhttp3.Request.Builder()
                .url(server.url("/api/articles/123/progress?token=hunter2"))
                .header("Authorization", "Bearer secret")
                .post("private article body".toRequestBody("text/plain".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                assertEquals(500, response.code)
            }

            val breadcrumb = sink.breadcrumbs.single()
            assertEquals("POST /api/articles/:id/progress", breadcrumb.message)
            assertEquals(500, breadcrumb.data["status_code"])
            assertFalse(breadcrumb.message.contains("hunter2"))
            assertFalse(breadcrumb.message.contains("Bearer"))
            assertFalse(breadcrumb.data.toString().contains("private"))
            assertTrue(sink.exceptions.isEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun httpInterceptorCollapsesUlidIdentifiers() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200))
        server.start()
        try {
            val sink = RecordingSink()
            val reporter = SentryReporter(config(), sink)
            val client = OkHttpClient.Builder()
                .addInterceptor(SentryOkHttpInterceptor(reporter))
                .build()
            val articleId = "01JZ8K3M5N7P9Q2R4S6T8V0WXB"
            val request = okhttp3.Request.Builder()
                .url(server.url("/api/articles/$articleId/progress"))
                .build()

            client.newCall(request).execute().close()

            val breadcrumb = sink.breadcrumbs.single()
            assertEquals("GET /api/articles/:id/progress", breadcrumb.message)
            assertFalse(breadcrumb.message.contains(articleId))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun httpInterceptorKeepsTransportFailuresAsBreadcrumbsOnly() {
        val sink = RecordingSink()
        val reporter = SentryReporter(config(), sink)
        val client = OkHttpClient.Builder()
            .addInterceptor(SentryOkHttpInterceptor(reporter))
            .build()

        runCatching {
            client.newCall(okhttp3.Request.Builder().url("http://127.0.0.1:1/api/config").build())
                .execute()
                .close()
        }

        val breadcrumb = sink.breadcrumbs.single()
        assertEquals("GET /api/config", breadcrumb.message)
        assertTrue(breadcrumb.data["failed"] == true)
        assertTrue(sink.exceptions.isEmpty())
    }

    @Test
    fun httpInterceptorStaysSilentWhenDisabled() {
        val sink = RecordingSink()
        val reporter = SentryReporter(config(dsn = ""), sink)
        val client = OkHttpClient.Builder()
            .addInterceptor(SentryOkHttpInterceptor(reporter))
            .build()

        runCatching {
            client.newCall(okhttp3.Request.Builder().url("http://127.0.0.1:1/api/config").build())
                .execute()
                .close()
        }

        assertTrue(sink.breadcrumbs.isEmpty())
    }

    @Test
    fun releaseAndDsnFallbackFollowBuildTimeOnlyPolicy() {
        assertEquals("deep-reader-android@1.2.0-dev", TelemetryConfig.releaseFor("1.2.0-dev"))
        assertEquals("build", TelemetryConfig.resolveDsn("build", "runtime"))
        assertEquals("", TelemetryConfig.resolveDsn("", "runtime"))
        assertEquals("runtime", TelemetryConfig.resolveDsn("", "runtime", allowRuntimeFallback = true))
    }

    private fun config(dsn: String = TEST_DSN) = TelemetryConfig(
        dsn = dsn,
        environment = "test",
        release = TelemetryConfig.releaseFor("1.2.0-dev")
    )

    private class RecordingSink : TelemetrySink {
        val exceptions = mutableListOf<ExceptionCapture>()
        val messages = mutableListOf<MessageCapture>()
        val breadcrumbs = mutableListOf<BreadcrumbCapture>()

        override fun captureException(error: Throwable, area: TelemetryArea, attributes: Map<String, Any>) {
            exceptions += ExceptionCapture(error, area, attributes)
        }

        override fun captureMessage(message: String, area: TelemetryArea, attributes: Map<String, Any>) {
            messages += MessageCapture(message, area, attributes)
        }

        override fun addBreadcrumb(category: String, message: String, data: Map<String, Any>) {
            breadcrumbs += BreadcrumbCapture(category, message, data)
        }
    }

    private data class ExceptionCapture(
        val error: Throwable,
        val area: TelemetryArea,
        val attributes: Map<String, Any>
    )

    private data class MessageCapture(
        val message: String,
        val area: TelemetryArea,
        val attributes: Map<String, Any>
    )

    private data class BreadcrumbCapture(
        val category: String,
        val message: String,
        val data: Map<String, Any>
    )

    private class GetCredentialCancellationException : Exception()

    private class CreateCredentialCancellationException : Exception()

    private companion object {
        const val TEST_DSN = "https://public@example.invalid/1"
    }
}

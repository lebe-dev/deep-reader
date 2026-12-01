package ru.tinyops.deepreader.data.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxKind

class SyncTelemetryTest {
    private class Recorder : SyncErrorReporter {
        val calls = mutableListOf<Pair<String, Map<String, Any>>>()

        override fun capture(area: String, error: Throwable, attributes: Map<String, Any>) {
            calls += area to attributes + ("area" to area)
        }
    }

    private val recorder = Recorder()
    private val telemetry = SyncTelemetry(recorder)

    @Test
    fun reportsOnlyRedactedOutboxMetadata() {
        val payload = """{"article_id":"secret-article-id","position":"private reading text"}"""
        val entry = OutboxEntity(kind = OutboxKind.PROGRESS, payloadJson = payload, createdAt = "2026-01-01T00:00:00Z")

        telemetry.reportEntry("outbox_dropped", entry, ApiError.ClientError(422))

        val (area, attributes) = recorder.calls.single()
        assertEquals("sync", area)
        assertEquals("outbox_dropped", attributes["event"])
        assertEquals("progress", attributes["kind"])
        assertEquals(listOf("article_id", "position"), attributes["payload_keys"])
        assertEquals(payload.length, attributes["payload_bytes"])
        assertEquals(422, attributes["http_status"])
        assertFalse(attributes.values.any { it.toString().contains("secret-article-id") })
        assertFalse(attributes.values.any { it.toString().contains("private reading text") })
    }

    @Test
    fun toleratesAnUndecodablePayload() {
        val entry = OutboxEntity(kind = OutboxKind.CHAT, payloadJson = "not json", createdAt = "")

        telemetry.reportEntry("outbox_dropped", entry, ApiError.OfflineError())

        val attributes = recorder.calls.single().second
        assertEquals(emptyList<String>(), attributes["payload_keys"])
        assertEquals("not json".length, attributes["payload_bytes"])
        assertEquals(0, attributes["http_status"])
    }

    @Test
    fun mapsApiErrorsToHttpStatuses() {
        val entry = OutboxEntity(kind = OutboxKind.PIN, payloadJson = "{}", createdAt = "")

        telemetry.reportEntry("event", entry, ApiError.UnauthorizedError())
        telemetry.reportEntry("event", entry, ApiError.RateLimitedError())
        telemetry.reportEntry("event", entry, ApiError.ServerError(503))
        telemetry.reportEntry("event", entry, IllegalStateException("local failure"))

        assertEquals(listOf(401, 429, 503, 0), recorder.calls.map { it.second["http_status"] })
    }

    @Test
    fun reportsLookupBatchesWithoutTermText() {
        telemetry.reportLookups("lookups_dropped", 3, ApiError.ClientError(400))

        val (area, attributes) = recorder.calls.single()
        assertEquals("sync", area)
        assertEquals("lookups_dropped", attributes["event"])
        assertEquals("lookup", attributes["kind"])
        assertEquals(3, attributes["batch"])
    }

    @Test
    fun reportsATranslationFailureWithSurfaceLengthOnly() {
        val event = LookupEvent(
            id = "1",
            entryKey = "kind:key",
            kind = "word",
            articleId = "secret",
            articleTitle = "Private title",
            spanStart = 0,
            spanEnd = 1,
            surface = "perseverance",
            lemma = "perseverance",
            translation = "",
            context = "long private context",
            occurredAt = "2026-01-01T00:00:00Z"
        )

        telemetry.reportTranslation(event, ApiError.ServerError(500))

        val (area, attributes) = recorder.calls.single()
        assertEquals("vocab", area)
        assertEquals("translate", attributes["op"])
        assertEquals("word", attributes["kind"])
        assertEquals("perseverance".length, attributes["surface_len"])
        assertTrue(attributes.values.none { it.toString().contains("long private context") })
    }

    @Test
    fun reportsPullAndPrefetchEvents() {
        telemetry.reportPull(ApiError.OfflineError())
        telemetry.reportPayloadPrefetch(ApiError.ServerError(502))

        assertEquals(listOf("pull", "payload_prefetch"), recorder.calls.map { it.second["event"] })
        assertEquals(listOf(0, 502), recorder.calls.map { it.second["http_status"] })
    }
}

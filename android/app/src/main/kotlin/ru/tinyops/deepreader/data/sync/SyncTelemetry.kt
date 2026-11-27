package ru.tinyops.deepreader.data.sync

import kotlinx.serialization.json.jsonObject
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.db.OutboxEntity

/**
 * Formats sync failures for [SyncErrorReporter].
 *
 * Only the outbox kind, the payload key set, and the serialized byte size are
 * attached; raw article text, URLs, settings, and article identifiers stay out.
 */
internal class SyncTelemetry(private val reporter: SyncErrorReporter) {
    fun reportEntry(event: String, entry: OutboxEntity, error: Throwable) {
        val attributes = mapOf(
            "event" to event,
            "kind" to entry.kind.wireName,
            "payload_keys" to payloadKeys(entry),
            "payload_bytes" to entry.payloadJson.length
        ) + httpStatus(error)
        reporter.capture(AREA_SYNC, error, attributes)
    }

    fun reportLookups(event: String, count: Int, error: Throwable) {
        reporter.capture(
            AREA_SYNC,
            error,
            mapOf("event" to event, "kind" to "lookup", "batch" to count) + httpStatus(error)
        )
    }

    fun reportPull(error: Throwable) {
        reporter.capture(AREA_SYNC, error, mapOf("event" to EVENT_PULL) + httpStatus(error))
    }

    fun reportPayloadPrefetch(articleId: String, error: Throwable) {
        reporter.capture(
            AREA_SYNC,
            error,
            mapOf("event" to EVENT_PAYLOAD_PREFETCH, "article_id" to articleId) + httpStatus(error)
        )
    }

    fun reportTranslation(event: LookupEvent, error: Throwable) {
        reporter.capture(
            AREA_VOCAB,
            error,
            mapOf(
                "op" to "translate",
                "kind" to event.kind,
                "surface_len" to event.surface.length
            ) + httpStatus(error)
        )
    }

    private fun payloadKeys(entry: OutboxEntity): List<String> = runCatching {
        DeepReaderJson.parseToJsonElement(entry.payloadJson).jsonObject.keys.sorted()
    }.getOrDefault(emptyList())

    private fun httpStatus(error: Throwable): Map<String, Any> {
        val status = when (val failure = error as? ApiError) {
            is ApiError.UnauthorizedError -> HTTP_UNAUTHORIZED
            is ApiError.RateLimitedError -> HTTP_TOO_MANY_REQUESTS
            is ApiError.ClientError -> failure.status
            is ApiError.ServerError -> failure.status
            is ApiError.OfflineError, null -> 0
        }
        return mapOf("http_status" to status)
    }

    private companion object {
        const val AREA_SYNC = "sync"
        const val AREA_VOCAB = "vocab"
        const val EVENT_PULL = "pull"
        const val EVENT_PAYLOAD_PREFETCH = "payload_prefetch"
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_TOO_MANY_REQUESTS = 429
    }
}

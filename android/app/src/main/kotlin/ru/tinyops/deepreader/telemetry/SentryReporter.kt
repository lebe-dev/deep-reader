package ru.tinyops.deepreader.telemetry

import java.io.IOException
import java.util.concurrent.CancellationException
import kotlinx.serialization.json.JsonObject
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.sync.SyncErrorReporter

/**
 * Redacted crash and error reporting for the native client.
 *
 * Every attribute map is filtered before it reaches the SDK, and the DSN is
 * optional: without one the reporter is a no-op, so callers can stay
 * unconditional.
 */
class SentryReporter(
    private val config: TelemetryConfig,
    private val sink: TelemetrySink
) : SyncErrorReporter {
    val isEnabled: Boolean get() = config.isEnabled

    override fun capture(area: String, error: Throwable, attributes: Map<String, Any>) {
        if (!isEnabled || isIgnored(error)) return
        sink.captureException(error, TelemetryArea.fromTag(area), SentryScrubber.scrubAttributes(attributes))
    }

    /** Reports a noteworthy condition that is not an exception. */
    fun captureWarning(area: String, message: String, attributes: Map<String, Any> = emptyMap()) {
        if (!isEnabled) return
        sink.captureMessage(
            SentryScrubber.redactText(message).orEmpty(),
            TelemetryArea.fromTag(area),
            SentryScrubber.scrubAttributes(attributes)
        )
    }

    /** Leaves a breadcrumb as the trail leading up to a later captured error. */
    fun breadcrumb(category: String, message: String, data: Map<String, Any> = emptyMap()) {
        if (!isEnabled) return
        sink.addBreadcrumb(
            category,
            SentryScrubber.redactText(message).orEmpty(),
            SentryScrubber.scrubAttributes(data)
        )
    }

    /** Records the current navigation destination by route pattern, never by arguments. */
    fun navigationBreadcrumb(route: String?) {
        breadcrumb(CATEGORY_NAVIGATION, route?.takeIf(String::isNotBlank) ?: UNKNOWN_ROUTE)
    }

    /**
     * Redacted outbox payload summary: the kind, the sorted key set, and the
     * UTF-8 byte size. Raw values, URLs, and article text never appear here.
     */
    fun payloadSummary(kind: String, payloadJson: String): Map<String, Any> = mapOf(
        KEY_KIND to kind,
        KEY_PAYLOAD_KEYS to payloadKeys(payloadJson),
        KEY_PAYLOAD_BYTES to payloadJson.toByteArray(Charsets.UTF_8).size
    )

    private fun payloadKeys(payloadJson: String): List<String> = runCatching {
        (DeepReaderJson.parseToJsonElement(payloadJson) as? JsonObject)?.keys?.sorted().orEmpty()
    }.getOrDefault(emptyList())

    /**
     * Network failures and user cancellations are expected control flow, not
     * incidents: offline sync retries later and a dismissed passkey sheet is a
     * deliberate choice.
     */
    private fun isIgnored(error: Throwable): Boolean = error is ApiError.OfflineError ||
        error is IOException ||
        error is CancellationException ||
        error.javaClass.simpleName in USER_CANCELLATION_ERRORS

    companion object {
        const val CATEGORY_HTTP = "http"
        const val CATEGORY_NAVIGATION = "navigation"

        private const val UNKNOWN_ROUTE = "unknown"
        private const val KEY_KIND = "kind"
        private const val KEY_PAYLOAD_KEYS = "payload_keys"
        private const val KEY_PAYLOAD_BYTES = "payload_bytes"

        private val USER_CANCELLATION_ERRORS = setOf(
            "GetCredentialCancellationException",
            "CreateCredentialCancellationException",
            "ClearCredentialStateException"
        )
    }
}

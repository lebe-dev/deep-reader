package ru.tinyops.deepreader.telemetry

import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/**
 * Leaves a redacted trail of API traffic for later captured failures.
 *
 * Only the method, a normalized path (identifiers collapsed to `:id`), and the
 * status code are recorded. Query strings, headers, and request or response
 * bodies never reach telemetry, and transport failures stay breadcrumbs because
 * offline retries are expected.
 */
@Singleton
class SentryOkHttpInterceptor @Inject constructor(
    private val reporter: SentryReporter
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!reporter.isEnabled || isTelemetryRequest(request)) {
            return chain.proceed(request)
        }

        val operation = describe(request)
        return try {
            val response = chain.proceed(request)
            reporter.breadcrumb(SentryReporter.CATEGORY_HTTP, operation, mapOf(KEY_STATUS_CODE to response.code))
            response
        } catch (error: IOException) {
            reporter.breadcrumb(SentryReporter.CATEGORY_HTTP, operation, mapOf(KEY_FAILED to true))
            throw error
        }
    }

    private fun describe(request: Request): String = request.method + " " + normalizePath(request.url.encodedPath)

    private fun isTelemetryRequest(request: Request): Boolean {
        if (request.header(HEADER_SENTRY_AUTH) != null) return true
        return request.url.encodedPath.contains(SENTRY_ENVELOPE_PATH)
    }

    private fun normalizePath(path: String): String {
        val normalized = path.split('/').joinToString("/") { segment ->
            if (isVolatileSegment(segment)) ID_SEGMENT else segment
        }
        return normalized.take(MAX_PATH_LENGTH)
    }

    /** Numeric, UUID, ULID, and long opaque identifiers carry no meaning in a breadcrumb. */
    private fun isVolatileSegment(segment: String): Boolean = segment.isNotEmpty() && (
        segment.all(Char::isDigit) ||
            UUID_PATTERN.matches(segment) ||
            ULID_PATTERN.matches(segment) ||
            segment.length > MAX_LITERAL_SEGMENT_LENGTH
        )

    private companion object {
        const val HEADER_SENTRY_AUTH = "X-Sentry-Auth"
        const val SENTRY_ENVELOPE_PATH = "/envelope"
        const val ID_SEGMENT = ":id"
        const val KEY_STATUS_CODE = "status_code"
        const val KEY_FAILED = "failed"
        const val MAX_PATH_LENGTH = 120
        const val MAX_LITERAL_SEGMENT_LENGTH = 40
        val UUID_PATTERN = Regex("""[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}""")

        /** Article and vocabulary records are ULIDs, so the path must not reveal them. */
        val ULID_PATTERN = Regex("""[0-9A-HJKMNP-TV-Z]{26}""")
    }
}

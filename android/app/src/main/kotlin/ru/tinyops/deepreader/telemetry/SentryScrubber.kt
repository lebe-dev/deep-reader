package ru.tinyops.deepreader.telemetry

import io.sentry.Breadcrumb
import io.sentry.SentryEvent
import io.sentry.protocol.Message
import io.sentry.protocol.Request
import io.sentry.protocol.SentryException
import io.sentry.protocol.User

/**
 * Last line of defence before telemetry leaves the device.
 *
 * Strips credentials, query strings, URLs, article bodies, and prompt contents
 * from events and breadcrumbs. The rules mirror the browser client: keep the
 * shape of the failure, never the user data behind it.
 */
object SentryScrubber {
    const val MAX_STRING_LENGTH = 2000

    private const val TRUNCATION_SUFFIX = "...[truncated]"
    private const val REDACTED_URL = "[redacted-url]"
    private const val REDACTED_EMAIL = "[redacted-email]"
    private const val REDACTED_BEARER = "Bearer [redacted]"
    private const val REDACTED_BASIC = "Basic [redacted]"
    private const val MAX_COLLECTION_SIZE = 50

    private val URL_PATTERN = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val BEARER_PATTERN = Regex("""(?i)\bbearer\s+[A-Za-z0-9._~+/=-]+""")
    private val BASIC_PATTERN = Regex("""(?i)\bbasic\s+[A-Za-z0-9+/=]+""")
    private val EMAIL_PATTERN = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")

    private val SENSITIVE_KEYS = setOf(
        "answer",
        "audio",
        "body",
        "chat",
        "content",
        "context",
        "cookie",
        "credentials",
        "email",
        "ip",
        "ipaddress",
        "message",
        "messages",
        "password",
        "payload",
        "prompt",
        "query",
        "querystring",
        "question",
        "quote",
        "raw",
        "text",
        "token",
        "transcript",
        "uri",
        "url"
    )

    private val SENSITIVE_KEY_FRAGMENTS = listOf(
        "authorization",
        "apikey",
        "credential",
        "cookie",
        "password",
        "passwd",
        "privatekey",
        "prompt",
        "secret",
        "session",
        "token"
    )

    /** Applies every event rule: request, extras, tags, message, exceptions, user. */
    fun scrub(event: SentryEvent): SentryEvent {
        event.request?.let(::scrubRequest)
        event.extras?.let { extras -> event.extras = LinkedHashMap(Sanitizer.scrubMap(extras)) }
        event.tags?.let { tags ->
            event.tags = tags.entries.associate { (key, value) ->
                key to redactText(value).orEmpty()
            }.toMutableMap()
        }
        event.message?.let(::scrubMessage)
        event.transaction = redactText(event.transaction)
        event.exceptions?.forEach(::scrubException)
        event.breadcrumbs?.forEach(::scrubBreadcrumb)
        event.user?.let(::scrubUser)
        return event
    }

    /** Applies the breadcrumb rules; long values are truncated, secrets dropped. */
    fun scrubBreadcrumb(breadcrumb: Breadcrumb): Breadcrumb {
        breadcrumb.message = redactText(breadcrumb.message)
        breadcrumb.data?.let { data ->
            val cleaned = Sanitizer.scrubMap(data)
            data.keys.toList().forEach(breadcrumb::removeData)
            cleaned.forEach(breadcrumb::setData)
        }
        return breadcrumb
    }

    /** Removes sensitive keys from a reporter attribute map and sanitizes values. */
    fun scrubAttributes(attributes: Map<String, Any>): Map<String, Any> {
        if (attributes.isEmpty()) return emptyMap()
        val scrubbed = LinkedHashMap<String, Any>(attributes.size)
        attributes.forEach { (key, value) ->
            if (!Sanitizer.isSensitiveKey(key)) scrubbed[key] = Sanitizer.scrubValue(value)
        }
        return scrubbed
    }

    /** Redacts URLs, bearer/basic credentials, and emails, then truncates. */
    fun redactText(value: String?): String? {
        if (value == null) return null
        val redacted = value
            .replace(URL_PATTERN, REDACTED_URL)
            .replace(BEARER_PATTERN, REDACTED_BEARER)
            .replace(BASIC_PATTERN, REDACTED_BASIC)
            .replace(EMAIL_PATTERN, REDACTED_EMAIL)
        return if (redacted.length > MAX_STRING_LENGTH) {
            redacted.take(MAX_STRING_LENGTH) + TRUNCATION_SUFFIX
        } else {
            redacted
        }
    }

    fun isSensitiveKey(key: String): Boolean = Sanitizer.isSensitiveKey(key)

    private fun scrubRequest(request: Request) {
        // The URL carries the server host and query parameters, the body carries
        // article text and credentials: none of them may leave the device.
        request.url = null
        request.queryString = null
        request.fragment = null
        request.data = null
        request.cookies = null
        request.envs = null
        request.bodySize = null
        request.headers = request.headers
            ?.filterKeys { header -> !Sanitizer.isSensitiveKey(header) }
            ?.toMutableMap()
    }

    private fun scrubMessage(message: Message) {
        message.formatted = redactText(message.formatted)
        message.message = redactText(message.message)
        message.params = null
    }

    private fun scrubException(exception: SentryException) {
        exception.value = redactText(exception.value)
    }

    private fun scrubUser(user: User) {
        // Errors are joined by area and release only; no account identifiers.
        user.email = null
        user.id = null
        user.ipAddress = null
        user.data = null
        user.geo = null
    }

    /** Key and value sanitization shared by events, breadcrumbs, and attributes. */
    private object Sanitizer {
        fun isSensitiveKey(key: String): Boolean {
            val normalized = key.lowercase().filter(Char::isLetterOrDigit)
            return normalized in SENSITIVE_KEYS || SENSITIVE_KEY_FRAGMENTS.any(normalized::contains)
        }

        fun scrubMap(values: Map<*, *>): Map<String, Any> {
            val scrubbed = LinkedHashMap<String, Any>()
            values.entries.take(MAX_COLLECTION_SIZE).forEach { (key, value) ->
                val name = key?.toString() ?: return@forEach
                if (!isSensitiveKey(name)) scrubbed[name] = scrubValue(value)
            }
            return scrubbed
        }

        fun scrubValue(value: Any?): Any = when (value) {
            null -> ""
            is String -> SentryScrubber.redactText(value).orEmpty()
            is Number, is Boolean -> value
            is Map<*, *> -> scrubMap(value)
            is Iterable<*> -> value.take(MAX_COLLECTION_SIZE).map(::scrubValue)
            else -> "<" + value.javaClass.simpleName + ">"
        }
    }
}

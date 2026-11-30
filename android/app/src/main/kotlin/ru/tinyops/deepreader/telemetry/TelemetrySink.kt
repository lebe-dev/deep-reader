package ru.tinyops.deepreader.telemetry

import io.sentry.Breadcrumb
import io.sentry.Sentry
import io.sentry.SentryEvent
import io.sentry.SentryLevel
import io.sentry.protocol.Message

/** Destination for redacted telemetry. Implementations must not add user data. */
interface TelemetrySink {
    fun captureException(error: Throwable, area: TelemetryArea, attributes: Map<String, Any>)

    fun captureMessage(message: String, area: TelemetryArea, attributes: Map<String, Any>)

    fun addBreadcrumb(category: String, message: String, data: Map<String, Any>)
}

/** Sink that drops every call; pairs with a disabled reporter in tests and previews. */
object NoOpTelemetrySink : TelemetrySink {
    override fun captureException(error: Throwable, area: TelemetryArea, attributes: Map<String, Any>) = Unit

    override fun captureMessage(message: String, area: TelemetryArea, attributes: Map<String, Any>) = Unit

    override fun addBreadcrumb(category: String, message: String, data: Map<String, Any>) = Unit
}

/** Forwards to the Sentry SDK; scrubbing happens in the SDK's beforeSend hook. */
internal object SentrySdkSink : TelemetrySink {
    private const val TAG_AREA = "area"

    override fun captureException(error: Throwable, area: TelemetryArea, attributes: Map<String, Any>) {
        val event = SentryEvent(error).apply { level = SentryLevel.ERROR }
        attachContext(event, area, attributes)
        Sentry.captureEvent(event)
    }

    override fun captureMessage(message: String, area: TelemetryArea, attributes: Map<String, Any>) {
        val event = SentryEvent().apply {
            this.message = Message().apply { formatted = message }
            level = SentryLevel.WARNING
        }
        attachContext(event, area, attributes)
        Sentry.captureEvent(event)
    }

    override fun addBreadcrumb(category: String, message: String, data: Map<String, Any>) {
        val breadcrumb = Breadcrumb().apply {
            this.category = category
            this.message = message
            level = SentryLevel.INFO
            type = "default"
        }
        data.forEach(breadcrumb::setData)
        Sentry.addBreadcrumb(breadcrumb)
    }

    private fun attachContext(event: SentryEvent, area: TelemetryArea, attributes: Map<String, Any>) {
        event.setTag(TAG_AREA, area.tag)
        attributes.forEach { (key, value) -> event.setExtra(key, value) }
    }
}

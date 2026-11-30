package ru.tinyops.deepreader.telemetry

import ru.tinyops.deepreader.data.log.AppLog

/**
 * Records one failure in the application log and in crash telemetry.
 *
 * The message is rebuilt from the exception type and the failing operation,
 * because a provider response, a parser, or an extractor may quote article
 * text or a URL in its message. [operation] stays stable enough to group
 * reports in Sentry, and [attributes] must carry shape only.
 */
@Suppress("TooGenericExceptionCaught")
internal fun SentryReporter.reportFailure(
    tag: String,
    area: TelemetryArea,
    operation: String,
    error: Throwable,
    attributes: Map<String, Any> = emptyMap()
) {
    val safeError = sanitizedError(error, operation)
    val suffix = attributes.entries.joinToString(", ") { (key, value) -> "$key=$value" }
    val message = if (suffix.isEmpty()) {
        "$operation failed (${error.javaClass.simpleName})"
    } else {
        "$operation failed (${error.javaClass.simpleName}); $suffix"
    }
    AppLog.error(tag, message, safeError)
    val details = attributes + mapOf(
        KEY_OPERATION to operation,
        KEY_EXCEPTION_CLASS to error.javaClass.simpleName
    )
    try {
        capture(area.tag, safeError, details)
    } catch (captureError: Exception) {
        AppLog.error(
            tag,
            "Error report could not be sent (${captureError.javaClass.simpleName})",
            sanitizedError(captureError, OPERATION_REPORT)
        )
    } catch (captureError: LinkageError) {
        AppLog.error(
            tag,
            "Error report could not be sent (${captureError.javaClass.simpleName})",
            sanitizedError(captureError, OPERATION_REPORT)
        )
    }
}

/**
 * Rebuilds [error] from its type, the failing operation, and the original
 * stack frames, so no message leaves the device.
 */
internal fun sanitizedError(error: Throwable, operation: String): Throwable =
    IllegalStateException("${error.javaClass.simpleName} at $operation").apply {
        stackTrace = error.stackTrace
    }

private const val KEY_OPERATION = "operation"
private const val KEY_EXCEPTION_CLASS = "exception_class"
private const val OPERATION_REPORT = "error_report"

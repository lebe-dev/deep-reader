package ru.tinyops.deepreader.telemetry

/**
 * User consent for sending crash reports.
 *
 * A build without a DSN cannot report at all, so [isAvailable] hides the
 * settings switch in that case.
 */
interface TelemetryConsent {
    val isAvailable: Boolean

    /** Applies the stored preference, usually during application startup. */
    suspend fun start()

    /** Persists the new choice and applies it to the running SDK. */
    suspend fun setEnabled(enabled: Boolean)
}

package ru.tinyops.deepreader.telemetry

import ru.tinyops.deepreader.BuildConfig

/**
 * Build-time Sentry configuration.
 *
 * A blank [dsn] disables reporting completely: the SDK is never initialised and
 * every reporter call becomes a no-op.
 */
data class TelemetryConfig(
    val dsn: String,
    val environment: String,
    val release: String
) {
    val isEnabled: Boolean get() = dsn.isNotBlank()

    companion object {
        /** Prefixes the release so Android and browser events stay distinguishable. */
        const val RELEASE_PREFIX = "deep-reader-android@"

        /**
         * Runtime DSN fallback from the server config is off by default, keeping
         * the browser and Android Sentry projects separate unless a build opts in.
         */
        const val RUNTIME_DSN_FALLBACK_ENABLED = false

        fun fromBuildConfig(): TelemetryConfig = TelemetryConfig(
            dsn = BuildConfig.SENTRY_ANDROID_DSN,
            environment = BuildConfig.SENTRY_ENVIRONMENT,
            release = releaseFor(BuildConfig.VERSION_NAME)
        )

        /** Configuration with reporting disabled. */
        fun disabled(): TelemetryConfig = TelemetryConfig(dsn = "", environment = "", release = "")

        fun releaseFor(versionName: String): String = RELEASE_PREFIX + versionName

        /** Resolves the effective DSN from build-time and optional runtime values. */
        fun resolveDsn(
            buildTimeDsn: String,
            runtimeDsn: String?,
            allowRuntimeFallback: Boolean = RUNTIME_DSN_FALLBACK_ENABLED
        ): String = buildTimeDsn.ifBlank {
            runtimeDsn.orEmpty().takeIf { allowRuntimeFallback }.orEmpty()
        }
    }
}

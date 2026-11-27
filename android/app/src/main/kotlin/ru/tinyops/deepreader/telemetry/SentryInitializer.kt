package ru.tinyops.deepreader.telemetry

import android.content.Context
import io.sentry.SentryOptions
import io.sentry.android.core.SentryAndroid
import io.sentry.android.core.SentryAndroidOptions

/**
 * Installs the Sentry SDK from the build-time configuration.
 *
 * A blank DSN leaves the SDK uninitialised and returns `false`, so the app runs
 * without any telemetry and without background threads or network clients.
 */
object SentryInitializer {
    fun install(context: Context, config: TelemetryConfig = TelemetryConfig.fromBuildConfig()): Boolean {
        if (!config.isEnabled) return false
        return runCatching {
            SentryAndroid.init(context) { options -> options.applyConfig(config) }
        }.isSuccess
    }

    private fun SentryAndroidOptions.applyConfig(config: TelemetryConfig) {
        dsn = config.dsn
        environment = config.environment.ifBlank { null }
        release = config.release
        tracesSampleRate = 0.0
        isSendDefaultPii = false
        isEnableAutoSessionTracking = false
        isEnableActivityLifecycleBreadcrumbs = true
        isEnableAppLifecycleBreadcrumbs = true
        isEnableSystemEventBreadcrumbs = true
        isEnableNetworkEventBreadcrumbs = true
        isAnrEnabled = true
        beforeSend = SentryOptions.BeforeSendCallback { event, _ -> SentryScrubber.scrub(event) }
        beforeBreadcrumb = SentryOptions.BeforeBreadcrumbCallback { breadcrumb, _ ->
            SentryScrubber.scrubBreadcrumb(breadcrumb)
        }
    }
}

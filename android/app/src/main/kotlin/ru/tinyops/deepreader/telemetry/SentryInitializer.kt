package ru.tinyops.deepreader.telemetry

import android.content.Context
import io.sentry.Sentry
import io.sentry.SentryOptions
import io.sentry.android.core.SentryAndroid
import io.sentry.android.core.SentryAndroidOptions
import ru.tinyops.deepreader.data.log.AppLog

/**
 * Installs the Sentry SDK from the build-time configuration.
 *
 * A blank DSN leaves the SDK uninitialised, and so does a user who has not
 * opted in, so the app runs without telemetry threads or network clients until
 * consent exists. [setEnabled] applies a consent change without a restart.
 */
object SentryInitializer {
    private const val TAG = "Sentry"

    @Volatile
    private var installed = false

    /** Installs the SDK when a DSN was baked in and the user opted in. */
    @Suppress("TooGenericExceptionCaught")
    fun install(
        context: Context,
        enabled: Boolean,
        config: TelemetryConfig = TelemetryConfig.fromBuildConfig()
    ): Boolean {
        if (!config.isEnabled || !enabled) return false
        if (installed) return true
        return try {
            SentryAndroid.init(context) { options -> options.applyConfig(config) }
            installed = true
            AppLog.info(TAG, "Error reporting started (${config.release}, ${environmentOf(config)})")
            true
        } catch (error: Exception) {
            AppLog.error(TAG, "Error reporting could not start", error)
            false
        } catch (error: LinkageError) {
            AppLog.error(TAG, "Error reporting could not start", error)
            false
        }
    }

    /** Starts or stops reporting after the user flipped the consent switch. */
    fun setEnabled(
        context: Context,
        enabled: Boolean,
        config: TelemetryConfig = TelemetryConfig.fromBuildConfig()
    ): Boolean {
        if (!config.isEnabled) return false
        if (!enabled) {
            disable()
            return false
        }
        return install(context, enabled = true, config = config)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun disable() {
        if (!installed) return
        try {
            Sentry.close()
            AppLog.info(TAG, "Error reporting stopped")
        } catch (error: Exception) {
            AppLog.error(TAG, "Error reporting could not stop cleanly", error)
        } catch (error: LinkageError) {
            AppLog.error(TAG, "Error reporting could not stop cleanly", error)
        }
        installed = false
    }

    private fun SentryAndroidOptions.applyConfig(config: TelemetryConfig) {
        dsn = config.dsn
        environment = config.environment.ifBlank { null }
        release = config.release
        tracesSampleRate = 0.0
        isSendDefaultPii = false
        isEnableAutoSessionTracking = false
        isEnableUncaughtExceptionHandler = true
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

    private fun environmentOf(config: TelemetryConfig): String = config.environment.ifBlank { DEFAULT_ENVIRONMENT }

    private const val DEFAULT_ENVIRONMENT = "production"
}

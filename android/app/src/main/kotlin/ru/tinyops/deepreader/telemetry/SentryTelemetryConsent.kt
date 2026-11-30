package ru.tinyops.deepreader.telemetry

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.tinyops.deepreader.data.log.AppLog
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore

/** Keeps the SDK state in step with the stored consent preference. */
@Suppress("TooGenericExceptionCaught")
@Singleton
class SentryTelemetryConsent @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val devicePrefsStore: DevicePrefsStore,
    private val config: TelemetryConfig
) : TelemetryConsent {
    /** Serializes startup with a switch flipped while the preference is still loading. */
    private val mutex = Mutex()

    override val isAvailable: Boolean get() = config.isEnabled

    override suspend fun start() {
        mutex.withLock {
            SentryInitializer.install(context, enabled = storedConsent(), config = config)
        }
    }

    override suspend fun setEnabled(enabled: Boolean) {
        mutex.withLock {
            try {
                devicePrefsStore.setSendErrorReports(enabled)
            } catch (error: Exception) {
                AppLog.error(TAG, "Error-report consent could not be saved", error)
            }
            SentryInitializer.setEnabled(context, enabled, config)
        }
    }

    /** Reads the stored opt-in; a broken preferences file means no consent. */
    private suspend fun storedConsent(): Boolean = try {
        devicePrefsStore.current().sendErrorReports
    } catch (error: Exception) {
        AppLog.error(TAG, "Error-report consent could not be read", error)
        false
    }

    private companion object {
        const val TAG = "Sentry"
    }
}

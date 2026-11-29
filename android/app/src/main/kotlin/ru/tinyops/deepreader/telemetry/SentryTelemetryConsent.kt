package ru.tinyops.deepreader.telemetry

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore

/** Keeps the SDK state in step with the stored consent preference. */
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
            SentryInitializer.install(context, enabled = devicePrefsStore.current().sendErrorReports, config = config)
        }
    }

    override suspend fun setEnabled(enabled: Boolean) {
        mutex.withLock {
            devicePrefsStore.setSendErrorReports(enabled)
            SentryInitializer.setEnabled(context, enabled, config)
        }
    }
}

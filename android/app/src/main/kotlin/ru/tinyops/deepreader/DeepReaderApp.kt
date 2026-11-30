package ru.tinyops.deepreader

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.data.log.AppLog
import ru.tinyops.deepreader.data.repo.TranscriptionRepository
import ru.tinyops.deepreader.data.sync.SyncTriggers
import ru.tinyops.deepreader.di.ApplicationScope
import ru.tinyops.deepreader.telemetry.TelemetryConsent

@HiltAndroidApp
class DeepReaderApp : Application(), SingletonImageLoader.Factory, Configuration.Provider {
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var syncTriggers: SyncTriggers

    @Inject
    lateinit var imageLoader: ImageLoader

    @Inject
    lateinit var transcriptionRepository: TranscriptionRepository

    @Inject
    lateinit var telemetryConsent: TelemetryConsent

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    @Suppress("TooGenericExceptionCaught")
    override fun onCreate() {
        super.onCreate()
        AppLog.initialize(this)
        AppLog.info(TAG, "Application started, version ${BuildConfig.VERSION_NAME}")
        applicationScope.launch(Dispatchers.IO) { telemetryConsent.start() }
        syncTriggers.start(ProcessLifecycleOwner.get())
        applicationScope.launch(Dispatchers.IO) {
            try {
                transcriptionRepository.cleanupOrphanedCacheDirs()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                AppLog.warn(TAG, "Transcription cache cleanup failed", error)
            }
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = imageLoader

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    private companion object {
        const val TAG = "App"
    }
}

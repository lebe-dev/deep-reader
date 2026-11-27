package ru.tinyops.deepreader

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import ru.tinyops.deepreader.data.sync.SyncTriggers
import ru.tinyops.deepreader.telemetry.SentryInitializer

@HiltAndroidApp
class DeepReaderApp : Application(), Configuration.Provider {
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var syncTriggers: SyncTriggers

    override fun onCreate() {
        super.onCreate()
        SentryInitializer.install(this)
        syncTriggers.start(ProcessLifecycleOwner.get())
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
}

package ru.tinyops.deepreader.data.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore

/** Schedules and cancels the background sync jobs. */
interface SyncWorkScheduler {
    /** Queues an immediate outbox drain, appending to a drain already running. */
    fun scheduleOutboxDrain()

    /** Schedules the periodic delta sync using the stored interval. */
    suspend fun schedulePeriodicSync()

    /** Stops background syncing, used on sign out. */
    fun cancelPeriodicSync()
}

/** WorkManager backed [SyncWorkScheduler]. */
@Singleton
class WorkManagerSyncScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val devicePrefsStore: DevicePrefsStore
) : SyncWorkScheduler {
    private val workManager: WorkManager get() = WorkManager.getInstance(context)

    override fun scheduleOutboxDrain() {
        workManager.enqueueUniqueWork(
            OUTBOX_DRAIN_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<OutboxDrainWorker>()
                .setConstraints(networkConstraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
                .build()
        )
    }

    override suspend fun schedulePeriodicSync() {
        val minutes = devicePrefsStore.current().backgroundSyncIntervalMinutes
            .coerceAtLeast(MIN_INTERVAL_MINUTES)
        workManager.enqueueUniquePeriodicWork(
            PERIODIC_SYNC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<PeriodicSyncWorker>(minutes.toLong(), TimeUnit.MINUTES)
                .setConstraints(networkConstraints())
                .build()
        )
    }

    override fun cancelPeriodicSync() {
        workManager.cancelUniqueWork(PERIODIC_SYNC_WORK_NAME)
    }

    private fun networkConstraints(): Constraints =
        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    companion object {
        const val OUTBOX_DRAIN_WORK_NAME = "deep_reader_outbox_drain"
        const val PERIODIC_SYNC_WORK_NAME = "deep_reader_periodic_sync"

        /** WorkManager refuses periodic intervals below this. */
        private const val MIN_INTERVAL_MINUTES = 15
        private const val INITIAL_BACKOFF_SECONDS = 30L
    }
}

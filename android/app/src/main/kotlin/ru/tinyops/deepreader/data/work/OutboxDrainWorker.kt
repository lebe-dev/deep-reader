package ru.tinyops.deepreader.data.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.data.sync.SyncResult

/**
 * Drains the outbox as soon as the network is available.
 *
 * A retryable failure asks WorkManager for an exponential backoff so a flaky
 * server is not hammered; a lost session succeeds so the job does not loop
 * while the user is signed out.
 */
@HiltWorker
class OutboxDrainWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val syncEngine: SyncEngine
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): ListenableWorker.Result = syncEngine.sync().toWorkerResult()
}

/** Maps a sync outcome to the WorkManager result it deserves. */
internal fun SyncResult.toWorkerResult(): ListenableWorker.Result =
    if (isRetryable) ListenableWorker.Result.retry() else ListenableWorker.Result.success()

package ru.tinyops.deepreader.data.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlin.coroutines.cancellation.CancellationException
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.data.sync.SyncResult
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryArea
import ru.tinyops.deepreader.telemetry.reportFailure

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
    private val syncEngine: SyncEngine,
    private val telemetry: SentryReporter
) : CoroutineWorker(appContext, params) {
    @Suppress("TooGenericExceptionCaught")
    override suspend fun doWork(): ListenableWorker.Result = try {
        syncEngine.sync().toWorkerResult()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        // WorkManager swallows a thrown worker exception, so report it before retrying.
        telemetry.reportFailure(TAG, TelemetryArea.SYNC, OPERATION, error)
        ListenableWorker.Result.retry()
    }

    private companion object {
        const val TAG = "Sync"
        const val OPERATION = "outbox_drain"
    }
}

/** Maps a sync outcome to the WorkManager result it deserves. */
internal fun SyncResult.toWorkerResult(): ListenableWorker.Result =
    if (isRetryable) ListenableWorker.Result.retry() else ListenableWorker.Result.success()

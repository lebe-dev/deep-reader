package ru.tinyops.deepreader.data.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlin.coroutines.cancellation.CancellationException
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryArea
import ru.tinyops.deepreader.telemetry.reportFailure

/**
 * Refreshes the library and caches stale article bodies in the background, so
 * an article opened while offline is already stored.
 */
@HiltWorker
class PeriodicSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val syncEngine: SyncEngine,
    private val database: DeepReaderDatabase,
    private val localPipeline: LocalPipelineScheduler,
    private val telemetry: SentryReporter
) : CoroutineWorker(appContext, params) {
    @Suppress("TooGenericExceptionCaught")
    override suspend fun doWork(): ListenableWorker.Result = try {
        if (database.articleMetaDao().hasLocalPipelineWork()) localPipeline.schedulePipeline()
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
        const val OPERATION = "periodic_sync"
    }
}

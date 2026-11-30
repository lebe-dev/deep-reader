package ru.tinyops.deepreader.data.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.sync.SyncEngine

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
    private val localPipeline: LocalPipelineScheduler
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): ListenableWorker.Result {
        if (database.articleMetaDao().hasLocalPipelineWork()) localPipeline.schedulePipeline()
        return syncEngine.sync().toWorkerResult()
    }
}

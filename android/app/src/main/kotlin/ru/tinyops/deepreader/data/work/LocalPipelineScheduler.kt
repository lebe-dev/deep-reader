package ru.tinyops.deepreader.data.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Schedules and cancels the on-device ingestion and translation jobs.
 *
 * Both jobs are unique one-time work: a request that arrives while a run is
 * queued or active is coalesced into it, so repeated triggers never stack up.
 */
interface LocalPipelineScheduler {
    /** Queues the article pipeline, keeping an already queued or running run. */
    fun schedulePipeline()

    /** Queues the manual translation queue, keeping an already queued or running run. */
    fun scheduleTranslation()

    /** Stops both jobs, used when the library moves to a server. */
    fun cancelAllLocalWork()

    /** Whether an article pipeline run is active, for the library status line. */
    val isPipelineRunning: Flow<Boolean>
}

/** WorkManager backed [LocalPipelineScheduler]. */
@Singleton
class WorkManagerLocalPipelineScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context
) : LocalPipelineScheduler {
    private val workManager: WorkManager get() = WorkManager.getInstance(context)

    override fun schedulePipeline() {
        workManager.enqueueUniqueWork(
            PIPELINE_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<LocalPipelineWorker>()
                .setConstraints(networkConstraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
                .build()
        )
    }

    override fun scheduleTranslation() {
        workManager.enqueueUniqueWork(
            TRANSLATION_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<LocalTranslationWorker>()
                .setConstraints(networkConstraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
                .build()
        )
    }

    override fun cancelAllLocalWork() {
        workManager.cancelUniqueWork(PIPELINE_WORK_NAME)
        workManager.cancelUniqueWork(TRANSLATION_WORK_NAME)
    }

    override val isPipelineRunning: Flow<Boolean> =
        workManager.getWorkInfosForUniqueWorkFlow(PIPELINE_WORK_NAME)
            .map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }

    private fun networkConstraints(): Constraints =
        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    companion object {
        const val PIPELINE_WORK_NAME = "deep_reader_local_pipeline"
        const val TRANSLATION_WORK_NAME = "deep_reader_local_translation"

        private const val INITIAL_BACKOFF_SECONDS = 30L
    }
}

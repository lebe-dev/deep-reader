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
 * Both jobs are unique one-time work, so repeated triggers never stack up. A
 * pipeline request that arrives while a run is active is coalesced into it, and
 * work still pending when that run ends is queued as a continuation. Translation
 * requests append behind a running drain, so a late save is never swallowed.
 */
interface LocalPipelineScheduler {
    /** Queues the article pipeline, keeping an already queued or running run. */
    fun schedulePipeline()

    /**
     * Queues the article pipeline behind the run that is draining the queue now.
     *
     * A worker cannot queue itself with [schedulePipeline] because the running
     * unique work makes that call a no-op, which would strand articles added
     * while the run was in flight.
     */
    fun schedulePipelineContinuation()

    /** Queues the manual translation queue, appending behind a running drain. */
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
            pipelineRequest()
        )
    }

    override fun schedulePipelineContinuation() {
        workManager.enqueueUniqueWork(
            PIPELINE_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            pipelineRequest()
        )
    }

    override fun scheduleTranslation() {
        workManager.enqueueUniqueWork(
            TRANSLATION_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<LocalTranslationWorker>()
                .setConstraints(networkConstraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
                .build()
        )
    }

    private fun pipelineRequest() = OneTimeWorkRequestBuilder<LocalPipelineWorker>()
        .setConstraints(networkConstraints())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
        .build()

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

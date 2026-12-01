package ru.tinyops.deepreader.data.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalPipelineSchedulerTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
    }

    @Test
    fun repeatedTriggersKeepTheQueuedRunAndContinuationsAppendBehindIt() {
        val scheduler = WorkManagerLocalPipelineScheduler(context)

        scheduler.schedulePipeline()
        scheduler.schedulePipeline()
        assertEquals(1, pipelineChain().size)

        scheduler.schedulePipelineContinuation()
        assertEquals(2, pipelineChain().size)
        assertEquals(setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED), pipelineChain().map { it.state }.toSet())
    }

    private fun pipelineChain(): List<WorkInfo> = WorkManager.getInstance(context)
        .getWorkInfosForUniqueWork(WorkManagerLocalPipelineScheduler.PIPELINE_WORK_NAME)
        .get()
}

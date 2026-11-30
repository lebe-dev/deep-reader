package ru.tinyops.deepreader.data.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.sync.FakeLocalPipelineScheduler
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.data.sync.SyncHarness
import ru.tinyops.deepreader.data.sync.configJson
import ru.tinyops.deepreader.telemetry.NoOpTelemetrySink
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryConfig

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncWorkersTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness

    @Before
    fun setUp() {
        harness = SyncHarness(File(tempFolder.root, "workers"))
    }

    @After
    fun tearDown() {
        harness.close()
    }

    @Test
    fun outboxDrainSucceedsOnADrainedOutbox() = runBlocking {
        harness.enqueue(configJson())

        assertEquals(ListenableWorker.Result.success(), drainWorker().doWork())
    }

    @Test
    fun outboxDrainRetriesOnAServerError() = runBlocking {
        insertQueuedArticle()
        harness.enqueue("""{"error":"boom"}""", code = 500)

        assertEquals(ListenableWorker.Result.retry(), drainWorker().doWork())
        assertEquals(1, harness.database.outboxDao().count())
    }

    @Test
    fun outboxDrainRetriesWhenOffline() = runBlocking {
        insertQueuedArticle()
        harness.enqueueDisconnect()

        assertEquals(ListenableWorker.Result.retry(), drainWorker().doWork())
        assertEquals(1, harness.database.outboxDao().count())
    }

    @Test
    fun outboxDrainSucceedsOnAnExpiredSessionAndKeepsTheWrites() = runBlocking {
        insertQueuedArticle()
        harness.enqueue("""{"error":"unauthorized"}""", code = 401)

        assertEquals(ListenableWorker.Result.success(), drainWorker().doWork())
        assertNull(harness.authStore.snapshot().authToken)
        assertEquals(1, harness.database.outboxDao().count())
    }

    @Test
    fun periodicSyncSucceedsOnADelta() = runBlocking {
        harness.enqueue(configJson())

        assertEquals(ListenableWorker.Result.success(), periodicWorker().doWork())
    }

    @Test
    fun periodicSyncRetriesOnAServerError() = runBlocking {
        harness.enqueue("""{"error":"boom"}""", code = 500)

        assertEquals(ListenableWorker.Result.retry(), periodicWorker().doWork())
    }

    private suspend fun insertQueuedArticle() {
        harness.database.outboxDao().insert(
            OutboxEntity(
                kind = OutboxKind.ADD_ARTICLE,
                payloadJson = OutboxPayloads.encode(OutboxPayload.AddArticle("https://example.com")),
                createdAt = "c"
            )
        )
    }

    private fun drainWorker(): OutboxDrainWorker =
        TestListenableWorkerBuilder<OutboxDrainWorker>(ApplicationProvider.getApplicationContext())
            .setWorkerFactory(WorkerFactoryDouble(harness.engine, harness.database))
            .build()

    private fun periodicWorker(): PeriodicSyncWorker =
        TestListenableWorkerBuilder<PeriodicSyncWorker>(ApplicationProvider.getApplicationContext())
            .setWorkerFactory(WorkerFactoryDouble(harness.engine, harness.database))
            .build()
}

/** Builds the Hilt workers with the test engine. */
private class WorkerFactoryDouble(
    private val engine: SyncEngine,
    private val database: DeepReaderDatabase
) : WorkerFactory() {
    private val telemetry = SentryReporter(TelemetryConfig.disabled(), NoOpTelemetrySink)

    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters
    ): ListenableWorker? = when (workerClassName) {
        OutboxDrainWorker::class.java.name ->
            OutboxDrainWorker(appContext, workerParameters, engine, telemetry)
        PeriodicSyncWorker::class.java.name -> PeriodicSyncWorker(
            appContext,
            workerParameters,
            engine,
            database,
            FakeLocalPipelineScheduler(),
            telemetry
        )
        else -> null
    }
}

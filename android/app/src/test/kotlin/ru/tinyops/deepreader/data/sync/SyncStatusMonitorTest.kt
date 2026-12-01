package ru.tinyops.deepreader.data.sync

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncStatusMonitorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness
    private lateinit var network: FakeNetworkMonitor
    private lateinit var scope: CoroutineScope
    private lateinit var devicePrefs: DevicePrefsStore
    private lateinit var scheduler: FakeSyncWorkScheduler
    private lateinit var localScheduler: FakeLocalPipelineScheduler

    @Before
    fun setUp() {
        harness = SyncHarness(File(tempFolder.root, "status"))
        network = FakeNetworkMonitor(online = true)
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        devicePrefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device.preferences_pb"))
        )
        scheduler = FakeSyncWorkScheduler()
        localScheduler = FakeLocalPipelineScheduler()
    }

    @After
    fun tearDown() {
        scope.cancel()
        harness.close()
    }

    @Test
    fun reportsOfflineWithoutValidatedInternet() = runBlocking {
        network.isOnline.value = false
        val monitor = monitor()

        awaitStatus(monitor) { it == SyncStatus.Offline }
    }

    @Test
    fun reportsPendingWhileWritesAreQueued() = runBlocking {
        val monitor = monitor()

        insertQueuedArticle()
        awaitStatus(monitor) { it == SyncStatus.Pending(1) }

        harness.database.outboxDao().deleteByIds(harness.database.outboxDao().getAll().map { it.id })
        awaitStatus(monitor) { it == SyncStatus.Synced }
    }

    @Test
    fun reportsSyncingWhileARunIsInFlight() = runBlocking {
        harness.server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(configJson())
                .setHeadersDelay(1, TimeUnit.SECONDS)
        )
        val monitor = monitor()

        val run = CoroutineScope(Dispatchers.Default).launch { harness.engine.sync() }
        awaitStatus(monitor) { it == SyncStatus.Syncing }
        withTimeout(TIMEOUT_MILLIS) { run.join() }
        awaitStatus(monitor) { it == SyncStatus.Synced }
    }

    @Test
    fun reconnectStartsASync() = runBlocking {
        network.isOnline.value = false
        val triggers = SyncTriggers(
            harness.engine,
            network,
            devicePrefs,
            harness.authStore,
            scheduler,
            harness.reporter,
            harness.database,
            localScheduler,
            scope
        )
        val owner = FakeLifecycleOwner()
        triggers.start(owner)
        harness.enqueue(configJson())

        network.isOnline.value = true

        withTimeout(TIMEOUT_MILLIS) {
            while (harness.server.requestCount == 0) delay(POLL_MILLIS)
        }
        assertTrue(harness.server.requestCount > 0)
    }

    @Test
    fun foregroundResumeStartsASync() = runBlocking {
        val triggers = SyncTriggers(
            harness.engine,
            network,
            devicePrefs,
            harness.authStore,
            scheduler,
            harness.reporter,
            harness.database,
            localScheduler,
            scope
        )
        val owner = FakeLifecycleOwner()
        triggers.start(owner)
        harness.enqueue(configJson())

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)

        withTimeout(TIMEOUT_MILLIS) {
            while (harness.server.requestCount == 0) delay(POLL_MILLIS)
        }
        assertEquals("/api/config", harness.takeRequest().requestUrl?.encodedPath)
    }

    @Test
    fun anIntervalChangeReschedulesThePeriodicJob() = runBlocking {
        val triggers = SyncTriggers(
            harness.engine,
            network,
            devicePrefs,
            harness.authStore,
            scheduler,
            harness.reporter,
            harness.database,
            localScheduler,
            scope
        )
        triggers.start(FakeLifecycleOwner())
        awaitPeriodicRequests(scheduler)

        val periodicBefore = scheduler.periodicRequests
        devicePrefs.setBackgroundSyncIntervalMinutes(60)

        withTimeout(TIMEOUT_MILLIS) {
            while (scheduler.periodicRequests == periodicBefore) delay(POLL_MILLIS)
        }
        assertTrue(scheduler.periodicRequests > periodicBefore)
    }

    private suspend fun awaitPeriodicRequests(scheduler: FakeSyncWorkScheduler) {
        withTimeout(TIMEOUT_MILLIS) {
            while (scheduler.periodicRequests == 0) delay(POLL_MILLIS)
        }
    }

    private fun monitor(): SyncStatusMonitor = SyncStatusMonitor(
        networkMonitor = network,
        syncEngine = harness.engine,
        outboxDao = harness.database.outboxDao(),
        scope = scope
    )

    private suspend fun awaitStatus(monitor: SyncStatusMonitor, predicate: (SyncStatus) -> Boolean) {
        withTimeout(TIMEOUT_MILLIS) {
            while (!predicate(monitor.status.value)) delay(POLL_MILLIS)
        }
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

    private companion object {
        // A sync round trip crosses real OkHttp threads, so a loaded machine can
        // take seconds where the mocked exchange takes milliseconds.
        const val TIMEOUT_MILLIS = 30_000L
        const val POLL_MILLIS = 20L
    }
}

private class FakeLifecycleOwner : LifecycleOwner {
    val registry = LifecycleRegistry(this)

    override val lifecycle: Lifecycle get() = registry
}

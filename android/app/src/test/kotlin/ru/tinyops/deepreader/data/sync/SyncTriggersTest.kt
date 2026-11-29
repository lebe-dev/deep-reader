package ru.tinyops.deepreader.data.sync

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.data.db.PendingTranslationEntity
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncTriggersTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness
    private lateinit var network: FakeNetworkMonitor
    private lateinit var scope: CoroutineScope
    private lateinit var devicePrefs: DevicePrefsStore
    private lateinit var syncScheduler: FakeSyncWorkScheduler
    private lateinit var localScheduler: FakeLocalPipelineScheduler

    @Before
    fun setUp() {
        harness = SyncHarness(File(tempFolder.root, "triggers"))
        network = FakeNetworkMonitor(online = true)
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        devicePrefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device.preferences_pb"), scope)
        )
        syncScheduler = FakeSyncWorkScheduler()
        localScheduler = FakeLocalPipelineScheduler()
    }

    @After
    fun tearDown() {
        scope.cancel()
        harness.close()
    }

    @Test
    fun localModeForegroundSchedulesThePipelineAndSkipsTheServer() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        harness.database.articleMetaDao().upsert(articleMetaEntity("a", status = ArticleStatus.QUEUED))
        val owner = TriggerOwner()
        triggers().start(owner)

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)

        await { localScheduler.pipelineRequests == 1 }
        assertEquals(0, localScheduler.translationRequests)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun localModeReconnectSchedulesPendingTranslations() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        harness.database.pendingTranslationDao().insert(
            PendingTranslationEntity(
                entryKey = "word:ru:apple",
                kind = "word",
                surface = "apple",
                lemma = "apple",
                context = "An apple.",
                createdAt = "2026-01-01T00:00:00Z"
            )
        )
        network.isOnline.value = false
        triggers().start(TriggerOwner())
        await { network.isOnline.subscriptionCount.value > 0 }

        network.isOnline.value = true

        await { localScheduler.translationRequests == 1 }
        assertEquals(0, localScheduler.pipelineRequests)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun serverModeForegroundSyncsAndLeavesLocalWorkAlone() = runBlocking {
        harness.database.articleMetaDao().upsert(articleMetaEntity("a", status = ArticleStatus.QUEUED))
        harness.enqueue(configJson())
        val owner = TriggerOwner()
        triggers().start(owner)

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)

        await { harness.server.requestCount > 0 }
        assertEquals("/api/config", harness.takeRequest().requestUrl?.encodedPath)
        assertEquals(0, localScheduler.pipelineRequests)
        assertEquals(0, localScheduler.translationRequests)
    }

    @Test
    fun quickForegroundResumeDoesNotScheduleDuplicateLocalWork() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        harness.database.articleMetaDao().upsert(articleMetaEntity("a", status = ArticleStatus.QUEUED))
        val owner = TriggerOwner()
        triggers().start(owner)

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        await { localScheduler.pipelineRequests == 1 }
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        delay(100)

        assertEquals(1, localScheduler.pipelineRequests)
    }

    @Test
    fun aModeSwitchToServerStartsASync() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        harness.enqueue(configJson())
        triggers().start(TriggerOwner())

        harness.authStore.setMode(AppMode.SERVER)

        await { harness.server.requestCount > 0 }
        assertEquals(0, localScheduler.pipelineRequests)
    }

    private fun triggers(): SyncTriggers = SyncTriggers(
        harness.engine,
        network,
        devicePrefs,
        harness.authStore,
        syncScheduler,
        harness.reporter,
        harness.database,
        localScheduler,
        scope
    )

    private suspend fun await(condition: () -> Boolean) {
        withTimeout(TIMEOUT_MILLIS) {
            while (!condition()) delay(POLL_MILLIS)
        }
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
        const val POLL_MILLIS = 20L
    }
}

private class TriggerOwner : LifecycleOwner {
    val registry = LifecycleRegistry(this)

    override val lifecycle: Lifecycle get() = registry
}

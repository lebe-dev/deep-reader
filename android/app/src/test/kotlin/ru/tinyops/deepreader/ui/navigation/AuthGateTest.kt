package ru.tinyops.deepreader.ui.navigation

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.data.auth.AuthRepository
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.sync.FakeNetworkMonitor
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.SyncHarness
import ru.tinyops.deepreader.data.sync.SyncResult
import ru.tinyops.deepreader.data.sync.anonymousConfigJson
import ru.tinyops.deepreader.data.sync.configJson

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuthGateTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness
    private lateinit var networkMonitor: FakeNetworkMonitor
    private lateinit var scope: CoroutineScope
    private lateinit var gate: AuthGate

    @Before
    fun setUp() {
        harness = SyncHarness(File(tempFolder.root, "gate"))
        val scheduler = FakeSyncWorkScheduler()
        val preferences = createDevicePreferencesDataStore(File(tempFolder.root, "gate.preferences_pb"))
        val repository = AuthRepository(
            api = harness.api,
            authStore = harness.authStore,
            database = harness.database,
            devicePrefsStore = DevicePrefsStore(preferences),
            syncWorkScheduler = scheduler
        )
        networkMonitor = FakeNetworkMonitor(online = false)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        gate = AuthGate(
            authStore = harness.authStore,
            authRepository = repository,
            syncEngine = harness.engine,
            networkMonitor = networkMonitor,
            scope = scope
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        harness.close()
    }

    @Test
    fun missingServerStartsAtConnect() = runBlocking {
        harness.authStore.clearAll()

        gate.refresh()

        assertEquals(AppMode.UNCONFIGURED, harness.authStore.snapshot().mode)
        assertEquals(AuthGateState.Ready(AuthDestination.CONNECT), gate.state.value)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun localModeWithoutASessionStartsAtTheLibrary() = runBlocking {
        harness.authStore.clearAll()
        harness.authStore.setMode(AppMode.LOCAL)

        gate.refresh()

        assertEquals(AuthGateState.Ready(AuthDestination.LIBRARY), gate.state.value)
    }

    @Test
    fun localModeNeverSyncsEvenWithAStoredSession() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        networkMonitor.isOnline.value = true

        gate.refresh()

        assertEquals(AuthGateState.Ready(AuthDestination.LIBRARY), gate.state.value)
        assertNull(harness.server.takeRequest(200, TimeUnit.MILLISECONDS))
    }

    @Test
    fun serverModeAfterLocalProbesTheServer() = runBlocking {
        harness.authStore.setMode(AppMode.LOCAL)
        harness.authStore.setMode(AppMode.SERVER)
        harness.authStore.clearSession()
        harness.enqueue(anonymousConfigJson(initialized = true))

        gate.refresh()

        assertEquals(AuthGateState.Ready(AuthDestination.LOGIN), gate.state.value)
    }

    @Test
    fun uninitializedServerStartsAtSetup() = runBlocking {
        harness.authStore.clearSession()
        harness.enqueue(anonymousConfigJson(initialized = false))

        gate.refresh()

        assertEquals(AuthGateState.Ready(AuthDestination.SETUP), gate.state.value)
    }

    @Test
    fun configuredServerStartsAtLogin() = runBlocking {
        harness.authStore.clearSession()
        harness.enqueue(anonymousConfigJson(initialized = true))

        gate.refresh()

        assertEquals(AuthGateState.Ready(AuthDestination.LOGIN), gate.state.value)
    }

    @Test
    fun signedInBootUsesTheLibraryWithoutNetwork() = runBlocking {
        harness.server.shutdown()

        gate.refresh()

        assertEquals(AuthGateState.Ready(AuthDestination.LIBRARY), gate.state.value)
    }

    @Test
    fun unreachableSignedOutServerFallsBackToLogin() = runBlocking {
        harness.authStore.clearSession()
        harness.server.shutdown()

        gate.refresh()

        assertEquals(AuthGateState.Ready(AuthDestination.LOGIN), gate.state.value)
    }

    @Test
    fun unauthorizedSyncRedirectsToLoginAndKeepsTheOutbox() = runBlocking {
        harness.database.outboxDao().insert(
            OutboxEntity(
                kind = OutboxKind.ADD_ARTICLE,
                payloadJson = OutboxPayloads.encode(OutboxPayload.AddArticle("https://example.com")),
                createdAt = "c"
            )
        )
        harness.enqueue("""{"error":"unauthorized"}""", code = 401)

        val result = harness.engine.sync()

        assertEquals(SyncResult.UNAUTHORIZED, result)
        assertNull(harness.authStore.snapshot().authToken)
        harness.enqueue(anonymousConfigJson(initialized = true))
        gate.refresh()
        assertEquals(AuthGateState.Ready(AuthDestination.LOGIN), gate.state.value)
        assertEquals(1, harness.database.outboxDao().count())
    }

    @Test
    fun signedInBootStartsABackgroundSync() = runBlocking {
        networkMonitor.isOnline.value = true
        harness.enqueue(configJson())

        gate.refresh()

        assertEquals(AuthGateState.Ready(AuthDestination.LIBRARY), gate.state.value)
        val request = harness.takeRequest()
        assertTrue(request.path.orEmpty().startsWith("/api/config"))
        // The direct run waits for the background run through the engine mutex.
        harness.enqueue(configJson())
        harness.engine.sync()
        Unit
    }
}

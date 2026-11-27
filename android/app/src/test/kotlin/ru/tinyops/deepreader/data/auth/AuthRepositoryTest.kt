package ru.tinyops.deepreader.data.auth

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.SyncHarness
import ru.tinyops.deepreader.data.sync.anonymousConfigJson
import ru.tinyops.deepreader.data.sync.articleMetaEntity

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuthRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness
    private lateinit var scheduler: FakeSyncWorkScheduler
    private lateinit var preferences: DataStore<Preferences>
    private lateinit var repository: AuthRepository

    @Before
    fun setUp() {
        harness = SyncHarness(File(tempFolder.root, "auth"))
        scheduler = FakeSyncWorkScheduler()
        preferences = createDevicePreferencesDataStore(File(tempFolder.root, "device.preferences_pb"))
        repository = AuthRepository(
            api = harness.api,
            authStore = harness.authStore,
            database = harness.database,
            devicePrefsStore = DevicePrefsStore(preferences),
            syncWorkScheduler = scheduler
        )
    }

    @After
    fun tearDown() {
        harness.close()
    }

    @Test
    fun probeReadsTheFirstRunStateAndKeepsTheSavedServer() = runBlocking {
        harness.enqueue(anonymousConfigJson(initialized = false))
        val saved = harness.server.url("/").toString().trimEnd('/')

        val probe = repository.probe(saved)

        assertEquals(saved, probe.serverUrl)
        assertFalse(probe.initialized)
        assertFalse(probe.passkeyEnabled)
        assertEquals(saved, harness.authStore.snapshot().serverUrl)
    }

    @Test
    fun switchingServersDropsTheSessionAndTheLocalCache() = runBlocking {
        harness.database.articleMetaDao().upsert(articleMetaEntity("a"))
        harness.database.syncStateDao().upsert(SyncStateEntity(cursor = "2026-07-01T00:00:00Z"))
        val other = MockWebServer()
        other.start()
        try {
            other.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(anonymousConfigJson())
            )

            repository.probe(other.url("/").toString())

            assertNull(harness.database.articleMetaDao().getById("a"))
            assertNull(harness.database.syncStateDao().get())
            assertNull(harness.authStore.snapshot().authToken)
            assertEquals(other.url("/").toString().trimEnd('/'), harness.authStore.snapshot().serverUrl)
        } finally {
            other.shutdown()
        }
    }

    @Test
    fun loginStoresTheSessionAndSchedulesBackgroundSync() = runBlocking {
        harness.enqueue("""{"token":"fresh-token","username":"eugene"}""")

        val state = repository.login("eugene", "secret")

        assertEquals("fresh-token", state.authToken)
        assertEquals(1, scheduler.periodicRequests)
        assertEquals(1, scheduler.drainRequests)
    }

    @Test
    fun setupStoresTheSession() = runBlocking {
        harness.enqueue("""{"token":"setup-token","username":"owner"}""")

        val state = repository.setup("owner", "secret")

        assertEquals("setup-token", state.authToken)
        assertEquals("owner", state.username)
    }

    @Test
    fun rejectedLoginLeavesTheSessionSignedOut() = runBlocking {
        harness.authStore.clearSession()
        harness.enqueue("""{"error":"invalid username or password"}""", code = 401)

        assertFailsWith<ApiError.UnauthorizedError> { repository.login("eugene", "wrong") }
        assertNull(harness.authStore.snapshot().authToken)
        assertEquals(0, scheduler.periodicRequests)
    }

    @Test
    fun offlineLogoutStillClearsTheSession() = runBlocking {
        harness.server.shutdown()

        repository.logout()

        assertNull(harness.authStore.snapshot().authToken)
        assertEquals(1, scheduler.cancellations)
    }

    @Test
    fun logoutKeepsQueuedWritesForTheNextLogin() = runBlocking {
        harness.enqueueNoContent()
        harness.database.outboxDao().insert(
            OutboxEntity(
                kind = OutboxKind.ADD_ARTICLE,
                payloadJson = OutboxPayloads.encode(OutboxPayload.AddArticle("https://example.com")),
                createdAt = "c"
            )
        )

        repository.logout()

        assertTrue(harness.authStore.snapshot().authToken.isNullOrBlank())
        assertEquals(1, harness.database.outboxDao().count())
    }
}

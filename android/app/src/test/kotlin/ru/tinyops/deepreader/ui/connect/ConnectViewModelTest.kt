package ru.tinyops.deepreader.ui.connect

import java.io.File
import kotlin.test.assertEquals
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
import ru.tinyops.deepreader.core.model.CefrLevel
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.data.auth.AuthRepository
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.SyncHarness
import ru.tinyops.deepreader.data.sync.anonymousConfigJson
import ru.tinyops.deepreader.data.sync.articleMetaEntity
import ru.tinyops.deepreader.ui.navigation.AuthDestination

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConnectViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness
    private lateinit var repository: AuthRepository

    @Before
    fun setUp() {
        harness = SyncHarness(File(tempFolder.root, "connect"))
        val preferences = createDevicePreferencesDataStore(File(tempFolder.root, "connect.preferences_pb"))
        repository = AuthRepository(
            api = harness.api,
            authStore = harness.authStore,
            database = harness.database,
            devicePrefsStore = DevicePrefsStore(preferences),
            syncWorkScheduler = FakeSyncWorkScheduler()
        )
    }

    @After
    fun tearDown() {
        harness.close()
    }

    @Test
    fun normalizesTheAddressAndReportsSetup() = runBlocking {
        harness.authStore.clearAll()
        harness.enqueue(anonymousConfigJson(initialized = false))
        val address = savedAddress()
        val viewModel = viewModel()

        viewModel.onServerUrlChange("  $address/  ")
        viewModel.submit()

        val state = viewModel.state.value
        assertNull(state.error)
        assertFalse(state.connecting)
        assertEquals(AuthDestination.SETUP, state.destination)
        assertEquals(address, harness.authStore.snapshot().serverUrl)
    }

    @Test
    fun reportsLoginForAConfiguredServer() = runBlocking {
        harness.authStore.clearAll()
        harness.enqueue(anonymousConfigJson(initialized = true))
        val viewModel = viewModel()

        viewModel.onServerUrlChange(savedAddress())
        viewModel.submit()

        assertEquals(AuthDestination.LOGIN, viewModel.state.value.destination)
    }

    @Test
    fun prefillLeavesTypedInputAlone() = runBlocking {
        harness.authStore.setServerUrl("https://saved.example.com")
        val viewModel = viewModel()
        viewModel.loadSavedServerUrl()

        assertEquals("https://saved.example.com", viewModel.state.value.serverUrl)

        viewModel.onServerUrlChange("https://typed.example.com")
        viewModel.loadSavedServerUrl()

        assertEquals("https://typed.example.com", viewModel.state.value.serverUrl)
    }

    @Test
    fun rejectsAnAddressWithoutAScheme() = runBlocking {
        harness.authStore.clearAll()
        val viewModel = viewModel()

        viewModel.onServerUrlChange("reader.example.com")
        viewModel.submit()

        assertEquals(ConnectError.InvalidUrl, viewModel.state.value.error)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun rejectsANonHttpScheme() = runBlocking {
        harness.authStore.clearAll()
        val viewModel = viewModel()

        viewModel.onServerUrlChange("ftp://reader.example.com")
        viewModel.submit()

        assertEquals(ConnectError.InvalidUrl, viewModel.state.value.error)
    }

    @Test
    fun reportsAnUnreachableServer() = runBlocking {
        harness.authStore.clearAll()
        val address = savedAddress()
        harness.server.shutdown()
        val viewModel = viewModel()

        viewModel.onServerUrlChange(address)
        viewModel.submit()

        assertEquals(ConnectError.Offline, viewModel.state.value.error)
    }

    @Test
    fun switchingServersClearsTheLocalCache() = runBlocking {
        harness.authStore.clearAll()
        harness.enqueue(anonymousConfigJson(initialized = true))
        val first = viewModel()
        first.onServerUrlChange(savedAddress())
        first.submit()
        harness.database.articleMetaDao().upsert(articleMetaEntity("a"))
        harness.database.syncStateDao().upsert(SyncStateEntity(cursor = "cursor"))

        val other = MockWebServer()
        other.start()
        try {
            other.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(anonymousConfigJson(initialized = true))
            )
            val second = viewModel()
            second.onServerUrlChange(other.url("/").toString())
            second.submit()

            assertNull(harness.database.articleMetaDao().getById("a"))
            assertNull(harness.database.syncStateDao().get())
            assertEquals(other.url("/").toString().trimEnd('/'), harness.authStore.snapshot().serverUrl)
            assertEquals(AuthDestination.LOGIN, second.state.value.destination)
        } finally {
            other.shutdown()
        }
    }

    @Test
    fun remembersPasskeySupportReportedByTheServer() = runBlocking {
        harness.authStore.clearAll()
        harness.enqueue(
            """
            {
              "auth": {"initialized": true, "authenticated": false, "passkey_enabled": true},
              "sentry": {"dsn": "", "environment": "", "release": ""},
              "server_time": "2026-07-31T12:00:00Z"
            }
            """.trimIndent()
        )
        val viewModel = viewModel()

        viewModel.onServerUrlChange(savedAddress())
        viewModel.submit()

        assertTrue(harness.authStore.snapshot().passkeyEnabled)
    }

    @Test
    fun connectingSwitchesToServerMode() = runBlocking {
        harness.authStore.clearAll()
        harness.enqueue(anonymousConfigJson(initialized = true))
        val viewModel = viewModel()

        viewModel.onServerUrlChange(savedAddress())
        viewModel.submit()

        assertEquals(AppMode.SERVER, harness.authStore.snapshot().mode)
    }

    @Test
    fun standaloneSeedsDefaultSettingsAndOpensTheLibrary() = runBlocking {
        harness.authStore.clearAll()
        val viewModel = viewModel()

        viewModel.enterLocalMode()

        val state = viewModel.state.value
        assertEquals(AppMode.LOCAL, harness.authStore.snapshot().mode)
        assertEquals(SettingsDefaults.defaultSettings(), harness.database.syncStateDao().get()?.settings)
        assertEquals(AuthDestination.LIBRARY, state.destination)
        assertFalse(state.connecting)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun standaloneKeepsAStoredSnapshotAndItsCursor() = runBlocking {
        harness.authStore.clearAll()
        harness.database.syncStateDao().upsert(
            SyncStateEntity(
                cursor = "cursor",
                settings = SettingsDefaults.defaultSettings().copy(cefrLevel = CefrLevel.C1)
            )
        )
        val viewModel = viewModel()

        viewModel.enterLocalMode()

        val stored = harness.database.syncStateDao().get()
        assertEquals(CefrLevel.C1, stored?.settings?.cefrLevel)
        assertEquals("cursor", stored?.cursor)
        assertEquals(AuthDestination.LIBRARY, viewModel.state.value.destination)
    }

    private fun viewModel(): ConnectViewModel = ConnectViewModel(repository, harness.authStore, harness.database)

    private fun savedAddress(): String = harness.server.url("/").toString().trimEnd('/')
}

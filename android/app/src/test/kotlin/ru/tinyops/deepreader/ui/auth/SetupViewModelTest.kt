package ru.tinyops.deepreader.ui.auth

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.data.auth.AuthRepository
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.SyncHarness

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SetupViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness
    private lateinit var scheduler: FakeSyncWorkScheduler
    private lateinit var viewModel: SetupViewModel

    @Before
    fun setUp() {
        harness = SyncHarness(File(tempFolder.root, "setup"))
        runBlocking { harness.authStore.clearSession() }
        scheduler = FakeSyncWorkScheduler()
        val preferences = createDevicePreferencesDataStore(File(tempFolder.root, "setup.preferences_pb"))
        val repository = AuthRepository(
            api = harness.api,
            authStore = harness.authStore,
            database = harness.database,
            devicePrefsStore = DevicePrefsStore(preferences),
            syncWorkScheduler = scheduler
        )
        viewModel = SetupViewModel(repository, harness.authStore)
    }

    @After
    fun tearDown() {
        harness.close()
    }

    @Test
    fun trimsCredentialsAsTheyAreTyped() {
        viewModel.onUsernameChange("  owner ")
        viewModel.onPasswordChange(" secret-pass ")
        viewModel.onConfirmationChange(" secret-pass ")

        val state = viewModel.state.value
        assertEquals("owner", state.username)
        assertEquals("secret-pass", state.password)
        assertEquals("secret-pass", state.confirmation)
    }

    @Test
    fun requiresAUsername() = runBlocking {
        viewModel.onPasswordChange("secret-pass")
        viewModel.onConfirmationChange("secret-pass")

        viewModel.submit()

        assertEquals(SetupError.UsernameRequired, viewModel.state.value.error)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun requiresAPasswordOfAtLeastEightCharacters() = runBlocking {
        viewModel.onUsernameChange("owner")
        viewModel.onPasswordChange("short")
        viewModel.onConfirmationChange("short")

        viewModel.submit()

        assertEquals(SetupError.PasswordTooShort, viewModel.state.value.error)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun requiresMatchingPasswords() = runBlocking {
        viewModel.onUsernameChange("owner")
        viewModel.onPasswordChange("secret-pass")
        viewModel.onConfirmationChange("other-pass")

        viewModel.submit()

        assertEquals(SetupError.PasswordsDoNotMatch, viewModel.state.value.error)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun createsTheAccountAndStoresTheSession() = runBlocking {
        harness.enqueue("""{"token":"setup-token","username":"owner"}""")
        fillValidForm()

        viewModel.submit()

        val state = viewModel.state.value
        assertNull(state.error)
        assertFalse(state.submitting)
        assertTrue(state.signedIn)
        assertEquals("setup-token", harness.authStore.snapshot().authToken)
        assertEquals(1, scheduler.periodicRequests)
        assertEquals("", state.password)
        assertEquals("", state.confirmation)
    }

    @Test
    fun reportsAServerThatIsAlreadySetUp() = runBlocking {
        harness.enqueue("""{"error":"already initialized"}""", code = 409)
        fillValidForm()

        viewModel.submit()

        assertEquals(SetupError.AlreadySetUp, viewModel.state.value.error)
        assertNull(harness.authStore.snapshot().authToken)
    }

    @Test
    fun reportsRateLimiting() = runBlocking {
        harness.server.enqueue(
            MockResponse().setResponseCode(429).setHeader("Retry-After", "60").setBody("{}")
        )
        fillValidForm()

        viewModel.submit()

        assertEquals(SetupError.RateLimited, viewModel.state.value.error)
    }

    @Test
    fun reportsAnUnreachableServer() = runBlocking {
        harness.server.shutdown()
        fillValidForm()

        viewModel.submit()

        assertEquals(SetupError.Offline, viewModel.state.value.error)
    }

    @Test
    fun clearsTheErrorWhileEditing() = runBlocking {
        viewModel.submit()
        assertEquals(SetupError.UsernameRequired, viewModel.state.value.error)

        viewModel.onUsernameChange("owner")

        assertNull(viewModel.state.value.error)
    }

    private fun fillValidForm() {
        viewModel.onUsernameChange("owner")
        viewModel.onPasswordChange("secret-pass")
        viewModel.onConfirmationChange("secret-pass")
    }
}

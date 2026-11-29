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
import ru.tinyops.deepreader.data.auth.FakePasskeyCeremonyClient
import ru.tinyops.deepreader.data.auth.PasskeyError
import ru.tinyops.deepreader.data.auth.PasskeyLoginResult
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.SyncHarness

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoginViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var harness: SyncHarness
    private lateinit var devicePrefsStore: DevicePrefsStore
    private lateinit var scheduler: FakeSyncWorkScheduler
    private lateinit var viewModel: LoginViewModel

    @Before
    fun setUp() {
        harness = SyncHarness(File(tempFolder.root, "login"))
        runBlocking { harness.authStore.clearSession() }
        scheduler = FakeSyncWorkScheduler()
        devicePrefsStore = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "login.preferences_pb"))
        )
        val repository = AuthRepository(
            api = harness.api,
            authStore = harness.authStore,
            database = harness.database,
            devicePrefsStore = devicePrefsStore,
            syncWorkScheduler = scheduler
        )
        viewModel = LoginViewModel(repository, devicePrefsStore, harness.authStore, FakePasskeyCeremonyClient())
    }

    @After
    fun tearDown() {
        harness.close()
    }

    @Test
    fun trimsCredentialsAsTheyAreTyped() {
        viewModel.onUsernameChange("  eugene ")
        viewModel.onPasswordChange(" secret-pass ")

        assertEquals("eugene", viewModel.state.value.username)
        assertEquals("secret-pass", viewModel.state.value.password)
    }

    @Test
    fun prefillsTheLastUsername() = runBlocking {
        devicePrefsStore.setLastLoginUsername("eugene")

        viewModel.loadSavedUsername()

        assertEquals("eugene", viewModel.state.value.username)
    }

    @Test
    fun keepsTheTypedUsernameOverThePrefill() = runBlocking {
        devicePrefsStore.setLastLoginUsername("eugene")
        viewModel.onUsernameChange("typed")

        viewModel.loadSavedUsername()

        assertEquals("typed", viewModel.state.value.username)
    }

    @Test
    fun readsPasskeyAvailabilityFromTheStoredServerState() = runBlocking {
        harness.authStore.setPasskeyEnabled(true)

        viewModel.loadSavedUsername()

        assertTrue(viewModel.state.value.passkeyEnabled)
    }

    @Test
    fun reportsInvalidCredentials() = runBlocking {
        harness.enqueue("""{"error":"invalid username or password"}""", code = 401)
        fillForm()

        viewModel.submit()

        assertEquals(LoginError.InvalidCredentials, viewModel.state.value.error)
        assertFalse(viewModel.state.value.signedIn)
        assertNull(harness.authStore.snapshot().authToken)
    }

    @Test
    fun reportsRateLimitingWithTheRetryHint() = runBlocking {
        harness.server.enqueue(
            MockResponse().setResponseCode(429).setHeader("Retry-After", "30").setBody("{}")
        )
        fillForm()

        viewModel.submit()

        assertEquals(LoginError.RateLimited(30), viewModel.state.value.error)
    }

    @Test
    fun storesTheSessionOnSuccess() = runBlocking {
        harness.enqueue("""{"token":"login-token","username":"eugene"}""")
        fillForm()

        viewModel.submit()

        val state = viewModel.state.value
        assertNull(state.error)
        assertTrue(state.signedIn)
        assertEquals("login-token", harness.authStore.snapshot().authToken)
        assertEquals(1, scheduler.periodicRequests)
        assertEquals("", state.password)
    }

    @Test
    fun reportsAnUnreachableServer() = runBlocking {
        harness.server.shutdown()
        fillForm()

        viewModel.submit()

        assertEquals(LoginError.Offline, viewModel.state.value.error)
    }

    @Test
    fun ignoresAnEmptyForm() = runBlocking {
        viewModel.submit()

        assertFalse(viewModel.state.value.submitting)
        assertEquals(0, harness.server.requestCount)
    }

    @Test
    fun tracksPasskeyProgressWithoutTouchingPasswordState() {
        viewModel.onPasskeyStarted()
        assertTrue(viewModel.state.value.passkeyInProgress)
        assertTrue(viewModel.state.value.busy)

        viewModel.onPasskeyCancelled()
        assertFalse(viewModel.state.value.busy)
        assertNull(viewModel.state.value.error)

        viewModel.onPasskeyStarted()
        viewModel.onPasskeyFailed(LoginError.PasskeyNotAccepted)
        assertFalse(viewModel.state.value.passkeyInProgress)
        assertEquals(LoginError.PasskeyNotAccepted, viewModel.state.value.error)
    }

    @Test
    fun hidesPasskeySignInWhenTheServerDoesNotReportIt() = runBlocking {
        viewModel.loadSavedUsername()

        assertFalse(viewModel.state.value.passkeyEnabled)
    }

    @Test
    fun passkeySuccessSignsInWithoutAPassword() {
        viewModel.applyPasskeyResult(PasskeyLoginResult.Success("eugene"))

        val state = viewModel.state.value
        assertTrue(state.signedIn)
        assertFalse(state.busy)
        assertNull(state.error)
    }

    @Test
    fun dismissingThePasskeyPromptLeavesNoError() {
        viewModel.onPasskeyStarted()

        viewModel.applyPasskeyResult(PasskeyLoginResult.Cancelled)

        assertFalse(viewModel.state.value.busy)
        assertNull(viewModel.state.value.error)
        assertFalse(viewModel.state.value.signedIn)
    }

    @Test
    fun mapsEveryPasskeyFailureToAFormError() {
        val expected = mapOf(
            PasskeyError.UNSUPPORTED to LoginError.PasskeyUnsupported,
            PasskeyError.NO_CREDENTIAL to LoginError.PasskeyNoCredential,
            PasskeyError.CONFIGURATION to LoginError.PasskeyConfiguration,
            PasskeyError.OFFLINE to LoginError.Offline,
            PasskeyError.REJECTED to LoginError.PasskeyNotAccepted,
            PasskeyError.DUPLICATE to LoginError.PasskeyFailed,
            PasskeyError.SERVER to LoginError.PasskeyFailed
        )

        expected.forEach { (reason, error) ->
            viewModel.applyPasskeyResult(PasskeyLoginResult.Failure(reason))

            assertEquals(error, viewModel.state.value.error)
            assertFalse(viewModel.state.value.busy)
        }
    }

    private fun fillForm() {
        viewModel.onUsernameChange("eugene")
        viewModel.onPasswordChange("secret-pass")
    }
}

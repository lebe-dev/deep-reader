package ru.tinyops.deepreader.ui.auth

import android.app.Activity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.auth.AuthRepository
import ru.tinyops.deepreader.data.auth.PasskeyCeremonyClient
import ru.tinyops.deepreader.data.auth.PasskeyError
import ru.tinyops.deepreader.data.auth.PasskeyLoginResult
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore

/** What the Login screen renders. */
data class LoginUiState(
    val username: String = "",
    val password: String = "",
    val submitting: Boolean = false,
    val error: LoginError? = null,
    /** Set once the session is stored; the navigation guard moves the app. */
    val signedIn: Boolean = false,
    /** Whether the server and the device can offer passkey sign in. */
    val passkeyEnabled: Boolean = false,
    val passkeyInProgress: Boolean = false
) {
    /** True while a password or passkey attempt is running. */
    val busy: Boolean get() = submitting || passkeyInProgress
}

/** Why sign in did not complete. */
sealed interface LoginError {
    data object InvalidCredentials : LoginError
    data object Offline : LoginError
    data class RateLimited(val retryAfterSeconds: Long?) : LoginError
    data object Failed : LoginError
    data object PasskeyNotAccepted : LoginError
    data object PasskeyFailed : LoginError
    data object PasskeyUnsupported : LoginError
    data object PasskeyNoCredential : LoginError
    data object PasskeyConfiguration : LoginError
}

/**
 * Password and passkey sign in to the saved server.
 *
 * The username is prefilled from the last successful login. Passkey sign in runs
 * through Credential Manager and reports progress and failures back to the same
 * form, so the password path stays available throughout.
 */
@Suppress("TooManyFunctions")
@HiltViewModel
class LoginViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val devicePrefsStore: DevicePrefsStore,
    private val authStore: EncryptedAuthStore,
    private val passkeyClient: PasskeyCeremonyClient
) : ViewModel() {
    private val _state = MutableStateFlow(LoginUiState())
    val state: StateFlow<LoginUiState> = _state.asStateFlow()

    /** Server the credentials are sent to, shown with the change action. */
    val serverUrl: Flow<String?> = authStore.serverUrl

    private var prefillApplied = false

    fun onUsernameChange(value: String) {
        _state.update { it.copy(username = value.trim(), error = null) }
    }

    fun onPasswordChange(value: String) {
        _state.update { it.copy(password = value.trim(), error = null) }
    }

    fun signIn() {
        viewModelScope.launch { submit() }
    }

    /** Starts a discoverable passkey ceremony in the hosting activity. */
    fun signInWithPasskey(activity: Activity) {
        if (_state.value.busy) return
        viewModelScope.launch {
            onPasskeyStarted()
            applyPasskeyResult(passkeyClient.signIn(activity))
        }
    }

    /** Prefills the last username, the signed out account name as fallback. */
    suspend fun loadSavedUsername() {
        if (prefillApplied) return
        prefillApplied = true
        val snapshot = authStore.snapshot()
        val username = devicePrefsStore.current().lastLoginUsername.ifBlank { snapshot.username.orEmpty() }
        _state.update {
            it.copy(
                username = if (it.username.isBlank()) username else it.username,
                passkeyEnabled = snapshot.passkeyEnabled
            )
        }
    }

    internal suspend fun submit() {
        val current = _state.value
        if (current.busy || current.username.isBlank() || current.password.isEmpty()) return
        _state.update { it.copy(submitting = true, error = null) }
        try {
            authRepository.login(current.username.trim(), current.password)
            _state.update { it.copy(submitting = false, signedIn = true, password = "") }
        } catch (error: ApiError) {
            _state.update { it.copy(submitting = false, error = error.toLoginError()) }
        }
    }

    /** Applies the outcome of a passkey ceremony to the form state. */
    internal fun applyPasskeyResult(result: PasskeyLoginResult) {
        when (result) {
            is PasskeyLoginResult.Success ->
                _state.update { it.copy(passkeyInProgress = false, signedIn = true, password = "") }
            PasskeyLoginResult.Cancelled -> onPasskeyCancelled()
            is PasskeyLoginResult.Failure -> onPasskeyFailed(result.error.toLoginError())
        }
    }

    /** Called by the passkey client before the platform prompt opens. */
    fun onPasskeyStarted() {
        _state.update { it.copy(passkeyInProgress = true, error = null) }
    }

    /** Called when the user dismisses the platform prompt: not a failure. */
    fun onPasskeyCancelled() {
        _state.update { it.copy(passkeyInProgress = false) }
    }

    fun onPasskeyFailed(error: LoginError) {
        _state.update { it.copy(passkeyInProgress = false, error = error) }
    }

    private fun ApiError.toLoginError(): LoginError = when (this) {
        is ApiError.UnauthorizedError -> LoginError.InvalidCredentials
        is ApiError.OfflineError -> LoginError.Offline
        is ApiError.RateLimitedError -> LoginError.RateLimited(retryAfterSeconds)
        is ApiError.ClientError -> LoginError.Failed
        is ApiError.ServerError -> LoginError.Failed
    }
}

/** Map a ceremony failure to the Login form error. */
internal fun PasskeyError.toLoginError(): LoginError = when (this) {
    PasskeyError.UNSUPPORTED -> LoginError.PasskeyUnsupported
    PasskeyError.NO_CREDENTIAL -> LoginError.PasskeyNoCredential
    PasskeyError.CONFIGURATION -> LoginError.PasskeyConfiguration
    PasskeyError.OFFLINE -> LoginError.Offline
    PasskeyError.REJECTED -> LoginError.PasskeyNotAccepted
    PasskeyError.DUPLICATE, PasskeyError.SERVER -> LoginError.PasskeyFailed
}

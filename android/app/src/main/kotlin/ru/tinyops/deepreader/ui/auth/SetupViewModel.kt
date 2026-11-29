package ru.tinyops.deepreader.ui.auth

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
import ru.tinyops.deepreader.core.reader.Utf8OffsetMapper
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.auth.AuthRepository
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore

/** What the Setup screen renders. */
data class SetupUiState(
    val username: String = "",
    val password: String = "",
    val confirmation: String = "",
    val submitting: Boolean = false,
    val error: SetupError? = null,
    /** Set once the account exists and the session is stored. */
    val signedIn: Boolean = false
)

/** Why the account could not be created. */
sealed interface SetupError {
    data object UsernameRequired : SetupError
    data object UsernameTooLong : SetupError
    data object PasswordTooShort : SetupError
    data object PasswordTooLong : SetupError
    data object PasswordsDoNotMatch : SetupError
    data object AlreadySetUp : SetupError
    data object Offline : SetupError
    data object RateLimited : SetupError
    data object Failed : SetupError
}

/**
 * Creates the single account of a freshly installed Deep Reader server.
 *
 * Validation runs before any request; the session token is stored by the
 * repository, which also schedules background sync.
 */
@HiltViewModel
class SetupViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    authStore: EncryptedAuthStore
) : ViewModel() {
    private val _state = MutableStateFlow(SetupUiState())
    val state: StateFlow<SetupUiState> = _state.asStateFlow()

    /** Server the account is created on, shown as a footer label. */
    val serverUrl: Flow<String?> = authStore.serverUrl

    fun onUsernameChange(value: String) {
        _state.update { it.copy(username = value.trim(), error = null) }
    }

    fun onPasswordChange(value: String) {
        _state.update { it.copy(password = value.trim(), error = null) }
    }

    fun onConfirmationChange(value: String) {
        _state.update { it.copy(confirmation = value.trim(), error = null) }
    }

    fun createAccount() {
        viewModelScope.launch { submit() }
    }

    internal suspend fun submit() {
        if (_state.value.submitting) return
        val current = _state.value
        val trimmedUser = current.username.trim()
        val passwordBytes = Utf8OffsetMapper.utf8ByteLength(current.password)
        val validation = when {
            trimmedUser.isEmpty() -> SetupError.UsernameRequired
            Utf8OffsetMapper.utf8ByteLength(trimmedUser) > MAX_USERNAME_BYTES -> SetupError.UsernameTooLong
            passwordBytes < MIN_PASSWORD_LENGTH -> SetupError.PasswordTooShort
            passwordBytes > MAX_PASSWORD_BYTES -> SetupError.PasswordTooLong
            current.password != current.confirmation -> SetupError.PasswordsDoNotMatch
            else -> null
        }
        if (validation != null) {
            _state.update { it.copy(error = validation) }
            return
        }
        _state.update { it.copy(submitting = true, error = null) }
        try {
            authRepository.setup(trimmedUser, current.password)
            _state.update {
                it.copy(submitting = false, signedIn = true, password = "", confirmation = "")
            }
        } catch (error: ApiError) {
            _state.update { it.copy(submitting = false, error = error.toSetupError()) }
        }
    }

    private fun ApiError.toSetupError(): SetupError = when (this) {
        is ApiError.OfflineError -> SetupError.Offline
        is ApiError.ClientError -> if (status == HTTP_CONFLICT) SetupError.AlreadySetUp else SetupError.Failed
        is ApiError.UnauthorizedError -> SetupError.Failed
        is ApiError.RateLimitedError -> SetupError.RateLimited
        is ApiError.ServerError -> SetupError.Failed
    }

    companion object {
        /** Matches the server side minimum password length. */
        const val MIN_PASSWORD_LENGTH: Int = 8
        const val MAX_PASSWORD_BYTES: Int = 72
        const val MAX_USERNAME_BYTES: Int = 64
        private const val HTTP_CONFLICT = 409
    }
}

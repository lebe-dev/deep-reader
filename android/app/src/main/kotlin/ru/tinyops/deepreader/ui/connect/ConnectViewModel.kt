package ru.tinyops.deepreader.ui.connect

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.auth.AuthRepository
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.ui.navigation.AuthDestination

/** What the Connect screen renders. */
data class ConnectUiState(
    val serverUrl: String = "",
    val connecting: Boolean = false,
    val error: ConnectError? = null,
    /** Set after a successful probe; the navigation guard then moves the app. */
    val destination: AuthDestination? = null
)

/**
 * Connects the app to a Deep Reader server.
 *
 * A successful probe saves the normalized address, dropping the local cache if
 * the address differs from the previous server, and remembers whether the
 * server reports passkey support.
 */
@HiltViewModel
class ConnectViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val authStore: EncryptedAuthStore
) : ViewModel() {
    private val _state = MutableStateFlow(ConnectUiState())
    val state: StateFlow<ConnectUiState> = _state.asStateFlow()

    /** Clears the previous failure as the user edits the address. */
    fun onServerUrlChange(value: String) {
        _state.update { it.copy(serverUrl = value, error = null) }
    }

    fun connect() {
        viewModelScope.launch { submit() }
    }

    /** Prefills the address saved before, leaving typed input alone. */
    suspend fun loadSavedServerUrl() {
        val saved = authStore.snapshot().serverUrl ?: return
        _state.update { if (it.serverUrl.isBlank()) it.copy(serverUrl = saved) else it }
    }

    internal suspend fun submit() {
        if (_state.value.connecting) return
        val serverUrl = normalizeServerUrl(_state.value.serverUrl)
        if (serverUrl == null) {
            _state.update { it.copy(error = ConnectError.InvalidUrl) }
            return
        }
        _state.update { it.copy(connecting = true, error = null) }
        try {
            val probe = authRepository.probe(serverUrl)
            authStore.setPasskeyEnabled(probe.passkeyEnabled)
            _state.update {
                it.copy(
                    connecting = false,
                    destination = if (probe.initialized) AuthDestination.LOGIN else AuthDestination.SETUP
                )
            }
        } catch (error: ApiError) {
            _state.update { it.copy(connecting = false, error = error.toConnectError()) }
        }
    }
}

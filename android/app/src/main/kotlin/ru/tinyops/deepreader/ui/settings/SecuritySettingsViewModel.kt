package ru.tinyops.deepreader.ui.settings

import android.app.Activity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.core.model.PasskeyInfo
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.auth.PasskeyCeremonyClient
import ru.tinyops.deepreader.data.auth.PasskeyError
import ru.tinyops.deepreader.data.auth.PasskeyRegistrationResult
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.repo.PasskeyRepository
import ru.tinyops.deepreader.data.sync.NetworkMonitor

/** One-off feedback from the Security section. */
sealed interface SecurityNotice {
    data object PasskeyRegistered : SecurityNotice
    data object PasskeyRenamed : SecurityNotice
    data object PasskeyRevoked : SecurityNotice
    data object AlreadyRegistered : SecurityNotice
    data object Unsupported : SecurityNotice
    data object Configuration : SecurityNotice
    data object Offline : SecurityNotice
    data object ActionFailed : SecurityNotice

    /** Whether the notice reports a rejected or failed action. */
    val isProblem: Boolean
        get() = when (this) {
            PasskeyRegistered, PasskeyRenamed, PasskeyRevoked -> false
            AlreadyRegistered, Unsupported, Configuration, Offline, ActionFailed -> true
        }
}

/** What the Security settings section renders. */
data class SecurityUiState(
    /** Null until the stored server state is read. */
    val serverSupported: Boolean? = null,
    val online: Boolean = true,
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val loadOffline: Boolean = false,
    val loadFailed: Boolean = false,
    val passkeys: List<PasskeyInfo> = emptyList(),
    val busyId: String? = null,
    val registering: Boolean = false,
    val notice: SecurityNotice? = null
)

/**
 * Registered passkeys of the account.
 *
 * The list and the ceremonies are online-only: WebAuthn needs a live challenge
 * and the credential material never reaches the device, so nothing here goes
 * through the outbox.
 */
@Suppress("TooManyFunctions")
@HiltViewModel
class SecuritySettingsViewModel @Inject constructor(
    private val repository: PasskeyRepository,
    private val passkeyClient: PasskeyCeremonyClient,
    private val networkMonitor: NetworkMonitor,
    private val authStore: EncryptedAuthStore
) : ViewModel() {
    private val _state = MutableStateFlow(SecurityUiState(online = networkMonitor.isOnline.value))
    val state: StateFlow<SecurityUiState> = _state.asStateFlow()

    init {
        observeServerSupport(authStore)
        observeConnectivity()
    }

    /** Loads the passkey list, or reports why it is unavailable. */
    internal suspend fun refresh() {
        val current = _state.value
        if (current.serverSupported != true) return
        if (!networkMonitor.isOnline.value) {
            _state.update {
                it.copy(online = false, loading = false, loadOffline = true, loadFailed = false)
            }
            return
        }
        if (current.loading) return
        _state.update {
            it.copy(online = true, loading = true, loadOffline = false, loadFailed = false)
        }
        try {
            val passkeys = repository.list()
            _state.update { it.copy(passkeys = passkeys, loading = false, loaded = true) }
        } catch (_: ApiError.UnauthorizedError) {
            _state.update { it.copy(loading = false) }
            authStore.clearSession()
        } catch (_: ApiError.OfflineError) {
            _state.update { it.copy(loading = false, loadOffline = true) }
        } catch (_: ApiError) {
            _state.update { it.copy(loading = false, loadFailed = true) }
        }
    }

    /** Registers a new passkey through Credential Manager. */
    internal suspend fun register(activity: Activity, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || _state.value.registering) return
        if (!networkMonitor.isOnline.value) {
            _state.update { it.copy(notice = SecurityNotice.Offline) }
            return
        }
        _state.update { it.copy(registering = true) }
        try {
            when (val result = passkeyClient.register(activity, trimmed)) {
                is PasskeyRegistrationResult.Success -> _state.update {
                    it.copy(
                        passkeys = listOf(result.passkey) + it.passkeys,
                        notice = SecurityNotice.PasskeyRegistered
                    )
                }
                PasskeyRegistrationResult.Cancelled -> Unit
                is PasskeyRegistrationResult.Failure -> _state.update {
                    it.copy(notice = result.error.toNotice())
                }
            }
        } finally {
            _state.update { it.copy(registering = false) }
        }
    }

    /** Renames one passkey; the list updates in place on success. */
    internal suspend fun rename(id: String, name: String) {
        if (_state.value.busyId != null) return
        val trimmed = name.trim()
        val target = _state.value.passkeys.firstOrNull { it.id == id } ?: return
        if (trimmed.isEmpty() || trimmed == target.name) return
        if (!networkMonitor.isOnline.value) {
            _state.update { it.copy(notice = SecurityNotice.Offline) }
            return
        }
        _state.update { it.copy(busyId = id) }
        try {
            repository.rename(id, trimmed)
            _state.update {
                it.copy(
                    passkeys = it.passkeys.map { passkey ->
                        if (passkey.id == id) passkey.copy(name = trimmed) else passkey
                    },
                    notice = SecurityNotice.PasskeyRenamed
                )
            }
        } catch (_: ApiError.UnauthorizedError) {
            authStore.clearSession()
        } catch (_: ApiError.OfflineError) {
            _state.update { it.copy(notice = SecurityNotice.Offline) }
        } catch (_: ApiError) {
            _state.update { it.copy(notice = SecurityNotice.ActionFailed) }
        } finally {
            _state.update { it.copy(busyId = null) }
        }
    }

    /** Revokes one passkey after the confirmation dialog. */
    internal suspend fun revoke(id: String) {
        if (_state.value.busyId != null) return
        if (!networkMonitor.isOnline.value) {
            _state.update { it.copy(notice = SecurityNotice.Offline) }
            return
        }
        _state.update { it.copy(busyId = id) }
        try {
            repository.revoke(id)
            _state.update {
                it.copy(
                    passkeys = it.passkeys.filterNot { passkey -> passkey.id == id },
                    notice = SecurityNotice.PasskeyRevoked
                )
            }
        } catch (_: ApiError.UnauthorizedError) {
            authStore.clearSession()
        } catch (_: ApiError.OfflineError) {
            _state.update { it.copy(notice = SecurityNotice.Offline) }
        } catch (_: ApiError) {
            _state.update { it.copy(notice = SecurityNotice.ActionFailed) }
        } finally {
            _state.update { it.copy(busyId = null) }
        }
    }

    fun dismissNotice() {
        _state.update { it.copy(notice = null) }
    }

    /** Reload action for the retry button. */
    fun refreshNow() {
        viewModelScope.launch { refresh() }
    }

    /** Starts a registration from the name dialog. */
    fun registerNow(activity: Activity, name: String) {
        viewModelScope.launch { register(activity, name) }
    }

    /** Applies a rename from the dialog. */
    fun renameNow(id: String, name: String) {
        viewModelScope.launch { rename(id, name) }
    }

    /** Applies a revoke after the confirmation dialog. */
    fun revokeNow(id: String) {
        viewModelScope.launch { revoke(id) }
    }

    private fun observeServerSupport(authStore: EncryptedAuthStore) {
        viewModelScope.launch {
            authStore.passkeyEnabled.collect { supported ->
                val previous = _state.value.serverSupported
                _state.update { it.copy(serverSupported = supported) }
                if (supported && previous != true) refresh()
            }
        }
    }

    private fun observeConnectivity() {
        viewModelScope.launch {
            networkMonitor.isOnline.collect { online ->
                val wasOffline = !_state.value.online
                _state.update { it.copy(online = online) }
                if (online && wasOffline && !_state.value.loaded) refresh()
            }
        }
    }
}

private fun PasskeyError.toNotice(): SecurityNotice = when (this) {
    PasskeyError.UNSUPPORTED, PasskeyError.NO_CREDENTIAL -> SecurityNotice.Unsupported
    PasskeyError.CONFIGURATION -> SecurityNotice.Configuration
    PasskeyError.OFFLINE -> SecurityNotice.Offline
    PasskeyError.DUPLICATE -> SecurityNotice.AlreadyRegistered
    PasskeyError.REJECTED, PasskeyError.SERVER -> SecurityNotice.ActionFailed
}

package ru.tinyops.deepreader.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.core.model.ApiTokenScope
import ru.tinyops.deepreader.core.model.ApiTokenView
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.repo.ApiTokensRepository
import ru.tinyops.deepreader.data.sync.NetworkMonitor

/** One-off feedback from the API & MCP section. */
sealed interface ApiSettingsNotice {
    data object TokenCreated : ApiSettingsNotice
    data object TokenUpdated : ApiSettingsNotice
    data object TokenRevoked : ApiSettingsNotice
    data object Copied : ApiSettingsNotice
    data object Offline : ApiSettingsNotice
    data object ActionFailed : ApiSettingsNotice

    /** Whether the notice reports a rejected or failed action. */
    val isProblem: Boolean
        get() = when (this) {
            TokenCreated, TokenUpdated, TokenRevoked, Copied -> false
            Offline, ActionFailed -> true
        }
}

/** What the API & MCP settings screen renders. */
data class ApiSettingsUiState(
    val publicApiEnabled: Boolean = false,
    val mcpEnabled: Boolean = false,
    val serverOrigin: String = "",
    val online: Boolean = true,
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val loadOffline: Boolean = false,
    val loadFailed: Boolean = false,
    val tokens: List<ApiTokenView> = emptyList(),
    val busyId: String? = null,
    val creating: Boolean = false,
    val revealedToken: String? = null,
    val notice: ApiSettingsNotice? = null
)

/**
 * Personal API tokens and MCP connection info for the connected server.
 *
 * Token operations are online-only and never enter the outbox.
 */
@Suppress("TooManyFunctions")
@HiltViewModel
class ApiSettingsViewModel @Inject constructor(
    private val repository: ApiTokensRepository,
    private val networkMonitor: NetworkMonitor,
    private val authStore: EncryptedAuthStore,
    database: DeepReaderDatabase
) : ViewModel() {
    private val _state = MutableStateFlow(ApiSettingsUiState(online = networkMonitor.isOnline.value))
    val state: StateFlow<ApiSettingsUiState> = _state.asStateFlow()

    init {
        observeServerInfo(database)
        observeServerUrl()
        observeConnectivity()
        viewModelScope.launch { refresh() }
    }

    /** Loads the API token list, or reports why it is unavailable. */
    internal suspend fun refresh() {
        if (!networkMonitor.isOnline.value) {
            _state.update {
                it.copy(online = false, loading = false, loadOffline = true, loadFailed = false)
            }
            return
        }
        if (_state.value.loading) return
        _state.update {
            it.copy(online = true, loading = true, loadOffline = false, loadFailed = false)
        }
        try {
            val tokens = repository.list()
            _state.update { it.copy(tokens = tokens, loading = false, loaded = true) }
        } catch (_: ApiError.UnauthorizedError) {
            _state.update { it.copy(loading = false) }
            authStore.clearSession()
        } catch (_: ApiError.OfflineError) {
            _state.update { it.copy(loading = false, loadOffline = true) }
        } catch (_: ApiError) {
            _state.update { it.copy(loading = false, loadFailed = true) }
        }
    }

    /** Creates a new token and stores its one-time plaintext value for reveal. */
    internal suspend fun create(name: String, scope: ApiTokenScope) {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || _state.value.creating) return
        if (!networkMonitor.isOnline.value) {
            _state.update { it.copy(notice = ApiSettingsNotice.Offline) }
            return
        }
        _state.update { it.copy(creating = true) }
        try {
            val created = repository.create(trimmed, scope)
            _state.update {
                it.copy(
                    tokens = listOf(created.item) + it.tokens,
                    revealedToken = created.token,
                    notice = ApiSettingsNotice.TokenCreated
                )
            }
        } catch (_: ApiError.UnauthorizedError) {
            authStore.clearSession()
        } catch (_: ApiError.OfflineError) {
            _state.update { it.copy(notice = ApiSettingsNotice.Offline) }
        } catch (_: ApiError) {
            _state.update { it.copy(notice = ApiSettingsNotice.ActionFailed) }
        } finally {
            _state.update { it.copy(creating = false) }
        }
    }

    /** Updates a token's name and/or scope in place without rotating its secret. */
    internal suspend fun update(id: String, name: String, scope: ApiTokenScope) {
        if (_state.value.busyId != null) return
        val trimmed = name.trim()
        val target = _state.value.tokens.firstOrNull { it.id == id } ?: return
        if (trimmed.isEmpty() || (trimmed == target.name && scope == target.scope)) return
        if (!networkMonitor.isOnline.value) {
            _state.update { it.copy(notice = ApiSettingsNotice.Offline) }
            return
        }
        _state.update { it.copy(busyId = id) }
        try {
            val updated = repository.update(
                id = id,
                name = trimmed.takeIf { it != target.name },
                scope = scope.takeIf { it != target.scope }
            )
            _state.update {
                it.copy(
                    tokens = it.tokens.map { token -> if (token.id == id) updated else token },
                    notice = ApiSettingsNotice.TokenUpdated
                )
            }
        } catch (_: ApiError.UnauthorizedError) {
            authStore.clearSession()
        } catch (_: ApiError.OfflineError) {
            _state.update { it.copy(notice = ApiSettingsNotice.Offline) }
        } catch (_: ApiError) {
            _state.update { it.copy(notice = ApiSettingsNotice.ActionFailed) }
        } finally {
            _state.update { it.copy(busyId = null) }
        }
    }

    /** Revokes one token after the confirmation dialog. */
    internal suspend fun revoke(id: String) {
        if (_state.value.busyId != null) return
        if (!networkMonitor.isOnline.value) {
            _state.update { it.copy(notice = ApiSettingsNotice.Offline) }
            return
        }
        _state.update { it.copy(busyId = id) }
        try {
            repository.revoke(id)
            _state.update {
                it.copy(
                    tokens = it.tokens.filterNot { token -> token.id == id },
                    notice = ApiSettingsNotice.TokenRevoked
                )
            }
        } catch (_: ApiError.UnauthorizedError) {
            authStore.clearSession()
        } catch (_: ApiError.OfflineError) {
            _state.update { it.copy(notice = ApiSettingsNotice.Offline) }
        } catch (_: ApiError) {
            _state.update { it.copy(notice = ApiSettingsNotice.ActionFailed) }
        } finally {
            _state.update { it.copy(busyId = null) }
        }
    }

    fun refreshNow() {
        viewModelScope.launch { refresh() }
    }

    fun createNow(name: String, scope: ApiTokenScope) {
        viewModelScope.launch { create(name, scope) }
    }

    fun updateNow(id: String, name: String, scope: ApiTokenScope) {
        viewModelScope.launch { update(id, name, scope) }
    }

    fun revokeNow(id: String) {
        viewModelScope.launch { revoke(id) }
    }

    fun dismissRevealedToken() {
        _state.update { it.copy(revealedToken = null) }
    }

    fun notifyCopied() {
        _state.update { it.copy(notice = ApiSettingsNotice.Copied) }
    }

    fun dismissNotice() {
        _state.update { it.copy(notice = null) }
    }

    private fun observeServerInfo(database: DeepReaderDatabase) {
        viewModelScope.launch {
            database.syncStateDao().observe().collect { snapshot ->
                val info = snapshot?.serverInfo
                _state.update {
                    it.copy(
                        publicApiEnabled = info?.publicApiEnabled ?: false,
                        mcpEnabled = info?.mcpEnabled ?: false
                    )
                }
            }
        }
    }

    private fun observeServerUrl() {
        viewModelScope.launch {
            authStore.serverUrl.collect { url ->
                _state.update { it.copy(serverOrigin = url.orEmpty().trimEnd('/')) }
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

/** Full MCP endpoint URL for [serverOrigin]. */
internal fun mcpEndpointUrl(serverOrigin: String): String {
    val base = serverOrigin.trim().trimEnd('/')
    return if (base.isEmpty()) "/api/mcp" else "$base/api/mcp"
}

/** Copyable JSON snippet for configuring an HTTP MCP client with a bearer token. */
internal fun mcpConfigJson(serverOrigin: String): String {
    val endpoint = mcpEndpointUrl(serverOrigin)
    return """
        {
          "mcpServers": {
            "deep-reader": {
              "type": "http",
              "url": "$endpoint",
              "headers": {
                "Authorization": "Bearer <YOUR_TOKEN>"
              }
            }
          }
        }
    """.trimIndent()
}

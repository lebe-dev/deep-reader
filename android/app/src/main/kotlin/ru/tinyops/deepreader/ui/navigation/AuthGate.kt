package ru.tinyops.deepreader.ui.navigation

import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.auth.AuthRepository
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.AuthState
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.sync.NetworkMonitor
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.di.ApplicationScope

/** Where the credentials say the app should start. */
enum class AuthDestination {
    /** No server is saved yet. */
    CONNECT,

    /** The saved server has no account yet. */
    SETUP,

    /** The saved server has an account, but this device holds no session. */
    LOGIN,

    /** A session token is stored. */
    LIBRARY
}

/** The navigation guard outcome, [Resolving] while the server is probed. */
sealed interface AuthGateState {
    data object Resolving : AuthGateState

    data class Ready(val destination: AuthDestination) : AuthGateState
}

/**
 * Routes the app between Connect, Setup, Login, and Library from the stored
 * credentials and the selected mode.
 *
 * Local mode opens the library at once, without a network call or a sync run.
 * A stored session boots straight into the library, online or not, and asks the
 * sync engine for a run in the background. Without a session the guard probes
 * the saved server once to tell a first run from a configured server. A `401`
 * clears the session inside the sync engine, so the guard lands on Login and
 * leaves the outbox untouched.
 */
@Singleton
class AuthGate @Inject constructor(
    private val authStore: EncryptedAuthStore,
    private val authRepository: AuthRepository,
    private val syncEngine: SyncEngine,
    private val networkMonitor: NetworkMonitor,
    @param:ApplicationScope private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow<AuthGateState>(AuthGateState.Resolving)
    val state: StateFlow<AuthGateState> = _state.asStateFlow()

    private val started = AtomicBoolean(false)

    /** Starts observing the credentials; repeated calls are no-ops. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            authStore.state
                .distinctUntilChangedBy { Triple(it.mode, it.isAuthenticated, it.serverUrl) }
                .collectLatest { resolve(it) }
        }
    }

    /** Resolves the destination from the current credentials once. */
    suspend fun refresh() = resolve(authStore.snapshot())

    internal suspend fun resolve(auth: AuthState) {
        when (auth.mode) {
            AppMode.LOCAL -> {
                _state.value = AuthGateState.Ready(AuthDestination.LIBRARY)
                return
            }

            AppMode.UNCONFIGURED -> {
                _state.value = AuthGateState.Ready(AuthDestination.CONNECT)
                return
            }

            AppMode.SERVER -> Unit
        }
        if (auth.isAuthenticated) {
            _state.value = AuthGateState.Ready(AuthDestination.LIBRARY)
            requestSync()
            return
        }
        val serverUrl = auth.serverUrl?.takeIf(String::isNotBlank)
        if (serverUrl == null) {
            _state.value = AuthGateState.Ready(AuthDestination.CONNECT)
            return
        }
        _state.value = AuthGateState.Resolving
        _state.value = AuthGateState.Ready(destinationFor(serverUrl))
    }

    /**
     * Asks the sync engine for one run off the main thread.
     *
     * Offline boots skip the call: the foreground and network triggers schedule
     * a run as soon as connectivity returns.
     */
    private fun requestSync() {
        if (!networkMonitor.isOnline.value) return
        scope.launch { syncEngine.sync() }
    }

    private suspend fun destinationFor(serverUrl: String): AuthDestination = try {
        val probe = authRepository.probe(serverUrl)
        // Keep the login form's passkey action in step with the saved server.
        if (authStore.snapshot().passkeyEnabled != probe.passkeyEnabled) {
            authStore.setPasskeyEnabled(probe.passkeyEnabled)
        }
        if (probe.initialized) AuthDestination.LOGIN else AuthDestination.SETUP
    } catch (_: ApiError) {
        // An unreachable server falls back to the password form, which reports
        // the connection problem when the user tries to sign in.
        AuthDestination.LOGIN
    }
}

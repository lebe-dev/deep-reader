package ru.tinyops.deepreader.data.auth

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import ru.tinyops.deepreader.core.model.AuthResponse
import ru.tinyops.deepreader.core.model.LoginRequest
import ru.tinyops.deepreader.core.model.SetupRequest
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.ConfigResult
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.probeServer
import ru.tinyops.deepreader.data.api.safeApiCall
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.prefs.AuthState
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.repo.TranscriptionQueueCleaner
import ru.tinyops.deepreader.data.work.SyncWorkScheduler

/** A server that answered the probe, and what it says about its first-run state. */
data class ServerProbe(
    val serverUrl: String,
    val initialized: Boolean,
    val passkeyEnabled: Boolean
)

/**
 * Server connection and session lifecycle.
 *
 * Failure of [probe], [setup], and [login] surfaces as [ApiError] so the caller
 * can tell a wrong password from an unreachable server.
 */
@Singleton
class AuthRepository @Inject constructor(
    private val api: DeepReaderApi,
    private val authStore: EncryptedAuthStore,
    private val database: DeepReaderDatabase,
    private val devicePrefsStore: DevicePrefsStore,
    private val syncWorkScheduler: SyncWorkScheduler,
    private val transcriptionCleaner: TranscriptionQueueCleaner = TranscriptionQueueCleaner { }
) {
    val state: Flow<AuthState> = authStore.state

    /**
     * Probes [baseUrl] and makes it the saved server.
     *
     * Switching to a different server wipes the local cache, the cursor, and
     * the session, because none of it belongs to the new library.
     */
    suspend fun probe(baseUrl: String): ServerProbe {
        val serverUrl = baseUrl.trim().trimEnd('/')
        val auth = when (val result = api.probeServer(serverUrl)) {
            is ConfigResult.Authenticated -> result.config.auth
            is ConfigResult.Unauthenticated -> result.auth
        }
        saveServerUrl(serverUrl)
        return ServerProbe(
            serverUrl = serverUrl,
            initialized = auth.initialized,
            passkeyEnabled = auth.passkeyEnabled
        )
    }

    /** Creates the first account on the saved server. */
    suspend fun setup(username: String, password: String): AuthState =
        startSession(safeApiCall { api.setup(SetupRequest(username = username, password = password)) })

    /** Signs in to the saved server with a password. */
    suspend fun login(username: String, password: String): AuthState =
        startSession(safeApiCall { api.login(LoginRequest(username = username, password = password)) })

    /** Stores the session a completed passkey ceremony returned. */
    suspend fun storePasskeySession(response: AuthResponse): AuthState = startSession(response)

    /**
     * Signs out locally.
     *
     * The server call is best effort: an offline sign out still drops the
     * session, and the queued writes stay in the outbox for the next login.
     */
    suspend fun logout() {
        try {
            withTimeoutOrNull(LOGOUT_TIMEOUT_MS) {
                safeApiCall { api.logout() }
            }
        } catch (_: ApiError) {
            // The session is cleared below either way.
        }
        authStore.clearSession()
        syncWorkScheduler.cancelPeriodicSync()
    }

    private suspend fun startSession(response: AuthResponse): AuthState {
        authStore.setSession(authToken = response.token, username = response.username)
        devicePrefsStore.setLastLoginUsername(response.username)
        syncWorkScheduler.schedulePeriodicSync()
        syncWorkScheduler.scheduleOutboxDrain()
        return authStore.snapshot()
    }

    private suspend fun saveServerUrl(serverUrl: String) {
        if (authStore.snapshot().serverUrl == serverUrl) return
        authStore.clearAll()
        syncWorkScheduler.cancelAllSyncWork()
        transcriptionCleaner.cancelAllAndClear()
        devicePrefsStore.setLastLoginUsername("")
        withContext(Dispatchers.IO) { database.clearAllTables() }
        authStore.setServerUrl(serverUrl)
    }

    private companion object {
        const val LOGOUT_TIMEOUT_MS = 2_000L
    }
}

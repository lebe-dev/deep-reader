package ru.tinyops.deepreader.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Hardware-backed storage for the session credentials.
 *
 * The file stays outside the Room cache, so clearing the article cache never
 * signs the user out.
 */
@Singleton
class EncryptedAuthStore @Inject constructor(private val dataStore: DataStore<AuthState>) {
    val state: Flow<AuthState> = dataStore.data

    val serverUrl: Flow<String?> = state.map { it.serverUrl }

    val authToken: Flow<String?> = state.map { it.authToken }

    val username: Flow<String?> = state.map { it.username }

    val passkeyEnabled: Flow<Boolean> = state.map { it.passkeyEnabled }

    val isAuthenticated: Flow<Boolean> = state.map { it.isAuthenticated }

    val mode: Flow<AppMode> = state.map { it.mode }

    /** Reads the stored state once, for callers that cannot collect a flow. */
    suspend fun snapshot(): AuthState = dataStore.data.first()

    /** Setting a server URL always marks the install as a server client. */
    suspend fun setServerUrl(url: String) {
        dataStore.updateData { it.copy(serverUrl = url, mode = AppMode.SERVER) }
    }

    /** Switches the operation mode without touching the stored credentials. */
    suspend fun setMode(mode: AppMode) {
        dataStore.updateData { it.copy(mode = mode) }
    }

    /** Enters standalone mode, dropping every server credential in one write. */
    suspend fun enterLocalMode() {
        dataStore.updateData { AuthState(mode = AppMode.LOCAL) }
    }

    /** Enters server mode with a complete session in one write. */
    suspend fun enterServerMode(serverUrl: String, authToken: String, username: String) {
        dataStore.updateData {
            it.copy(
                serverUrl = serverUrl,
                authToken = authToken,
                username = username,
                mode = AppMode.SERVER
            )
        }
    }

    /** Stores a successful login or setup session. */
    suspend fun setSession(authToken: String, username: String) {
        dataStore.updateData { it.copy(authToken = authToken, username = username) }
    }

    suspend fun setPasskeyEnabled(enabled: Boolean) {
        dataStore.updateData { it.copy(passkeyEnabled = enabled) }
    }

    /** Sign out: drops the session token and username, keeping the server URL. */
    suspend fun clearSession() {
        dataStore.updateData { it.copy(authToken = null, username = null) }
    }

    /** Server switch: drops the session, the server URL, the account name, and the mode. */
    suspend fun clearAll() {
        dataStore.updateData { AuthState() }
    }
}

/** Whether the install runs entirely on the device. */
suspend fun EncryptedAuthStore.isLocalMode(): Boolean = snapshot().mode == AppMode.LOCAL

/** Creates the encrypted credential store at [file]. */
fun createEncryptedAuthDataStore(
    file: File,
    cipher: AuthCipher,
    scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
): DataStore<AuthState> = DataStoreFactory.create(
    serializer = EncryptedAuthSerializer(cipher),
    corruptionHandler = ReplaceFileCorruptionHandler { AuthState() },
    scope = scope,
    produceFile = { file }
)

package ru.tinyops.deepreader.data.api

import javax.inject.Inject
import javax.inject.Singleton
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore

/** The credentials the network layer needs for one request. */
data class NetworkSession(
    /** Server origin the user connected, or null before the first connection. */
    val serverUrl: String? = null,
    /** Session bearer token, or null when the user is signed out. */
    val authToken: String? = null
)

/** Supplies the current session to the interceptors. */
interface NetworkSessionProvider {
    suspend fun session(): NetworkSession
}

/** Reads the session from the encrypted credential store. */
@Singleton
class AuthStoreSessionProvider @Inject constructor(
    private val store: EncryptedAuthStore
) : NetworkSessionProvider {
    override suspend fun session(): NetworkSession {
        val state = store.snapshot()
        return NetworkSession(serverUrl = state.serverUrl, authToken = state.authToken)
    }
}

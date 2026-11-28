package ru.tinyops.deepreader.data.local

import javax.inject.Inject
import javax.inject.Singleton
import ru.tinyops.deepreader.core.model.LoginRequest
import ru.tinyops.deepreader.core.model.SetupRequest
import ru.tinyops.deepreader.data.api.ConfigResult
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.probeServer
import ru.tinyops.deepreader.data.api.safeApiCall

/** A candidate server that answered the probe. */
data class CandidateServer(
    val serverUrl: String,
    val initialized: Boolean
)

/** A session acquired from a candidate server, before the install switches to it. */
data class CandidateSession(
    val serverUrl: String,
    val authToken: String,
    val username: String,
    val initialized: Boolean
)

/**
 * Connects a standalone install to a server without touching the stored
 * credentials or the local library.
 *
 * The probe, setup, and login calls target the candidate address explicitly, so
 * a failure leaves the install exactly as it was.
 */
@Singleton
class ServerConnectService @Inject constructor(private val api: DeepReaderApi) {
    /** Probes [serverUrl] and reports whether the server already has an account. */
    suspend fun probe(serverUrl: String): CandidateServer {
        val auth = when (val result = api.probeServer(serverUrl)) {
            is ConfigResult.Authenticated -> result.config.auth
            is ConfigResult.Unauthenticated -> result.auth
        }
        return CandidateServer(serverUrl = serverUrl, initialized = auth.initialized)
    }

    /** Creates the first account on [serverUrl]. */
    suspend fun setup(serverUrl: String, username: String, password: String): CandidateSession {
        val response = safeApiCall { api.setupAt(serverUrl, SetupRequest(username = username, password = password)) }
        return CandidateSession(
            serverUrl = serverUrl,
            authToken = response.token,
            username = response.username,
            initialized = false
        )
    }

    /** Signs in to [serverUrl] with a password. */
    suspend fun login(serverUrl: String, username: String, password: String): CandidateSession {
        val response = safeApiCall { api.loginAt(serverUrl, LoginRequest(username = username, password = password)) }
        return CandidateSession(
            serverUrl = serverUrl,
            authToken = response.token,
            username = response.username,
            initialized = true
        )
    }
}

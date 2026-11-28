package ru.tinyops.deepreader.data.repo

import javax.inject.Inject
import javax.inject.Singleton
import ru.tinyops.deepreader.core.model.PasskeyInfo
import ru.tinyops.deepreader.core.model.PasskeyRenameRequest
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.safeApiCall

/**
 * Passkey management on the server.
 *
 * The credential material never reaches the client, and the WebAuthn ceremonies
 * are live, so these calls always go to the server instead of the outbox.
 */
@Singleton
class PasskeyRepository @Inject constructor(private val api: DeepReaderApi) {
    suspend fun list(): List<PasskeyInfo> = safeApiCall { api.listPasskeys() }

    suspend fun rename(id: String, name: String) =
        safeApiCall { api.renamePasskey(id, PasskeyRenameRequest(name = name)) }

    suspend fun revoke(id: String) = safeApiCall { api.deletePasskey(id) }
}

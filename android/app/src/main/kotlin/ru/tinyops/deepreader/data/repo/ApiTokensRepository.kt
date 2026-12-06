package ru.tinyops.deepreader.data.repo

import javax.inject.Inject
import javax.inject.Singleton
import ru.tinyops.deepreader.core.model.ApiTokenScope
import ru.tinyops.deepreader.core.model.ApiTokenView
import ru.tinyops.deepreader.core.model.CreateApiTokenRequest
import ru.tinyops.deepreader.core.model.CreateApiTokenResponse
import ru.tinyops.deepreader.core.model.UpdateApiTokenRequest
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.safeApiCall

/**
 * Personal API token management on the server.
 *
 * Tokens are scoped to the authenticated session and never cached or queued
 * offline, so every operation goes straight to the server.
 */
@Singleton
class ApiTokensRepository @Inject constructor(private val api: DeepReaderApi) {
    suspend fun list(): List<ApiTokenView> = safeApiCall { api.listApiTokens() }

    suspend fun create(name: String, scope: ApiTokenScope): CreateApiTokenResponse =
        safeApiCall { api.createApiToken(CreateApiTokenRequest(name = name, scope = scope)) }

    suspend fun update(id: String, name: String? = null, scope: ApiTokenScope? = null): ApiTokenView =
        safeApiCall { api.updateApiToken(id, UpdateApiTokenRequest(name = name, scope = scope)) }

    suspend fun revoke(id: String) = safeApiCall { api.deleteApiToken(id) }
}

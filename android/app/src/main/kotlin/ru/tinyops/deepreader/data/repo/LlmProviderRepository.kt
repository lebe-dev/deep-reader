package ru.tinyops.deepreader.data.repo

import javax.inject.Inject
import javax.inject.Singleton
import ru.tinyops.deepreader.core.model.LlmProvider
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.model.LlmProviderUpdateRequest
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.safeApiCall

/**
 * LLM connection profiles.
 *
 * Providers are edited only while online and their API keys never enter the
 * outbox, so these calls go straight to the server.
 */
@Singleton
class LlmProviderRepository @Inject constructor(private val api: DeepReaderApi) {
    suspend fun list(): List<LlmProvider> = safeApiCall { api.listLlmProviders() }.providers

    suspend fun create(request: LlmProviderCreateRequest): LlmProvider = safeApiCall { api.createLlmProvider(request) }

    suspend fun update(id: String, request: LlmProviderUpdateRequest): LlmProvider =
        safeApiCall { api.updateLlmProvider(id, request) }

    suspend fun delete(id: String) = safeApiCall { api.deleteLlmProvider(id) }

    suspend fun activate(id: String) = safeApiCall { api.activateLlmProvider(id) }
}

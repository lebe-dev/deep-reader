package ru.tinyops.deepreader.data.repo

import javax.inject.Inject
import javax.inject.Singleton
import ru.tinyops.deepreader.core.model.LlmProvider
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.model.LlmProviderUpdateRequest
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.safeApiCall
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.StageTarget

/**
 * Model provider profiles, routed by the active processing target.
 *
 * Standalone mode and a server install that processes new content on the
 * device both read and write the on-device profile table, so provider editing
 * works offline. Server processing keeps the calls online-only: keys never
 * enter the outbox, so a queued write could not be replayed safely.
 */
@Singleton
class LlmProviderRepository @Inject constructor(
    private val api: DeepReaderApi,
    private val authStore: EncryptedAuthStore,
    private val devicePrefs: DevicePrefsStore,
    private val localStore: LocalLlmProviderStore
) {
    suspend fun list(): List<LlmProvider> =
        if (isLocal()) localStore.list() else safeApiCall { api.listLlmProviders() }.providers

    suspend fun create(request: LlmProviderCreateRequest): LlmProvider =
        if (isLocal()) localStore.create(request) else safeApiCall { api.createLlmProvider(request) }

    suspend fun update(id: String, request: LlmProviderUpdateRequest): LlmProvider = if (isLocal()) {
        localStore.update(id, request)
    } else {
        safeApiCall { api.updateLlmProvider(id, request) }
    }

    suspend fun delete(id: String) {
        if (isLocal()) localStore.delete(id) else safeApiCall { api.deleteLlmProvider(id) }
    }

    suspend fun activate(id: String) {
        if (isLocal()) localStore.activate(id) else safeApiCall { api.activateLlmProvider(id) }
    }

    private suspend fun isLocal(): Boolean {
        val mode = authStore.snapshot().mode
        return mode == AppMode.LOCAL ||
            (mode == AppMode.SERVER && devicePrefs.current().processTarget == StageTarget.DEVICE)
    }
}

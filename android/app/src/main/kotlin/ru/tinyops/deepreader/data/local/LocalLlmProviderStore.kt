package ru.tinyops.deepreader.data.local

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import ru.tinyops.deepreader.core.ingest.UlidGenerator
import ru.tinyops.deepreader.core.model.DEFAULT_REASONING_EFFORT
import ru.tinyops.deepreader.core.model.LlmProvider
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.model.LlmProviderUpdateRequest
import ru.tinyops.deepreader.data.db.LocalProviderDao
import ru.tinyops.deepreader.data.db.LocalProviderEntity
import ru.tinyops.deepreader.data.nowIsoTimestamp
import ru.tinyops.deepreader.data.prefs.EncryptedProviderSecretsStore
import ru.tinyops.deepreader.data.prefs.maskApiKey

/**
 * A local provider profile together with its decrypted API key.
 *
 * The key is write-only for the UI; [toString] redacts it so the value never
 * reaches a log line or a crash report.
 */
data class LocalProviderWithKey(val provider: LlmProvider, val apiKey: String?) {
    override fun toString(): String = "LocalProviderWithKey(provider=$provider, apiKey=<redacted>)"
}

/**
 * Standalone-mode provider profiles.
 *
 * Non-secret metadata lives in the `local_providers` table and the API keys live
 * in [EncryptedProviderSecretsStore], so listing providers never decrypts a
 * secret and no key is ever written to Room, the outbox, or a backup.
 */
@Singleton
class LocalLlmProviderStore @Inject constructor(
    private val dao: LocalProviderDao,
    private val secrets: EncryptedProviderSecretsStore
) {
    /** All profiles in creation order, as the settings list renders them. */
    fun observeAll(): Flow<List<LlmProvider>> = dao.observeAll().map { rows -> rows.map { it.toModel() } }

    suspend fun list(): List<LlmProvider> = dao.list().map { it.toModel() }

    /** The active profile and its decrypted key, or null when none is configured. */
    suspend fun activeProvider(): LocalProviderWithKey? {
        val entity = dao.getActive() ?: return null
        return LocalProviderWithKey(entity.toModel(), secrets.getKey(entity.id))
    }

    /** The profile [id] and its decrypted key, or null when it does not exist. */
    suspend fun providerWithKey(id: String): LocalProviderWithKey? {
        val entity = dao.getById(id) ?: return null
        return LocalProviderWithKey(entity.toModel(), secrets.getKey(id))
    }

    /**
     * Stores a new profile, activating it when it is the first one.
     *
     * A blank key creates a keyless profile, which local model servers accept.
     */
    suspend fun create(request: LlmProviderCreateRequest): LlmProvider {
        val id = UlidGenerator.next()
        val key = request.apiKey.orEmpty()
        if (key.isNotBlank()) secrets.setKey(id, key)
        val timestamp = nowIsoTimestamp()
        val entity = LocalProviderEntity(
            id = id,
            name = request.name.trim(),
            baseUrl = request.baseUrl.trim(),
            model = request.model.trim(),
            isActive = dao.count() == 0,
            forceJsonObject = request.forceJsonObject,
            reasoningEffort = request.reasoningEffort.trim().ifEmpty { DEFAULT_REASONING_EFFORT },
            hasKey = key.isNotBlank(),
            keyPreview = maskApiKey(key),
            createdAt = timestamp,
            updatedAt = timestamp
        )
        dao.upsert(entity)
        return entity.toModel()
    }

    /**
     * Applies [request] to the profile [id].
     *
     * A null [LlmProviderUpdateRequest.apiKey] keeps the stored secret, an empty
     * string clears it, and a non-blank value replaces it.
     */
    suspend fun update(id: String, request: LlmProviderUpdateRequest): LlmProvider {
        val current = dao.getById(id) ?: throw IllegalArgumentException("Unknown provider: $id")
        val requestedKey = request.apiKey
        val key = when (requestedKey) {
            null -> secrets.getKey(id).orEmpty()
            else -> requestedKey
        }
        when {
            requestedKey == null -> Unit
            requestedKey.isBlank() -> secrets.removeKey(id)
            else -> secrets.setKey(id, requestedKey)
        }
        val updated = current.copy(
            name = request.name.trim(),
            baseUrl = request.baseUrl.trim(),
            model = request.model.trim(),
            forceJsonObject = request.forceJsonObject,
            reasoningEffort = request.reasoningEffort.trim().ifEmpty { DEFAULT_REASONING_EFFORT },
            hasKey = key.isNotBlank(),
            keyPreview = maskApiKey(key),
            updatedAt = nowIsoTimestamp()
        )
        dao.upsert(updated)
        return updated.toModel()
    }

    /**
     * Removes the profile [id] and its stored key.
     *
     * Deleting the active profile promotes the newest remaining one.
     */
    suspend fun delete(id: String) {
        dao.deleteAndPromote(id)
        secrets.removeKey(id)
    }

    /** Makes [id] the only active profile. */
    suspend fun activate(id: String) {
        dao.setActive(id)
    }
}

private fun LocalProviderEntity.toModel(): LlmProvider = LlmProvider(
    id = id,
    name = name,
    baseUrl = baseUrl,
    model = model,
    isActive = isActive,
    forceJsonObject = forceJsonObject,
    reasoningEffort = reasoningEffort,
    hasKey = hasKey,
    keyPreview = keyPreview,
    createdAt = createdAt,
    updatedAt = updatedAt
)

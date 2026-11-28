package ru.tinyops.deepreader.data.prefs

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.ProviderException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import ru.tinyops.deepreader.core.serialization.DeepReaderJson

/**
 * Provider API keys held in the encrypted secret store, keyed by provider id.
 *
 * The key material never leaves this file: provider metadata in Room only keeps
 * [maskApiKey] previews of the stored key.
 */
@Serializable
data class ProviderSecrets(val keysByProviderId: Map<String, String> = emptyMap()) {
    /** Keeps the key material out of logs and crash reports. */
    override fun toString(): String = "ProviderSecrets(providers=${keysByProviderId.size})"
}

/**
 * Serializes [ProviderSecrets] as an AES-GCM ciphertext.
 *
 * Any failure to decrypt or decode is reported as [CorruptionException] so
 * DataStore can reset the file instead of failing every read for the lifetime
 * of the install.
 */
class ProviderSecretsSerializer(private val cipher: AuthCipher) : Serializer<ProviderSecrets> {
    override val defaultValue: ProviderSecrets = ProviderSecrets()

    override suspend fun readFrom(input: InputStream): ProviderSecrets {
        val ciphertext = input.readBytes()
        if (ciphertext.isEmpty()) {
            throw CorruptionException("Stored provider secrets are empty")
        }
        val plaintext = try {
            cipher.decrypt(ciphertext)
        } catch (error: GeneralSecurityException) {
            throw CorruptionException("Stored provider secrets cannot be decrypted", error)
        } catch (error: ProviderException) {
            throw CorruptionException("Stored provider secrets cannot be decrypted", error)
        } catch (error: IOException) {
            throw CorruptionException("Stored provider secrets cannot be decrypted", error)
        } catch (error: IllegalArgumentException) {
            throw CorruptionException("Stored provider secrets cannot be decrypted", error)
        }
        return try {
            DeepReaderJson.decodeFromString(ProviderSecrets.serializer(), plaintext.decodeToString())
        } catch (error: SerializationException) {
            throw CorruptionException("Stored provider secrets cannot be decoded", error)
        }
    }

    override suspend fun writeTo(t: ProviderSecrets, output: OutputStream) {
        val plaintext = DeepReaderJson.encodeToString(t).encodeToByteArray()
        output.write(cipher.encrypt(plaintext))
    }
}

/**
 * Hardware-backed storage for the model provider API keys.
 *
 * The file lives outside Room and outside the backup set, so exporting or
 * clearing the library never carries the keys along.
 */
@Singleton
class EncryptedProviderSecretsStore @Inject constructor(private val dataStore: DataStore<ProviderSecrets>) {
    /** The stored key of [providerId], or null when the provider is keyless. */
    suspend fun getKey(providerId: String): String? = dataStore.data.first().keysByProviderId[providerId]

    suspend fun setKey(providerId: String, apiKey: String) {
        dataStore.updateData { current ->
            current.copy(keysByProviderId = current.keysByProviderId + (providerId to apiKey))
        }
    }

    suspend fun removeKey(providerId: String) {
        dataStore.updateData { current ->
            current.copy(keysByProviderId = current.keysByProviderId - providerId)
        }
    }

    suspend fun clearAll() {
        dataStore.updateData { ProviderSecrets() }
    }
}

/**
 * Display-safe preview of an API key: the first three and the last four
 * characters, or a fixed mask when the key is too short to reveal a prefix.
 */
fun maskApiKey(raw: String): String {
    if (raw.isBlank()) return ""
    if (raw.length < MASKED_KEY_MIN_LENGTH) return "****"
    return raw.take(3) + "..." + raw.takeLast(4)
}

/** Shortest key that keeps a prefix and a suffix without revealing everything. */
private const val MASKED_KEY_MIN_LENGTH = 8

/** Creates the encrypted provider secret store at [file]. */
fun createEncryptedProviderSecretsDataStore(
    file: File,
    cipher: AuthCipher,
    scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
): DataStore<ProviderSecrets> = DataStoreFactory.create(
    serializer = ProviderSecretsSerializer(cipher),
    corruptionHandler = ReplaceFileCorruptionHandler { ProviderSecrets() },
    scope = scope,
    produceFile = { file }
)

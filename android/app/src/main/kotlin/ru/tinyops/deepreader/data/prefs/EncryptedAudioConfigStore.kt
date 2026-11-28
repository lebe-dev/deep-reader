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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerializationException
import ru.tinyops.deepreader.core.serialization.DeepReaderJson

/**
 * Serializes [AudioTranscriptionConfig] as an AES-GCM ciphertext.
 *
 * Any failure to decrypt or decode is reported as [CorruptionException] so
 * DataStore can reset the file instead of failing every read for the lifetime
 * of the install.
 */
class AudioTranscriptionConfigSerializer(
    private val cipher: AuthCipher
) : Serializer<AudioTranscriptionConfig> {
    override val defaultValue: AudioTranscriptionConfig = AudioTranscriptionConfig()

    override suspend fun readFrom(input: InputStream): AudioTranscriptionConfig {
        val ciphertext = input.readBytes()
        if (ciphertext.isEmpty()) {
            throw CorruptionException("Stored audio config is empty")
        }
        val plaintext = try {
            cipher.decrypt(ciphertext)
        } catch (error: GeneralSecurityException) {
            throw CorruptionException("Stored audio config cannot be decrypted", error)
        } catch (error: ProviderException) {
            throw CorruptionException("Stored audio config cannot be decrypted", error)
        } catch (error: IOException) {
            throw CorruptionException("Stored audio config cannot be decrypted", error)
        } catch (error: IllegalArgumentException) {
            throw CorruptionException("Stored audio config cannot be decrypted", error)
        }
        return try {
            DeepReaderJson.decodeFromString(AudioTranscriptionConfig.serializer(), plaintext.decodeToString())
        } catch (error: SerializationException) {
            throw CorruptionException("Stored audio config cannot be decoded", error)
        }
    }

    override suspend fun writeTo(t: AudioTranscriptionConfig, output: OutputStream) {
        val plaintext = DeepReaderJson.encodeToString(t).encodeToByteArray()
        output.write(cipher.encrypt(plaintext))
    }
}

/**
 * Hardware-backed storage for the audio transcription provider settings.
 *
 * The file lives outside Room, so clearing the article cache or signing out
 * keeps the settings, and the config is never synced to the server.
 */
@Singleton
class EncryptedAudioConfigStore @Inject constructor(
    private val dataStore: DataStore<AudioTranscriptionConfig>
) {
    val config: Flow<AudioTranscriptionConfig> = dataStore.data

    /** Reads the stored config once, for callers that cannot collect a flow. */
    suspend fun snapshot(): AudioTranscriptionConfig = dataStore.data.first()

    /** Applies [transform] to the current config in a single write. */
    suspend fun update(transform: (AudioTranscriptionConfig) -> AudioTranscriptionConfig) {
        dataStore.updateData { current -> transform(current) }
    }

    /** Drops the stored key while keeping endpoint, model, and preferences. */
    suspend fun clearApiKey() {
        dataStore.updateData { it.copy(apiKey = "") }
    }
}

/** Creates the encrypted audio config store at [file]. */
fun createEncryptedAudioConfigDataStore(
    file: File,
    cipher: AuthCipher,
    scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
): DataStore<AudioTranscriptionConfig> = DataStoreFactory.create(
    serializer = AudioTranscriptionConfigSerializer(cipher),
    corruptionHandler = ReplaceFileCorruptionHandler { AudioTranscriptionConfig() },
    scope = scope,
    produceFile = { file }
)

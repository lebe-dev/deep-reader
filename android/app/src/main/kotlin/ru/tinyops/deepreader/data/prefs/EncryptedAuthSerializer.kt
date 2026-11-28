package ru.tinyops.deepreader.data.prefs

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.ProviderException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import ru.tinyops.deepreader.core.serialization.DeepReaderJson

/** How this install gets its data. */
@Serializable
enum class AppMode {
    /** No choice made yet on a fresh install. */
    UNCONFIGURED,

    /** Standalone mode: everything runs on the device. */
    LOCAL,

    /** Connected to a Deep Reader server. */
    SERVER
}

/**
 * Credentials held in the encrypted DataStore.
 *
 * [serverUrl] and [passkeyEnabled] survive a sign out so the login screen stays
 * pointed at the configured server; only a server switch clears everything.
 * [mode] records which operation mode the install uses.
 */
@Serializable
data class AuthState(
    val serverUrl: String? = null,
    val authToken: String? = null,
    val username: String? = null,
    val passkeyEnabled: Boolean = false,
    val mode: AppMode = AppMode.UNCONFIGURED
) {
    val isAuthenticated: Boolean get() = !authToken.isNullOrBlank()
}

/**
 * Serializes [AuthState] as an AES-GCM ciphertext.
 *
 * Any failure to decrypt or decode is reported as [CorruptionException] so
 * DataStore's corruption handler can reset the file instead of failing every
 * read for the lifetime of the install.
 */
class EncryptedAuthSerializer(private val cipher: AuthCipher) : Serializer<AuthState> {
    override val defaultValue: AuthState = AuthState()

    override suspend fun readFrom(input: InputStream): AuthState {
        val ciphertext = input.readBytes()
        if (ciphertext.isEmpty()) {
            throw CorruptionException("Stored credentials are empty")
        }
        val plaintext = try {
            cipher.decrypt(ciphertext)
        } catch (error: GeneralSecurityException) {
            throw CorruptionException("Stored credentials cannot be decrypted", error)
        } catch (error: ProviderException) {
            throw CorruptionException("Stored credentials cannot be decrypted", error)
        } catch (error: IOException) {
            throw CorruptionException("Stored credentials cannot be decrypted", error)
        } catch (error: IllegalArgumentException) {
            throw CorruptionException("Stored credentials cannot be decrypted", error)
        }
        return try {
            decodeState(plaintext.decodeToString())
        } catch (error: SerializationException) {
            throw CorruptionException("Stored credentials cannot be decoded", error)
        }
    }

    /**
     * Reads [AuthState] and resolves a payload without an explicit mode.
     *
     * Such a payload carries no choice: a server URL means server mode, and an
     * empty state means an unconfigured install.
     */
    private fun decodeState(text: String): AuthState {
        val payload = DeepReaderJson.parseToJsonElement(text)
        val state = DeepReaderJson.decodeFromJsonElement(AuthState.serializer(), payload)
        if (payload !is JsonObject || payload.containsKey(MODE_FIELD)) return state
        val mode = if (state.serverUrl.isNullOrBlank()) AppMode.UNCONFIGURED else AppMode.SERVER
        return state.copy(mode = mode)
    }

    override suspend fun writeTo(t: AuthState, output: OutputStream) {
        val plaintext = DeepReaderJson.encodeToString(t).encodeToByteArray()
        output.write(cipher.encrypt(plaintext))
    }

    private companion object {
        const val MODE_FIELD = "mode"
    }
}

package ru.tinyops.deepreader.data.prefs

import android.content.Context
import androidx.core.content.edit
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplate
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException

/** Encrypts the credential file before DataStore persists it. */
interface AuthCipher {
    fun encrypt(plaintext: ByteArray): ByteArray

    fun decrypt(ciphertext: ByteArray): ByteArray
}

/**
 * AES-256-GCM through Tink.
 *
 * The primitive is built on first use, so app start never touches the Keystore,
 * and a master key invalidated by the system is replaced on demand.
 *
 * [associatedData] binds the ciphertext to a single store: Tink feeds it into
 * the GCM tag, so a file cannot be decrypted by a store that does not use the
 * same value.
 */
class TinkAuthCipher(
    private val associatedData: ByteArray = CREDENTIALS_ASSOCIATED_DATA,
    private val aeadFactory: () -> Aead
) : AuthCipher {
    private val aead: Aead by lazy(aeadFactory)

    override fun encrypt(plaintext: ByteArray): ByteArray = aead.encrypt(plaintext, associatedData)

    override fun decrypt(ciphertext: ByteArray): ByteArray = aead.decrypt(ciphertext, associatedData)
}

/** Binds the session credentials and provider secrets. */
private val CREDENTIALS_ASSOCIATED_DATA: ByteArray = "deep-reader/credentials/v1".encodeToByteArray()

/** Binds the audio transcription provider settings. */
private val AUDIO_CONFIG_ASSOCIATED_DATA: ByteArray = "deep-reader/audio-config/v1".encodeToByteArray()

/** Builds the production cipher backed by an Android Keystore master key. */
object AuthCiphers {
    private const val KEYSET_NAME = "deep_reader_auth_keyset"
    private const val KEYSET_PREFERENCES = "deep_reader_auth_keyset_prefs"
    private const val MASTER_KEY_ALIAS = "deep_reader_auth_master_key"
    private const val MASTER_KEY_URI = "android-keystore://$MASTER_KEY_ALIAS"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"

    private val lock = Any()

    @Volatile
    private var sharedAead: Aead? = null

    fun androidKeystore(context: Context): AuthCipher = TinkAuthCipher { aead(context.applicationContext) }

    /** Cipher for the audio config store, kept separate from the credentials. */
    fun audioConfig(context: Context): AuthCipher =
        TinkAuthCipher(AUDIO_CONFIG_ASSOCIATED_DATA) { aead(context.applicationContext) }

    private fun aead(context: Context): Aead {
        sharedAead?.let { return it }
        return synchronized(lock) {
            sharedAead?.let { return@synchronized it }
            AeadConfig.register()
            keysetHandle(context)
                .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
                .also { sharedAead = it }
        }
    }

    /**
     * Reads the keyset, rebuilding it when the master key became unusable.
     *
     * A rebuilt keyset cannot decrypt data written with the old one, so the
     * credential DataStore resets itself through its corruption handler.
     */
    private fun keysetHandle(context: Context): KeysetHandle {
        val template = KeyTemplate.createFrom(PredefinedAeadParameters.AES256_GCM)
        return try {
            buildKeysetHandle(context, template)
        } catch (_: GeneralSecurityException) {
            rebuildKeysetHandle(context, template)
        } catch (_: ProviderException) {
            rebuildKeysetHandle(context, template)
        } catch (_: IOException) {
            rebuildKeysetHandle(context, template)
        }
    }

    private fun rebuildKeysetHandle(context: Context, template: KeyTemplate): KeysetHandle {
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
            keyStore.load(null)
            if (keyStore.containsAlias(MASTER_KEY_ALIAS)) {
                keyStore.deleteEntry(MASTER_KEY_ALIAS)
            }
        }
        context.getSharedPreferences(KEYSET_PREFERENCES, Context.MODE_PRIVATE).edit(commit = true) { clear() }
        return buildKeysetHandle(context, template)
    }

    private fun buildKeysetHandle(context: Context, template: KeyTemplate): KeysetHandle =
        AndroidKeysetManager.Builder()
            .withSharedPref(context, KEYSET_NAME, KEYSET_PREFERENCES)
            .withKeyTemplate(template)
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
}

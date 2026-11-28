package ru.tinyops.deepreader.data.prefs

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EncryptedAudioConfigStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var file: File
    private lateinit var cipher: AuthCipher
    private lateinit var scope: CoroutineScope
    private lateinit var store: EncryptedAudioConfigStore

    @Before
    fun setUp() {
        file = File(tempFolder.root, "auth/audio_config.pb")
        file.parentFile?.mkdirs()
        cipher = softwareCipher()
        store = EncryptedAudioConfigStore(newDataStore())
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun defaultConfigPointsAtOpenRouter() = runTest {
        val config = store.snapshot()

        assertEquals(AudioTranscriptionConfig.DEFAULT_BASE_URL, config.baseUrl)
        assertEquals(AudioTranscriptionConfig.DEFAULT_MODEL, config.model)
        assertEquals("", config.apiKey)
        assertEquals(AudioTranscriptionConfig.DEFAULT_LANGUAGE, config.language)
        assertTrue(config.includeTimestamps)
        assertFalse(config.wifiOnly)
        assertFalse(config.isConfigured)
        assertFalse(config.hasKey)
        assertEquals("", config.keyPreview)
    }

    @Test
    fun configRoundTripsAndStaysEncryptedOnDisk() = runTest {
        store.update {
            it.copy(
                baseUrl = "https://api.groq.com/openai/v1",
                model = "whisper-large-v3",
                apiKey = "gsk-secret-1234",
                language = AudioTranscriptionConfig.LANGUAGE_AUTO,
                includeTimestamps = false,
                wifiOnly = true
            )
        }

        val raw = String(file.readBytes(), Charsets.ISO_8859_1)
        assertFalse(raw.contains("gsk-secret-1234"))
        assertFalse(raw.contains("api.groq.com"))

        val loaded = store.snapshot()
        assertEquals("https://api.groq.com/openai/v1", loaded.baseUrl)
        assertEquals("whisper-large-v3", loaded.model)
        assertEquals("gsk-secret-1234", loaded.apiKey)
        assertEquals(AudioTranscriptionConfig.LANGUAGE_AUTO, loaded.language)
        assertFalse(loaded.includeTimestamps)
        assertTrue(loaded.wifiOnly)
    }

    @Test
    fun configSurvivesStoreRecreation() = runTest {
        store.update { it.copy(apiKey = "sk-secret-1234") }

        scope.cancel()
        store = EncryptedAudioConfigStore(newDataStore())

        assertEquals("sk-secret-1234", store.snapshot().apiKey)
    }

    @Test
    fun updateKeepsTheStoredKeyWhenOnlySettingsChange() = runTest {
        store.update { it.copy(apiKey = "sk-secret-1234") }

        store.update { it.copy(model = "whisper-1", wifiOnly = true) }

        val loaded = store.snapshot()
        assertEquals("sk-secret-1234", loaded.apiKey)
        assertEquals("whisper-1", loaded.model)
        assertTrue(loaded.wifiOnly)
    }

    @Test
    fun clearApiKeyDropsOnlyTheKey() = runTest {
        store.update {
            it.copy(
                baseUrl = "https://api.openai.com/v1",
                model = "whisper-1",
                apiKey = "sk-secret-1234"
            )
        }

        store.clearApiKey()

        val loaded = store.snapshot()
        assertEquals("", loaded.apiKey)
        assertFalse(loaded.hasKey)
        assertEquals("", loaded.keyPreview)
        assertEquals("https://api.openai.com/v1", loaded.baseUrl)
        assertEquals("whisper-1", loaded.model)
    }

    @Test
    fun corruptFileIsResetInsteadOfFailingEveryRead() = runTest {
        store.update { it.copy(apiKey = "sk-secret-1234") }

        scope.cancel()
        file.writeBytes(byteArrayOf(0x13, 0x37, 0x00, 0x42))

        store = EncryptedAudioConfigStore(newDataStore())
        assertEquals(AudioTranscriptionConfig(), store.snapshot())

        // The store must stay usable after the reset.
        store.update { it.copy(apiKey = "sk-fresh-9999") }
        assertEquals("sk-fresh-9999", store.snapshot().apiKey)
    }

    @Test
    fun keyPreviewMasksEverythingButTheSuffix() {
        assertEquals("", maskSecret(""))
        assertEquals("", maskSecret("   "))
        assertEquals("\u2022\u2022\u2022\u2022", maskSecret("a"))
        assertEquals("\u2022\u2022\u2022\u2022", maskSecret("1234"))
        assertEquals("\u2022\u2022\u2022\u20222345", maskSecret("12345"))
        assertEquals("\u2022\u2022\u2022\u20221234", maskSecret("gsk-secret-1234"))
    }

    @Test
    fun keyPreviewNeverRevealsTheWholeKey() {
        val config = AudioTranscriptionConfig(apiKey = "sk-secret-1234")

        assertEquals("\u2022\u2022\u2022\u20221234", config.keyPreview)
        assertTrue(config.hasKey)
        assertFalse(config.toString().contains("sk-secret-1234"))
    }

    @Test
    fun presetsCarryProviderDefaults() {
        assertEquals("https://openrouter.ai/api/v1", AudioProviderPreset.OPENROUTER.baseUrl)
        assertEquals("openai/whisper-large-v3", AudioProviderPreset.OPENROUTER.model)
        assertEquals("https://api.openai.com/v1", AudioProviderPreset.OPENAI.baseUrl)
        assertEquals("whisper-1", AudioProviderPreset.OPENAI.model)
        assertEquals("https://api.groq.com/openai/v1", AudioProviderPreset.GROQ.baseUrl)
        assertEquals("whisper-large-v3", AudioProviderPreset.GROQ.model)
    }

    @Test
    fun configWithoutEndpointOrModelIsNotConfigured() {
        assertFalse(AudioTranscriptionConfig(baseUrl = "").isConfigured)
        assertFalse(AudioTranscriptionConfig(model = "  ").isConfigured)
        assertFalse(AudioTranscriptionConfig().isConfigured)
        assertFalse(
            AudioTranscriptionConfig(
                baseUrl = AudioProviderPreset.OPENAI.baseUrl,
                model = AudioProviderPreset.OPENAI.model,
                apiKey = ""
            ).isConfigured
        )
        assertTrue(AudioTranscriptionConfig(apiKey = "sk-openrouter").isConfigured)
        assertTrue(
            AudioTranscriptionConfig(
                baseUrl = "http://192.168.1.5:8000/v1",
                model = "whisper-local",
                apiKey = ""
            ).isConfigured
        )
    }

    @Test
    fun sameAudioOriginComparesSchemeHostAndPort() {
        assertTrue(sameAudioOrigin("https://api.openai.com/v1", "https://api.openai.com/v1/audio/transcriptions"))
        assertFalse(sameAudioOrigin("https://api.openai.com/v1", "https://api.groq.com/openai/v1"))
        assertFalse(sameAudioOrigin("https://api.openai.com/v1", "http://api.openai.com/v1"))
        assertFalse(sameAudioOrigin("http://localhost:8000/v1", "http://localhost:9000/v1"))
        assertFalse(sameAudioOrigin("not-a-url", "https://api.openai.com/v1"))
    }

    @Test
    fun serializerRoundTripsAndRejectsTampering() = runTest {
        val serializer = AudioTranscriptionConfigSerializer(softwareCipher())
        val config = AudioTranscriptionConfig(apiKey = "sk-secret-1234")

        val output = ByteArrayOutputStream()
        serializer.writeTo(config, output)
        val ciphertext = output.toByteArray()

        assertEquals(config, serializer.readFrom(ByteArrayInputStream(ciphertext)))

        ciphertext[ciphertext.lastIndex] = (ciphertext.last().toInt() xor 0x01).toByte()
        assertFailsWith<CorruptionException> { serializer.readFrom(ByteArrayInputStream(ciphertext)) }
    }

    @Test
    fun serializerRejectsEmptyFiles() = runTest {
        val serializer = AudioTranscriptionConfigSerializer(softwareCipher())

        assertFailsWith<CorruptionException> { serializer.readFrom(ByteArrayInputStream(ByteArray(0))) }
    }

    @Test
    fun audioConfigIsNotReadableWithTheCredentialsCipher() = runTest {
        val serializer = AudioTranscriptionConfigSerializer(softwareCipher())
        val output = ByteArrayOutputStream()
        serializer.writeTo(AudioTranscriptionConfig(apiKey = "sk-secret-1234"), output)

        val credentialsSerializer = AudioTranscriptionConfigSerializer(softwareCipher(CREDENTIALS_ASSOCIATED_DATA))

        assertFailsWith<CorruptionException> {
            credentialsSerializer.readFrom(ByteArrayInputStream(output.toByteArray()))
        }
    }

    private fun newDataStore(): DataStore<AudioTranscriptionConfig> {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        return createEncryptedAudioConfigDataStore(file, cipher, scope)
    }

    private fun softwareCipher(associatedData: ByteArray = AUDIO_ASSOCIATED_DATA): AuthCipher {
        AeadConfig.register()
        val handle = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
        return TinkAuthCipher(associatedData) { handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java) }
    }

    private companion object {
        val AUDIO_ASSOCIATED_DATA: ByteArray = "deep-reader/audio-config/v1".encodeToByteArray()

        val CREDENTIALS_ASSOCIATED_DATA: ByteArray = "deep-reader/credentials/v1".encodeToByteArray()
    }
}

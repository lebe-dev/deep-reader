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
import kotlin.test.assertNull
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
class EncryptedProviderSecretsStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var file: File
    private lateinit var cipher: AuthCipher
    private lateinit var scope: CoroutineScope
    private lateinit var store: EncryptedProviderSecretsStore

    @Before
    fun setUp() {
        file = File(tempFolder.root, "auth/provider_secrets.enc")
        file.parentFile?.mkdirs()
        cipher = softwareCipher()
        store = EncryptedProviderSecretsStore(newDataStore())
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun keysRoundTripAndStayEncryptedOnDisk() = runTest {
        store.setKey("p1", "sk-secret-1234")
        store.setKey("p2", "ollama")

        val raw = String(file.readBytes(), Charsets.ISO_8859_1)
        assertFalse(raw.contains("sk-secret-1234"))
        assertFalse(raw.contains("ollama"))

        assertEquals("sk-secret-1234", store.getKey("p1"))
        assertEquals("ollama", store.getKey("p2"))
        assertNull(store.getKey("missing"))
    }

    @Test
    fun removingAndClearingDropTheKeys() = runTest {
        store.setKey("p1", "sk-secret-1234")
        store.setKey("p2", "sk-other-5678")

        store.removeKey("p1")
        assertNull(store.getKey("p1"))
        assertEquals("sk-other-5678", store.getKey("p2"))

        store.clearAll()
        assertNull(store.getKey("p2"))
    }

    @Test
    fun secretsSurviveStoreRecreation() = runTest {
        store.setKey("p1", "sk-secret-1234")

        scope.cancel()
        store = EncryptedProviderSecretsStore(newDataStore())

        assertEquals("sk-secret-1234", store.getKey("p1"))
    }

    @Test
    fun toStringRedactsTheStoredKeys() {
        val secrets = ProviderSecrets(mapOf("p1" to "sk-secret-1234"))

        val text = secrets.toString()

        assertFalse(text.contains("sk-secret-1234"))
        assertFalse(text.contains("p1"))
    }

    @Test
    fun maskApiKeyKeepsAPrefixAndASuffix() {
        assertEquals("", maskApiKey(""))
        assertEquals("", maskApiKey("   "))
        assertEquals("****", maskApiKey("abc"))
        assertEquals("****", maskApiKey("1234567"))
        assertEquals("sk-...1234", maskApiKey("sk-secret-1234"))
        assertEquals("123...5678", maskApiKey("12345678"))
    }

    @Test
    fun corruptFileIsResetInsteadOfFailingEveryRead() = runTest {
        store.setKey("p1", "sk-secret-1234")

        scope.cancel()
        file.writeBytes(byteArrayOf(0x13, 0x37, 0x00, 0x42))

        store = EncryptedProviderSecretsStore(newDataStore())
        assertNull(store.getKey("p1"))
        assertNull(store.getKey("p2"))

        // The store must stay usable after the reset.
        store.setKey("p3", "sk-fresh-9999")
        assertEquals("sk-fresh-9999", store.getKey("p3"))
    }

    @Test
    fun serializerRoundTripsAndRejectsTampering() = runTest {
        val serializer = ProviderSecretsSerializer(softwareCipher())
        val secrets = ProviderSecrets(mapOf("p1" to "sk-secret-1234"))

        val output = ByteArrayOutputStream()
        serializer.writeTo(secrets, output)
        val ciphertext = output.toByteArray()

        assertEquals(secrets, serializer.readFrom(ByteArrayInputStream(ciphertext)))

        ciphertext[ciphertext.lastIndex] = (ciphertext.last().toInt() xor 0x01).toByte()
        assertFailsWith<CorruptionException> { serializer.readFrom(ByteArrayInputStream(ciphertext)) }
    }

    @Test
    fun serializerRejectsEmptyFiles() = runTest {
        val serializer = ProviderSecretsSerializer(softwareCipher())

        assertFailsWith<CorruptionException> { serializer.readFrom(ByteArrayInputStream(ByteArray(0))) }
    }

    private fun newDataStore(): DataStore<ProviderSecrets> {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        return createEncryptedProviderSecretsDataStore(file, cipher, scope)
    }

    private fun softwareCipher(): AuthCipher {
        AeadConfig.register()
        val handle = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
        return TinkAuthCipher { handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java) }
    }
}

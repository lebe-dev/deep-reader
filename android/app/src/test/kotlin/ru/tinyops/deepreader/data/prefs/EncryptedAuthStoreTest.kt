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
import java.security.GeneralSecurityException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Exercises the encrypted store with a software keyset.
 *
 * The Android Keystore master key is not available on the JVM, so the Keystore
 * specific failure path is limited to the corruption reset below.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EncryptedAuthStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var file: File
    private lateinit var cipher: AuthCipher
    private lateinit var scope: CoroutineScope
    private lateinit var store: EncryptedAuthStore

    @Before
    fun setUp() {
        file = File(tempFolder.root, "auth/credentials.bin")
        file.parentFile?.mkdirs()
        cipher = softwareCipher()
        store = EncryptedAuthStore(newDataStore())
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun credentialsRoundTripAndStayEncryptedOnDisk() = runTest {
        store.setServerUrl("https://reader.example")
        store.setSession(authToken = "secret-token", username = "eugene")
        store.setPasskeyEnabled(true)

        val raw = String(file.readBytes(), Charsets.ISO_8859_1)
        assertFalse(raw.contains("secret-token"))
        assertFalse(raw.contains("reader.example"))

        val state = store.snapshot()
        assertEquals("https://reader.example", state.serverUrl)
        assertEquals("secret-token", state.authToken)
        assertEquals("eugene", state.username)
        assertEquals(true, state.passkeyEnabled)
        assertEquals(AppMode.SERVER, state.mode)
    }

    @Test
    fun modePersistsAcrossStoreRecreation() = runTest {
        store.setMode(AppMode.LOCAL)
        assertEquals(AppMode.LOCAL, store.mode.first())

        scope.cancel()
        store = EncryptedAuthStore(newDataStore())

        assertEquals(AppMode.LOCAL, store.snapshot().mode)
    }

    @Test
    fun settingAServerUrlSwitchesToServerMode() = runTest {
        store.setMode(AppMode.LOCAL)

        store.setServerUrl("https://reader.example")

        assertEquals(AppMode.SERVER, store.snapshot().mode)
    }

    @Test
    fun legacyStateWithServerUrlUpgradesToServerMode() = runTest {
        writeEncrypted("""{"serverUrl":"https://reader.example","passkeyEnabled":true}""")

        val state = store.snapshot()

        assertEquals(AppMode.SERVER, state.mode)
        assertEquals("https://reader.example", state.serverUrl)
        assertEquals(true, state.passkeyEnabled)
    }

    @Test
    fun legacyStateWithoutServerUrlStaysUnconfigured() = runTest {
        writeEncrypted("{}")

        assertEquals(AppMode.UNCONFIGURED, store.snapshot().mode)
    }

    @Test
    fun explicitModeFieldWinsOverTheLegacyFallback() = runTest {
        writeEncrypted("""{"serverUrl":"https://reader.example","mode":"LOCAL"}""")

        assertEquals(AppMode.LOCAL, store.snapshot().mode)
    }

    @Test
    fun stateSurvivesStoreRecreation() = runTest {
        store.setServerUrl("https://reader.example")
        store.setSession(authToken = "secret-token", username = "eugene")

        scope.cancel()
        store = EncryptedAuthStore(newDataStore())

        val state = store.snapshot()
        assertEquals("https://reader.example", state.serverUrl)
        assertEquals("secret-token", state.authToken)
    }

    @Test
    fun clearSessionKeepsTheServerUrl() = runTest {
        store.setServerUrl("https://reader.example")
        store.setSession(authToken = "secret-token", username = "eugene")
        store.setPasskeyEnabled(true)

        store.clearSession()

        val state = store.snapshot()
        assertEquals("https://reader.example", state.serverUrl)
        assertNull(state.authToken)
        assertNull(state.username)
        assertEquals(true, state.passkeyEnabled)
        assertEquals(false, state.isAuthenticated)
    }

    @Test
    fun clearAllDropsEverything() = runTest {
        store.setServerUrl("https://reader.example")
        store.setSession(authToken = "secret-token", username = "eugene")
        store.setPasskeyEnabled(true)

        store.clearAll()

        assertEquals(AuthState(), store.snapshot())
    }

    @Test
    fun corruptFileIsResetInsteadOfFailingEveryRead() = runTest {
        store.setServerUrl("https://reader.example")
        store.setSession(authToken = "secret-token", username = "eugene")

        scope.cancel()
        file.writeBytes(byteArrayOf(0x13, 0x37, 0x00, 0x42))

        store = EncryptedAuthStore(newDataStore())
        assertEquals(AuthState(), store.snapshot())

        // The store must stay usable after the reset.
        store.setServerUrl("https://other.example")
        assertEquals("https://other.example", store.snapshot().serverUrl)
    }

    @Test
    fun serializerRoundTripsAndRejectsTampering() = runTest {
        val serializer = EncryptedAuthSerializer(softwareCipher())
        val state = AuthState(
            serverUrl = "https://reader.example",
            authToken = "secret-token",
            username = "eugene",
            passkeyEnabled = true,
            mode = AppMode.LOCAL
        )

        val output = ByteArrayOutputStream()
        serializer.writeTo(state, output)
        val ciphertext = output.toByteArray()

        assertEquals(state, serializer.readFrom(ByteArrayInputStream(ciphertext)))

        ciphertext[ciphertext.lastIndex] = (ciphertext.last().toInt() xor 0x01).toByte()
        assertFailsWith<CorruptionException> { serializer.readFrom(ByteArrayInputStream(ciphertext)) }
    }

    @Test
    fun serializerRejectsEmptyFiles() = runTest {
        val serializer = EncryptedAuthSerializer(softwareCipher())

        assertFailsWith<CorruptionException> { serializer.readFrom(ByteArrayInputStream(ByteArray(0))) }
    }

    private fun writeEncrypted(json: String) {
        file.parentFile?.mkdirs()
        file.writeBytes(cipher.encrypt(json.encodeToByteArray()))
    }

    private fun newDataStore(): DataStore<AuthState> {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        return createEncryptedAuthDataStore(file, cipher, scope)
    }

    @Throws(GeneralSecurityException::class)
    private fun softwareCipher(): AuthCipher {
        AeadConfig.register()
        val handle = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
        return TinkAuthCipher { handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java) }
    }
}

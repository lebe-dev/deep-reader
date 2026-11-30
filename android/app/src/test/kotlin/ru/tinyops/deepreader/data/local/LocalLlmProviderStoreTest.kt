package ru.tinyops.deepreader.data.local

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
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
import ru.tinyops.deepreader.core.model.DEFAULT_REASONING_EFFORT
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.model.LlmProviderUpdateRequest
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.prefs.EncryptedProviderSecretsStore
import ru.tinyops.deepreader.data.prefs.createEncryptedProviderSecretsDataStore
import ru.tinyops.deepreader.data.sync.PassThroughCipher

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalLlmProviderStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: DeepReaderDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var secrets: EncryptedProviderSecretsStore
    private lateinit var store: LocalLlmProviderStore

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            DeepReaderDatabase::class.java
        )
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        secrets = EncryptedProviderSecretsStore(
            createEncryptedProviderSecretsDataStore(File(tempFolder.root, "secrets.enc"), PassThroughCipher, scope)
        )
        store = LocalLlmProviderStore(database.localProviderDao(), secrets)
    }

    @After
    fun tearDown() {
        database.close()
        scope.cancel()
    }

    @Test
    fun theFirstProviderBecomesActiveAndTheNextOneDoesNot() = runTest {
        val first = store.create(createRequest(name = "Local", apiKey = "sk-first-1234"))
        val second = store.create(createRequest(name = "Remote", apiKey = null))

        assertTrue(first.isActive)
        assertFalse(second.isActive)
        assertEquals(26, first.id.length)
        assertTrue(first.hasKey)
        assertEquals("sk-...1234", first.keyPreview)
        assertFalse(second.hasKey)
        assertEquals("", second.keyPreview)
        assertEquals(listOf(first.id, second.id), store.list().map { it.id })
        assertEquals(listOf(first.id, second.id), store.observeAll().first().map { it.id })
    }

    @Test
    fun aKeylessFirstProviderHasNoStoredSecret() = runTest {
        val provider = store.create(createRequest(apiKey = " "))

        assertFalse(provider.hasKey)
        assertNull(secrets.getKey(provider.id))
        assertNull(store.activeProvider()?.apiKey)
    }

    @Test
    fun updateKeepsReplacesAndClearsTheStoredKey() = runTest {
        val provider = store.create(createRequest(apiKey = "sk-original-1234"))

        val kept = store.update(provider.id, updateRequest(name = "Renamed", apiKey = null))
        assertEquals("Renamed", kept.name)
        assertEquals("sk-original-1234", secrets.getKey(provider.id))
        assertEquals("sk-...1234", kept.keyPreview)

        val replaced = store.update(provider.id, updateRequest(apiKey = "sk-replaced-9999"))
        assertEquals("sk-replaced-9999", secrets.getKey(provider.id))
        assertEquals("sk-...9999", replaced.keyPreview)
        assertTrue(replaced.hasKey)

        val cleared = store.update(provider.id, updateRequest(apiKey = ""))
        assertNull(secrets.getKey(provider.id))
        assertFalse(cleared.hasKey)
        assertEquals("", cleared.keyPreview)
    }

    @Test
    fun activateMakesTheOnlyActiveProvider() = runTest {
        val first = store.create(createRequest())
        val second = store.create(createRequest())

        store.activate(second.id)

        val providers = store.list()
        assertFalse(providers.single { it.id == first.id }.isActive)
        assertTrue(providers.single { it.id == second.id }.isActive)
    }

    @Test
    fun activeProviderReturnsTheDecryptedKey() = runTest {
        val provider = store.create(createRequest(apiKey = "sk-active-4321"))

        val active = store.activeProvider()

        assertEquals(provider.id, active?.provider?.id)
        assertEquals("sk-active-4321", active?.apiKey)
        assertFalse(active.toString().contains("sk-active-4321"))
    }

    @Test
    fun deletingTheActiveProviderPromotesTheNewestRemainingOne() = runTest {
        val first = store.create(createRequest(name = "First", apiKey = "sk-first-1234"))
        val second = store.create(createRequest(name = "Second", apiKey = "sk-second-5678"))
        val third = store.create(createRequest(name = "Third", apiKey = "sk-third-9012"))
        store.activate(first.id)

        store.delete(first.id)

        assertNull(secrets.getKey(first.id))
        val provider = store.activeProvider()?.provider
        assertEquals(third.id, provider?.id)
        assertFalse(store.list().single { it.id == second.id }.isActive)
    }

    @Test
    fun deletingAnInactiveProviderLeavesTheActiveOne() = runTest {
        val first = store.create(createRequest(apiKey = "sk-first-1234"))
        val second = store.create(createRequest(apiKey = "sk-second-5678"))

        store.delete(second.id)

        assertEquals(first.id, store.activeProvider()?.provider?.id)
        assertNull(secrets.getKey(second.id))
    }

    @Test
    fun reasoningEffortDefaultsToMediumAndUpdates() = runTest {
        val created = store.create(createRequest())

        assertEquals(DEFAULT_REASONING_EFFORT, created.reasoningEffort)

        val updated = store.update(
            created.id,
            LlmProviderUpdateRequest(
                name = "Local",
                baseUrl = "http://localhost:11434/v1",
                model = "llama3",
                forceJsonObject = false,
                reasoningEffort = "xhigh"
            )
        )

        assertEquals("xhigh", updated.reasoningEffort)
        assertEquals("xhigh", store.activeProvider()?.provider?.reasoningEffort)
    }

    private fun createRequest(name: String = "Local", apiKey: String? = "sk-key-1234"): LlmProviderCreateRequest =
        LlmProviderCreateRequest(
            name = name,
            baseUrl = "http://localhost:11434/v1",
            model = "llama3",
            forceJsonObject = false,
            apiKey = apiKey
        )

    private fun updateRequest(name: String = "Local", apiKey: String? = null): LlmProviderUpdateRequest =
        LlmProviderUpdateRequest(
            name = name,
            baseUrl = "http://localhost:11434/v1",
            model = "llama3",
            forceJsonObject = false,
            apiKey = apiKey
        )
}

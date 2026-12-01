package ru.tinyops.deepreader.data.work

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.core.model.LlmProvider
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.LookupSource
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.PendingTranslationEntity
import ru.tinyops.deepreader.data.db.VocabEntryEntity
import ru.tinyops.deepreader.data.local.ChatCompletionsClient
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.EncryptedProviderSecretsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedAuthDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedProviderSecretsDataStore
import ru.tinyops.deepreader.data.repo.OutboxWriter
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.sync.FakeSyncWorkScheduler
import ru.tinyops.deepreader.data.sync.PassThroughCipher
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryArea
import ru.tinyops.deepreader.telemetry.TelemetryConfig
import ru.tinyops.deepreader.telemetry.TelemetrySink

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalTranslationWorkerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: DeepReaderDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var providerStore: LocalLlmProviderStore
    private lateinit var chat: ChatCompletionsClient
    private lateinit var settings: SettingsRepository
    private lateinit var provider: LlmProvider
    private lateinit var telemetrySink: RecordingTelemetrySink

    private val chatServer = MockWebServer()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, DeepReaderDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        chatServer.start()
        val prefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device_prefs.preferences_pb"), scope)
        )
        val secrets = EncryptedProviderSecretsStore(
            createEncryptedProviderSecretsDataStore(File(tempFolder.root, "secrets.enc"), PassThroughCipher, scope)
        )
        providerStore = LocalLlmProviderStore(database.localProviderDao(), secrets)
        chat = ChatCompletionsClient(providerStore, prefs, OkHttpClient(), DeepReaderJson)
        val auth = EncryptedAuthStore(
            createEncryptedAuthDataStore(File(tempFolder.root, "auth.bin"), PassThroughCipher, scope)
        )
        settings = SettingsRepository(database, OutboxWriter(database, FakeSyncWorkScheduler()), auth)
        telemetrySink = RecordingTelemetrySink()
        runBlocking {
            provider = providerStore.create(
                LlmProviderCreateRequest(
                    name = "Local",
                    baseUrl = chatServer.url("/v1").toString(),
                    model = TEST_MODEL,
                    forceJsonObject = false,
                    apiKey = "sk-test-1234"
                )
            )
        }
    }

    @After
    fun tearDown() {
        database.close()
        scope.cancel()
        chatServer.shutdown()
    }

    @Test
    fun aTranslatedWordIsWrittenToTheSavedEntryAndLeavesTheQueue() = runBlocking {
        chatServer.enqueue(completion(translationAnswer(TRANSLATION, cefrLevel = "B2")))
        insertEntry()
        insertPendingTranslation()

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val entry = requireNotNull(database.vocabDao().getByKey(ENTRY_KEY))
        assertEquals(TRANSLATION, entry.latestTranslation)
        assertEquals("B2", entry.latestCefrLevel)
        assertEquals(2, entry.count)
        assertEquals(0, database.pendingTranslationDao().count())
        assertEquals(1, chatServer.requestCount)
    }

    @Test
    fun aServerErrorKeepsTheRowForARetry() = runBlocking {
        chatServer.enqueue(MockResponse().setResponseCode(503))
        insertEntry()
        insertPendingTranslation()

        assertEquals(ListenableWorker.Result.retry(), worker().doWork())

        assertEquals(1, database.pendingTranslationDao().count())
        assertEquals("", requireNotNull(database.vocabDao().getByKey(ENTRY_KEY)).latestTranslation)
        assertEquals(0, requireNotNull(database.pendingTranslationDao().nextBatch(1).first()).attempts)
    }

    @Test
    fun aMissingProviderKeepsTheRowForARetry() = runBlocking {
        providerStore.delete(provider.id)
        insertEntry()
        insertPendingTranslation()

        assertEquals(ListenableWorker.Result.retry(), worker().doWork())

        assertEquals(1, database.pendingTranslationDao().count())
        assertEquals(0, requireNotNull(database.pendingTranslationDao().nextBatch(1).first()).attempts)
    }

    @Test
    fun aPermanentRejectionIsDroppedAfterThreeAttempts() = runBlocking {
        insertEntry()
        insertPendingTranslation()
        repeat(3) {
            chatServer.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"bad request"}"""))
            assertEquals(ListenableWorker.Result.success(), worker().doWork())
        }

        assertEquals(0, database.pendingTranslationDao().count())
        val entry = requireNotNull(database.vocabDao().getByKey(ENTRY_KEY))
        assertEquals("", entry.latestTranslation)
        assertEquals(2, entry.count)
        assertEquals(3, chatServer.requestCount)
        assertEquals(1, telemetrySink.captures.size)
        assertEquals(TelemetryArea.VOCAB, telemetrySink.captures.single().area)
        assertEquals("word", telemetrySink.captures.single().attributes["kind"])
        assertEquals(3, telemetrySink.captures.single().attributes["attempts"])
    }

    @Test
    fun aBatchOfRejectedRowsDoesNotHideTheTailOfTheQueue() = runBlocking {
        val total = 21
        repeat(total) { index ->
            database.pendingTranslationDao().insert(
                PendingTranslationEntity(
                    entryKey = "word:ru:term$index",
                    kind = LookupKind.WORD,
                    surface = "term$index",
                    lemma = "term$index",
                    context = CONTEXT,
                    createdAt = "2026-01-03T00:00:00Z"
                )
            )
        }
        repeat(total - 1) {
            chatServer.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"bad request"}"""))
        }
        chatServer.enqueue(completion(translationAnswer(TRANSLATION, cefrLevel = "B2")))

        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        val remaining = database.pendingTranslationDao().nextBatchAfter(0, 100)
        assertEquals(total - 1, remaining.size)
        assertTrue(remaining.all { it.attempts == 1 })
        assertTrue(remaining.none { it.entryKey == "word:ru:term20" })
        assertEquals(total, chatServer.requestCount)
    }

    private fun worker(): LocalTranslationWorker = TestListenableWorkerBuilder<LocalTranslationWorker>(
        ApplicationProvider.getApplicationContext()
    )
        .setWorkerFactory(
            object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters
                ): ListenableWorker? = if (workerClassName == LocalTranslationWorker::class.java.name) {
                    LocalTranslationWorker(
                        appContext,
                        workerParameters,
                        database.pendingTranslationDao(),
                        database.vocabDao(),
                        chat,
                        settings,
                        SentryReporter(TELEMETRY_CONFIG, telemetrySink)
                    )
                } else {
                    null
                }
            }
        )
        .build()

    private suspend fun insertEntry() {
        database.vocabDao().upsert(
            VocabEntryEntity(
                entryKey = ENTRY_KEY,
                kind = LookupKind.WORD,
                lemma = "run",
                targetLang = "ru",
                surfaceForms = listOf("running"),
                count = 2,
                firstSeen = "2026-01-01T00:00:00Z",
                lastSeen = "2026-01-02T00:00:00Z",
                latestTranslation = "",
                latestCefrLevel = null,
                latestPhraseType = null,
                latestContext = CONTEXT,
                latestArticleId = "a1",
                latestArticleTitle = "Running late",
                latestSource = LookupSource.MANUAL,
                updatedAt = ""
            )
        )
    }

    private suspend fun insertPendingTranslation() {
        database.pendingTranslationDao().insert(
            PendingTranslationEntity(
                entryKey = ENTRY_KEY,
                kind = LookupKind.WORD,
                surface = "running",
                lemma = "run",
                context = CONTEXT,
                createdAt = "2026-01-03T00:00:00Z"
            )
        )
    }

    private fun translationAnswer(translation: String, cefrLevel: String): String = buildJsonObject {
        put("translation", translation)
        put("cefr_level", cefrLevel)
    }.toString()

    private fun completion(content: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(
            buildJsonObject {
                putJsonArray("choices") {
                    addJsonObject {
                        putJsonObject("message") {
                            put("role", "assistant")
                            put("content", content)
                        }
                    }
                }
                putJsonObject("usage") {
                    put("prompt_tokens", 10)
                    put("completion_tokens", 5)
                    put("total_tokens", 15)
                }
            }.toString()
        )

    private class RecordingTelemetrySink : TelemetrySink {
        data class Capture(
            val area: TelemetryArea,
            val error: Throwable,
            val attributes: Map<String, Any>
        )

        val captures = mutableListOf<Capture>()

        override fun captureException(error: Throwable, area: TelemetryArea, attributes: Map<String, Any>) {
            captures += Capture(area, error, attributes)
        }

        override fun captureMessage(message: String, area: TelemetryArea, attributes: Map<String, Any>) = Unit

        override fun addBreadcrumb(category: String, message: String, data: Map<String, Any>) = Unit
    }

    private companion object {
        const val ENTRY_KEY = "word:ru:run"
        const val TRANSLATION = "бежать"
        const val CONTEXT = "They were running late for the train."
        const val TEST_MODEL = "test-model"

        val TELEMETRY_CONFIG = TelemetryConfig(
            dsn = "https://public@example.invalid/1",
            environment = "test",
            release = "test"
        )
    }
}

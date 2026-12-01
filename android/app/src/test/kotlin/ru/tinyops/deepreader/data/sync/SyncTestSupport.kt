package ru.tinyops.deepreader.data.sync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.api.AuthInterceptor
import ru.tinyops.deepreader.data.api.AuthStoreSessionProvider
import ru.tinyops.deepreader.data.api.BaseUrlInterceptor
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.db.ArticleMetaEntity
import ru.tinyops.deepreader.data.db.ArticlePayloadEntity
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.images.ArticleImageFetcher
import ru.tinyops.deepreader.data.images.ArticleImagePrefetcher
import ru.tinyops.deepreader.data.local.ChatCompletionsClient
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
import ru.tinyops.deepreader.data.prefs.AuthCipher
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.EncryptedProviderSecretsStore
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedAuthDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedProviderSecretsDataStore
import ru.tinyops.deepreader.data.work.LocalPipelineScheduler
import ru.tinyops.deepreader.data.work.SyncWorkScheduler
import ru.tinyops.deepreader.di.NetworkModule
import ru.tinyops.deepreader.telemetry.NoOpTelemetrySink
import ru.tinyops.deepreader.telemetry.SentryOkHttpInterceptor
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryConfig

internal const val TEST_TOKEN = "test-token"

/** Records sync failures instead of sending them anywhere. */
internal class RecordingSyncErrorReporter : SyncErrorReporter {
    data class Capture(val area: String, val error: Throwable, val attributes: Map<String, Any>)

    val captures = mutableListOf<Capture>()

    override fun capture(area: String, error: Throwable, attributes: Map<String, Any>) {
        captures += Capture(area, error, attributes)
    }
}

/** In-memory scheduler double that only counts requests. */
internal class FakeSyncWorkScheduler : SyncWorkScheduler {
    var drainRequests = 0
    var periodicRequests = 0
    var cancellations = 0
    var drainFailure: Throwable? = null

    override fun scheduleOutboxDrain() {
        drainRequests++
        drainFailure?.let { throw it }
    }

    override suspend fun schedulePeriodicSync() {
        periodicRequests++
    }

    override fun cancelPeriodicSync() {
        cancellations++
    }
}

/** Counts on-device pipeline requests without touching WorkManager. */
internal class FakeLocalPipelineScheduler : LocalPipelineScheduler {
    var pipelineRequests = 0
    var continuationRequests = 0
    var translationRequests = 0
    var cancellations = 0

    override val isPipelineRunning = MutableStateFlow(false)

    override fun schedulePipeline() {
        pipelineRequests++
    }

    override fun schedulePipelineContinuation() {
        continuationRequests++
    }

    override fun scheduleTranslation() {
        translationRequests++
    }

    override fun cancelAllLocalWork() {
        cancellations++
    }
}

/**
 * A chat client backed by a throwaway provider store and device preferences.
 *
 * Tests that only exercise server paths never send a completion through it.
 */
internal fun testChatClient(database: DeepReaderDatabase, tempDir: File, scope: CoroutineScope): ChatCompletionsClient {
    val secrets = EncryptedProviderSecretsStore(
        createEncryptedProviderSecretsDataStore(File(tempDir, "chat-secrets.enc"), PassThroughCipher, scope)
    )
    val providers = LocalLlmProviderStore(database.localProviderDao(), secrets)
    val prefs = DevicePrefsStore(
        createDevicePreferencesDataStore(File(tempDir, "chat-device.preferences_pb"), scope)
    )
    return ChatCompletionsClient(providers, prefs, OkHttpClient(), DeepReaderJson)
}

/** Network state the test controls. */
internal class FakeNetworkMonitor(online: Boolean = true, metered: Boolean = false) : NetworkMonitor {
    override val hasNetwork = MutableStateFlow(online)
    override val isOnline: MutableStateFlow<Boolean> = hasNetwork
    override val isMetered = MutableStateFlow(metered)
}

/** Credentials stored as cleartext; the encryption itself has its own tests. */
internal object PassThroughCipher : AuthCipher {
    override fun encrypt(plaintext: ByteArray): ByteArray = plaintext

    override fun decrypt(ciphertext: ByteArray): ByteArray = ciphertext
}

/**
 * One test's server, database, credentials, and engine.
 *
 * The API client is built exactly like production, so request routing and the
 * bearer token come from the same interceptors the app uses.
 */
internal class SyncHarness(tempDir: File) {
    val server = MockWebServer().apply { start() }
    val database: DeepReaderDatabase = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        DeepReaderDatabase::class.java
    )
        .allowMainThreadQueries()
        .build()
    val reporter = RecordingSyncErrorReporter()
    private val authScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    val authStore = EncryptedAuthStore(
        createEncryptedAuthDataStore(File(tempDir, "credentials.bin"), PassThroughCipher, authScope)
    )
    val apiClient: OkHttpClient
    val api: DeepReaderApi
    val scheduler = FakeSyncWorkScheduler()
    val imagePrefetcher = ArticleImagePrefetcher(
        DevicePrefsStore(createDevicePreferencesDataStore(File(tempDir, "device.preferences_pb"), authScope)),
        FakeNetworkMonitor(),
        ArticleImageFetcher { }
    )
    val engine: SyncEngine

    init {
        val sessionProvider = AuthStoreSessionProvider(authStore)
        apiClient = NetworkModule.provideApiOkHttpClient(
            NetworkModule.providePlainOkHttpClient().newBuilder().retryOnConnectionFailure(false).build(),
            BaseUrlInterceptor(sessionProvider),
            AuthInterceptor(sessionProvider),
            SentryOkHttpInterceptor(SentryReporter(TelemetryConfig.disabled(), NoOpTelemetrySink))
        )
        api = NetworkModule.provideDeepReaderApi(apiClient, DeepReaderJson)
        engine = SyncEngine(api, database, authStore, imagePrefetcher, reporter, scheduler)
        runBlocking {
            authStore.setServerUrl(server.url("/").toString().trimEnd('/'))
            authStore.setSession(authToken = TEST_TOKEN, username = "eugene")
        }
    }

    fun close() {
        server.shutdown()
        database.close()
        authScope.cancel()
    }

    fun enqueue(body: String, code: Int = 200) {
        server.enqueue(
            MockResponse()
                .setResponseCode(code)
                .setHeader("Content-Type", "application/json")
                .setBody(body)
        )
    }

    fun enqueueNoContent() {
        server.enqueue(MockResponse().setResponseCode(204))
    }

    fun enqueueDisconnect() {
        server.enqueue(
            MockResponse()
                .setBody("""{"id":"x"}""")
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        )
    }

    /**
     * Pops the next request the server received.
     *
     * The wait is generous because background coroutines hand the call to
     * OkHttp threads: a busy machine can delay the arrival far beyond the few
     * milliseconds the mocked exchange itself takes.
     */
    fun takeRequest(): RecordedRequest = requireNotNull(
        server.takeRequest(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    ) { "no request reached the server" }

    private companion object {
        const val REQUEST_TIMEOUT_SECONDS = 30L
    }
}

/** A complete authenticated config body with the given collections. */
internal fun configJson(
    articles: String = "[]",
    progress: String = "[]",
    collapsed: String = "[]",
    vocab: String = "[]",
    cursor: String = "0001-01-01T00:00:00Z",
    serverTime: String = "2026-07-31T12:00:00Z"
): String = """
    {
      "auth": {"initialized": true, "authenticated": true, "passkey_enabled": true},
      "settings": $CONFIG_SETTINGS,
      "articles": $articles,
      "progress": $progress,
      "markdown_budget": {
        "enabled": true, "daily_limit": 500, "cost_per_article": 1,
        "units_used": 12, "units_remaining": 488, "articles_remaining": 488
      },
      "vocab": $vocab,
      "collapsed": $collapsed,
      "server_info": $CONFIG_SERVER_INFO,
      "sentry": {"dsn": "", "environment": "", "release": "1.2.0-dev"},
      "cursor": "$cursor",
      "server_time": "$serverTime"
    }
""".trimIndent()

/** The anonymous config body: only the auth state and the server clock. */
internal fun anonymousConfigJson(initialized: Boolean = true, serverTime: String = "2026-07-31T12:00:00Z"): String = """
    {
      "auth": {"initialized": $initialized, "authenticated": false, "passkey_enabled": false},
      "sentry": {"dsn": "", "environment": "", "release": ""},
      "server_time": "$serverTime"
    }
""".trimIndent()

internal const val CONFIG_SETTINGS = """
    {
      "cefr_level": "B1", "target_language": "ru", "llm_model": "gpt-4o-mini",
      "min_difficulty_to_highlight": "B2", "markdown_warn_threshold": 5,
      "enrichment_prompt": "", "summary_prompt": "", "normalize_prompt": "", "translate_prompt": "",
      "bot_wall_signatures": "", "chunk_tokens": 400, "font_size": "m", "line_height": "normal",
      "vocab_assist": true, "skip_summary": false, "public_page_ttl_hours": 72,
      "updated_at": "2026-07-30T09:00:00Z"
    }
"""

internal const val CONFIG_SERVER_INFO = """    {
      "http_port": 18080, "database_path": "./data/deep-reader.db", "trust_proxy": false,
      "trusted_proxies": null, "login_max_attempts": 5, "login_attempt_window": "15m0s",
      "login_lockout_duration": "15m0s", "llm_api_base_url": "https://api.example.com/v1",
      "llm_model": "gpt-4o-mini", "llm_max_concurrent": 3, "llm_request_timeout": "2m0s",
      "llm_max_retries": 2, "llm_chunk_tokens": 400, "readability_timeout": "20s",
      "enrichment_version": 3, "enrichment_prompt_default": "e", "summary_prompt_default": "s",
      "normalize_prompt_default": "n", "translate_prompt_default": "t", "bot_wall_signatures_default": "b",
      "markdown_enabled": true, "markdown_base_url": "https://md.example.com", "markdown_timeout": "30s",
      "markdown_daily_limit": 500, "markdown_cost_per_article": 1, "log_level": "info",
      "log_format": "text", "sentry_dsn": "", "sentry_frontend_dsn": "", "sentry_environment": "",
      "version": "1.2.0-dev"
    }
"""

internal fun articleJson(
    id: String,
    status: String = ArticleStatus.FETCHED,
    enrichedAt: String? = null,
    enrichmentVersion: Int = 0,
    pinned: Boolean = false
): String {
    val enrichedLine = if (enrichedAt == null) "" else """"enriched_at": "$enrichedAt","""
    return """
        {
          "id": "$id", "source_url": "https://example.com/$id", "title": "Article $id",
          "author": "", "source_domain": "example.com", "source_type": "article",
          "status": "$status", "pinned": $pinned, "created_at": "2026-07-30T10:00:00Z",
          $enrichedLine
          "enrichment_version": $enrichmentVersion, "token_count": 10,
          "enrichment_coverage": 1, "summary": "", "llm_model": "", "progress_stage": "",
          "public_url": ""
        }
    """.trimIndent()
}

internal fun articlePayloadJson(id: String, enrichmentVersion: Int = 1): String = """
    {
      "id": "$id", "status": "enriched", "title": "Article $id", "author": "", "lang": "en",
      "original_text": "body", "tokens": null, "enrichment_version": $enrichmentVersion,
      "enrichment_coverage": 1
    }
""".trimIndent()

internal fun progressJson(articleId: String, position: Int, isRead: Boolean, updatedAt: String): String = """
    {"article_id": "$articleId", "position": $position, "is_read": $isRead, "updated_at": "$updatedAt"}
""".trimIndent()

internal fun settingsJson(cefrLevel: String = "B1", updatedAt: String = "2026-08-01T00:00:00Z"): String = """
    {
      "cefr_level": "$cefrLevel", "target_language": "ru", "llm_model": "gpt-4o-mini",
      "min_difficulty_to_highlight": "B2", "markdown_warn_threshold": 5,
      "enrichment_prompt": "", "summary_prompt": "", "normalize_prompt": "", "translate_prompt": "",
      "bot_wall_signatures": "", "chunk_tokens": 400, "font_size": "m", "line_height": "normal",
      "vocab_assist": true, "skip_summary": false, "public_page_ttl_hours": 72,
      "updated_at": "$updatedAt"
    }
""".trimIndent()

internal fun collapsedJson(articleId: String, collapsed: List<Int>, updatedAt: String): String = """
    {"article_id": "$articleId", "collapsed": ${collapsed.joinToString(prefix = "[", postfix = "]")},
     "updated_at": "$updatedAt"}
""".trimIndent()

internal fun vocabJson(
    entryKey: String = "word:ru:resilient",
    count: Int = 3,
    translation: String = "устойчивый",
    deletedAt: String? = null,
    updatedAt: String = "2026-07-31T10:00:00Z"
): String {
    val deletion = if (deletedAt == null) "" else """, "deleted_at": "$deletedAt""""
    return """
        {
          "entry_key": "$entryKey", "kind": "word", "lemma": "resilient", "target_lang": "ru",
          "surface_forms": ["resilient"], "count": $count,
          "first_seen": "2026-07-30T10:00:00Z", "last_seen": "2026-07-31T10:00:00Z",
          "latest_translation": "$translation", "latest_context": "context",
          "latest_article_id": "a1", "latest_article_title": "Article", "updated_at": "$updatedAt"
          $deletion
        }
    """.trimIndent()
}

internal fun lookupEventJson(
    id: String,
    entryKey: String = "word:ru:resilient",
    translation: String = "устойчивый",
    source: String? = null
): String {
    val sourceField = if (source == null) "" else """, "source": "$source""""
    return """
        {
          "id": "$id", "entry_key": "$entryKey", "kind": "word", "article_id": "a1",
          "article_title": "Article", "span_start": 0, "span_end": 0, "surface": "resilient",
          "lemma": "resilient", "translation": "$translation", "context": "the resilient fox",
          "occurred_at": "2026-07-31T10:00:00Z"
          $sourceField
        }
    """.trimIndent()
}

internal fun articleMetaEntity(
    id: String,
    status: String = ArticleStatus.FETCHED,
    enrichedAt: String? = null,
    enrichmentVersion: Int = 0,
    pinned: Boolean = false
): ArticleMetaEntity = ArticleMetaEntity(
    id = id,
    sourceUrl = "https://example.com/$id",
    title = "Article $id",
    author = "",
    sourceDomain = "example.com",
    sourceType = "article",
    status = status,
    pinned = pinned,
    createdAt = "2026-07-30T10:00:00Z",
    enrichedAt = enrichedAt,
    enrichmentVersion = enrichmentVersion,
    tokenCount = 10,
    enrichmentCoverage = 1.0,
    summary = "",
    llmModel = "",
    progressStage = "",
    error = "",
    publicUrl = ""
)

internal fun articlePayloadEntity(
    id: String,
    syncedUpdatedAt: String = "",
    enrichmentVersion: Int = 1
): ArticlePayloadEntity = ArticlePayloadEntity(
    id = id,
    status = ArticleStatus.ENRICHED,
    title = "Article $id",
    author = "",
    lang = "en",
    originalText = "body",
    contentFormat = "plain",
    sourceType = "article",
    summary = "",
    tokens = emptyList(),
    enrichment = null,
    enrichmentVersion = enrichmentVersion,
    enrichmentCoverage = 1.0,
    llmModel = "",
    progressStage = "",
    syncedUpdatedAt = syncedUpdatedAt
)

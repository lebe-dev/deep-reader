package ru.tinyops.deepreader.data.log

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.tinyops.deepreader.core.model.ServerInfo
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.data.prefs.DevicePrefs

/**
 * Non-secret configuration snapshot attached to the shared log archive.
 *
 * The shape deliberately omits the session token, the account name, provider
 * keys, and the server database path and Sentry DSNs.
 */
@Serializable
data class AppConfigDump(
    @SerialName("generated_at") val generatedAt: String,
    val app: AppBuildConfig,
    val device: AppDeviceConfig,
    val account: AppAccountConfig,
    val settings: Settings? = null,
    @SerialName("device_prefs") val devicePrefs: AppDevicePrefsConfig,
    val server: AppServerConfig? = null,
    @SerialName("last_synced_at") val lastSyncedAt: String? = null
)

@Serializable
data class AppBuildConfig(
    @SerialName("application_id") val applicationId: String,
    @SerialName("version_name") val versionName: String,
    @SerialName("version_code") val versionCode: Int,
    val debug: Boolean
)

@Serializable
data class AppDeviceConfig(
    val manufacturer: String,
    val model: String,
    val device: String,
    val product: String,
    @SerialName("android_release") val androidRelease: String,
    @SerialName("sdk_int") val sdkInt: Int,
    val locale: String,
    val timezone: String
)

@Serializable
data class AppAccountConfig(
    val mode: String,
    @SerialName("server_url") val serverUrl: String? = null,
    val authenticated: Boolean,
    @SerialName("passkey_enabled") val passkeyEnabled: Boolean
)

@Serializable
data class AppDevicePrefsConfig(
    @SerialName("reader_theme") val readerTheme: String,
    @SerialName("reader_font") val readerFont: String,
    @SerialName("reader_width") val readerWidth: String,
    @SerialName("show_reader_marks") val showReaderMarks: Boolean,
    @SerialName("background_sync_interval_minutes") val backgroundSyncIntervalMinutes: Int,
    @SerialName("prefetch_images") val prefetchImages: Boolean,
    @SerialName("prefetch_images_wifi_only") val prefetchImagesWifiOnly: Boolean,
    @SerialName("send_error_reports") val sendErrorReports: Boolean,
    @SerialName("app_log_enabled") val appLogEnabled: Boolean,
    @SerialName("app_log_level") val appLogLevel: String,
    @SerialName("local_markdown_new_enabled") val localMarkdownNewEnabled: Boolean,
    @SerialName("local_markdown_base_url") val localMarkdownBaseUrl: String,
    @SerialName("local_markdown_daily_limit") val localMarkdownDailyLimit: Int,
    @SerialName("local_normalize_enabled") val localNormalizeEnabled: Boolean,
    @SerialName("local_chunk_tokens_default") val localChunkTokensDefault: Int,
    @SerialName("local_max_retries") val localMaxRetries: Int,
    @SerialName("local_request_timeout_seconds") val localRequestTimeoutSeconds: Int
)

/** Server snapshot with secrets and filesystem paths removed. */
@Serializable
data class AppServerConfig(
    val version: String,
    @SerialName("http_port") val httpPort: Int,
    @SerialName("trust_proxy") val trustProxy: Boolean,
    @SerialName("trusted_proxies") val trustedProxies: List<String>,
    @SerialName("login_max_attempts") val loginMaxAttempts: Int,
    @SerialName("login_attempt_window") val loginAttemptWindow: String,
    @SerialName("login_lockout_duration") val loginLockoutDuration: String,
    @SerialName("llm_api_base_url") val llmApiBaseUrl: String,
    @SerialName("llm_model") val llmModel: String,
    @SerialName("llm_max_concurrent") val llmMaxConcurrent: Int,
    @SerialName("llm_request_timeout") val llmRequestTimeout: String,
    @SerialName("llm_max_retries") val llmMaxRetries: Int,
    @SerialName("llm_chunk_tokens") val llmChunkTokens: Int,
    @SerialName("readability_timeout") val readabilityTimeout: String,
    @SerialName("enrichment_version") val enrichmentVersion: Int,
    @SerialName("markdown_enabled") val markdownEnabled: Boolean,
    @SerialName("markdown_base_url") val markdownBaseUrl: String,
    @SerialName("markdown_timeout") val markdownTimeout: String,
    @SerialName("markdown_daily_limit") val markdownDailyLimit: Int,
    @SerialName("markdown_cost_per_article") val markdownCostPerArticle: Int,
    @SerialName("log_level") val logLevel: String,
    @SerialName("log_format") val logFormat: String,
    @SerialName("sentry_environment") val sentryEnvironment: String
)

internal fun DevicePrefs.toConfig(): AppDevicePrefsConfig = AppDevicePrefsConfig(
    readerTheme = readerTheme.name,
    readerFont = readerFont.name,
    readerWidth = readerWidth.name,
    showReaderMarks = showReaderMarks,
    backgroundSyncIntervalMinutes = backgroundSyncIntervalMinutes,
    prefetchImages = prefetchImages,
    prefetchImagesWifiOnly = prefetchImagesWifiOnly,
    sendErrorReports = sendErrorReports,
    appLogEnabled = appLogEnabled,
    appLogLevel = appLogLevel.name,
    localMarkdownNewEnabled = localMarkdownNewEnabled,
    localMarkdownBaseUrl = localMarkdownBaseUrl,
    localMarkdownDailyLimit = localMarkdownDailyLimit,
    localNormalizeEnabled = localNormalizeEnabled,
    localChunkTokensDefault = localChunkTokensDefault,
    localMaxRetries = localMaxRetries,
    localRequestTimeoutSeconds = localRequestTimeoutSeconds
)

internal fun ServerInfo.toConfig(): AppServerConfig = AppServerConfig(
    version = version,
    httpPort = httpPort,
    trustProxy = trustProxy,
    trustedProxies = trustedProxies,
    loginMaxAttempts = loginMaxAttempts,
    loginAttemptWindow = loginAttemptWindow,
    loginLockoutDuration = loginLockoutDuration,
    llmApiBaseUrl = llmApiBaseUrl,
    llmModel = llmModel,
    llmMaxConcurrent = llmMaxConcurrent,
    llmRequestTimeout = llmRequestTimeout,
    llmMaxRetries = llmMaxRetries,
    llmChunkTokens = llmChunkTokens,
    readabilityTimeout = readabilityTimeout,
    enrichmentVersion = enrichmentVersion,
    markdownEnabled = markdownEnabled,
    markdownBaseUrl = markdownBaseUrl,
    markdownTimeout = markdownTimeout,
    markdownDailyLimit = markdownDailyLimit,
    markdownCostPerArticle = markdownCostPerArticle,
    logLevel = logLevel,
    logFormat = logFormat,
    sentryEnvironment = sentryEnvironment
)

/** Drops credentials, query, and fragment from a configured server address. */
internal fun sanitizeServerUrl(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val url = raw.trim().toHttpUrlOrNull() ?: return "[invalid server url]"
    return url.newBuilder()
        .username("")
        .password("")
        .query(null)
        .fragment(null)
        .build()
        .toString()
        .trimEnd('/')
}

package ru.tinyops.deepreader.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.log.LogLevel

/** Reading palette selected on this device. */
enum class ReaderTheme { LIGHT, SEPIA, DARK, SKY_CASTLE }

/** Bundled reader typeface selected on this device. */
enum class ReaderFont { PT_SERIF, LIBRE_BASKERVILLE, MERRIWEATHER, ATKINSON_HYPERLEGIBLE }

/** Reading column width selected on this device. */
enum class ReaderWidth { NARROW, MEDIUM, WIDE }

/** Vehicle motion cues overlay mode selected on this device. */
enum class MotionCuesMode { AUTOMATIC, ON, OFF }

/** Where one ingestion stage runs while connected to a server. */
enum class StageTarget { SERVER, DEVICE }

/**
 * Device-local preferences.
 *
 * Everything here is device scoped; synced reading and appearance settings live
 * in the server settings snapshot instead.
 */
data class DevicePrefs(
    val readerTheme: ReaderTheme = ReaderTheme.LIGHT,
    val readerFont: ReaderFont = ReaderFont.PT_SERIF,
    val readerWidth: ReaderWidth = ReaderWidth.MEDIUM,
    val motionCuesMode: MotionCuesMode = MotionCuesMode.AUTOMATIC,
    val showReaderMarks: Boolean = true,
    val lastLoginUsername: String = "",
    val backgroundSyncIntervalMinutes: Int = DEFAULT_BACKGROUND_SYNC_INTERVAL_MINUTES,
    val prefetchImages: Boolean = true,
    val prefetchImagesWifiOnly: Boolean = false,
    /** Explicit consent to send redacted crash reports; off until the user opts in. */
    val sendErrorReports: Boolean = false,
    /** Whether the settings page shows the application log and offers sharing. */
    val appLogEnabled: Boolean = false,
    /** Severity filter of the application log viewer. */
    val appLogLevel: LogLevel = LogLevel.INFO,
    /** Who extracts a new link in server mode: the server or this device. */
    val downloadTarget: StageTarget = StageTarget.SERVER,
    /** Who normalizes, summarizes, and translates new content in server mode. */
    val processTarget: StageTarget = StageTarget.SERVER,
    val localMarkdownNewEnabled: Boolean = true,
    val localMarkdownBaseUrl: String = DEFAULT_LOCAL_MARKDOWN_BASE_URL,
    val localMarkdownDailyLimit: Int = DEFAULT_LOCAL_MARKDOWN_DAILY_LIMIT,
    val localNormalizeEnabled: Boolean = true,
    val localChunkTokensDefault: Int = DEFAULT_LOCAL_CHUNK_TOKENS,
    val localMaxRetries: Int = DEFAULT_LOCAL_MAX_RETRIES,
    val localRequestTimeoutSeconds: Int = DEFAULT_LOCAL_REQUEST_TIMEOUT_SECONDS
) {
    companion object {
        const val DEFAULT_BACKGROUND_SYNC_INTERVAL_MINUTES: Int = 30
        const val DEFAULT_LOCAL_MARKDOWN_BASE_URL: String = "https://markdown.new"
        const val DEFAULT_LOCAL_MARKDOWN_DAILY_LIMIT: Int = 500
        const val DEFAULT_LOCAL_CHUNK_TOKENS: Int = 400
        const val DEFAULT_LOCAL_MAX_RETRIES: Int = 3
        const val DEFAULT_LOCAL_REQUEST_TIMEOUT_SECONDS: Int = 120
    }
}

/** Preferences DataStore for device-local reader and app state. */
@Suppress("TooManyFunctions")
@Singleton
class DevicePrefsStore @Inject constructor(private val dataStore: DataStore<Preferences>) {
    private val readablePrefs = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }

    val prefs: Flow<DevicePrefs> = readablePrefs.map { it.toDevicePrefs() }

    private val searchHistoryLock = Mutex()
    private val unsavedSearches = MutableStateFlow<List<String>?>(null)

    val recentLibrarySearches: Flow<List<String>> = combine(readablePrefs, unsavedSearches) { prefs, unsaved ->
        unsaved ?: decodeSearchHistory(prefs[Keys.LIBRARY_SEARCH_HISTORY])
    }

    suspend fun recordLibrarySearch(value: String) {
        val query = value.trim()
        if (query.isEmpty()) return
        searchHistoryLock.withLock {
            var previous = unsavedSearches.value
            try {
                dataStore.edit { prefs ->
                    val history = previous ?: decodeSearchHistory(prefs[Keys.LIBRARY_SEARCH_HISTORY])
                    previous = history
                    prefs[Keys.LIBRARY_SEARCH_HISTORY] = DeepReaderJson.encodeToString(
                        (listOf(query) + history).take(SEARCH_HISTORY_LIMIT)
                    )
                }
                unsavedSearches.value = null
            } catch (_: IOException) {
                unsavedSearches.value = (listOf(query) + previous.orEmpty()).take(SEARCH_HISTORY_LIMIT)
            }
        }
    }

    private fun decodeSearchHistory(stored: String?): List<String> = try {
        stored?.let { DeepReaderJson.decodeFromString<List<String>>(it) }
            .orEmpty().filter { it.isNotBlank() }.take(SEARCH_HISTORY_LIMIT)
    } catch (_: SerializationException) {
        emptyList()
    }

    /** Reads the current preferences once, for callers that cannot collect a flow. */
    suspend fun current(): DevicePrefs = prefs.first()

    suspend fun setReaderTheme(theme: ReaderTheme) {
        dataStore.edit { it[Keys.READER_THEME] = theme.name }
    }

    suspend fun setReaderFont(font: ReaderFont) {
        dataStore.edit { it[Keys.READER_FONT] = font.name }
    }

    suspend fun setReaderWidth(width: ReaderWidth) {
        dataStore.edit { it[Keys.READER_WIDTH] = width.name }
    }

    suspend fun setMotionCuesMode(mode: MotionCuesMode) {
        dataStore.edit { it[Keys.MOTION_CUES_MODE] = mode.name }
    }

    suspend fun setShowReaderMarks(enabled: Boolean) {
        dataStore.edit { it[Keys.SHOW_READER_MARKS] = enabled }
    }

    suspend fun setLastLoginUsername(username: String) {
        dataStore.edit { it[Keys.LAST_LOGIN_USERNAME] = username }
    }

    /** Interval in minutes, matching the WorkManager periodic minimum of 15. */
    suspend fun setBackgroundSyncIntervalMinutes(minutes: Int) {
        dataStore.edit { it[Keys.BACKGROUND_SYNC_INTERVAL_MINUTES] = minutes }
    }

    /** Enables background image prefetching for Markdown articles. */
    suspend fun setPrefetchImages(enabled: Boolean) {
        dataStore.edit { it[Keys.PREFETCH_IMAGES] = enabled }
    }

    /** Restricts image prefetching to unmetered networks. */
    suspend fun setPrefetchImagesWifiOnly(wifiOnly: Boolean) {
        dataStore.edit { it[Keys.PREFETCH_IMAGES_WIFI_ONLY] = wifiOnly }
    }

    /** Stores the user's consent for sending redacted crash reports. */
    suspend fun setSendErrorReports(enabled: Boolean) {
        dataStore.edit { it[Keys.SEND_ERROR_REPORTS] = enabled }
    }

    /** Reveals or hides the application log viewer. */
    suspend fun setAppLogEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.APP_LOG_ENABLED] = enabled }
    }

    /** Remembers the severity filter of the application log viewer. */
    suspend fun setAppLogLevel(level: LogLevel) {
        dataStore.edit { it[Keys.APP_LOG_LEVEL] = level.name }
    }

    /** Chooses who extracts new links while connected to a server. */
    suspend fun setDownloadTarget(target: StageTarget) {
        dataStore.edit { it[Keys.DOWNLOAD_TARGET] = target.name }
    }

    /** Chooses who processes new content while connected to a server. */
    suspend fun setProcessTarget(target: StageTarget) {
        dataStore.edit { it[Keys.PROCESS_TARGET] = target.name }
    }

    /** Enables the markdown.new fallback used by the on-device pipeline. */
    suspend fun setLocalMarkdownNewEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.LOCAL_MARKDOWN_NEW_ENABLED] = enabled }
    }

    suspend fun setLocalMarkdownBaseUrl(baseUrl: String) {
        dataStore.edit { it[Keys.LOCAL_MARKDOWN_BASE_URL] = baseUrl }
    }

    suspend fun setLocalMarkdownDailyLimit(limit: Int) {
        dataStore.edit { it[Keys.LOCAL_MARKDOWN_DAILY_LIMIT] = limit }
    }

    suspend fun setLocalNormalizeEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.LOCAL_NORMALIZE_ENABLED] = enabled }
    }

    /** Chunk size used on device when the synced settings leave it at zero. */
    suspend fun setLocalChunkTokensDefault(tokens: Int) {
        dataStore.edit { it[Keys.LOCAL_CHUNK_TOKENS_DEFAULT] = tokens }
    }

    suspend fun setLocalMaxRetries(retries: Int) {
        dataStore.edit { it[Keys.LOCAL_MAX_RETRIES] = retries }
    }

    suspend fun setLocalRequestTimeoutSeconds(seconds: Int) {
        dataStore.edit { it[Keys.LOCAL_REQUEST_TIMEOUT_SECONDS] = seconds }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun Preferences.toDevicePrefs(): DevicePrefs = DevicePrefs(
        readerTheme = this[Keys.READER_THEME].toReaderTheme(),
        readerFont = this[Keys.READER_FONT].toReaderFont(),
        readerWidth = this[Keys.READER_WIDTH].toReaderWidth(),
        motionCuesMode = this[Keys.MOTION_CUES_MODE].toMotionCuesMode(),
        showReaderMarks = this[Keys.SHOW_READER_MARKS] ?: true,
        lastLoginUsername = this[Keys.LAST_LOGIN_USERNAME] ?: "",
        backgroundSyncIntervalMinutes = this[Keys.BACKGROUND_SYNC_INTERVAL_MINUTES]
            ?: DevicePrefs.DEFAULT_BACKGROUND_SYNC_INTERVAL_MINUTES,
        prefetchImages = this[Keys.PREFETCH_IMAGES] ?: true,
        prefetchImagesWifiOnly = this[Keys.PREFETCH_IMAGES_WIFI_ONLY] ?: false,
        sendErrorReports = this[Keys.SEND_ERROR_REPORTS] ?: false,
        appLogEnabled = this[Keys.APP_LOG_ENABLED] ?: false,
        appLogLevel = this[Keys.APP_LOG_LEVEL].toLogLevel(),
        downloadTarget = this[Keys.DOWNLOAD_TARGET].toStageTarget(StageTarget.SERVER),
        processTarget = this[Keys.PROCESS_TARGET].toStageTarget(StageTarget.SERVER),
        localMarkdownNewEnabled = this[Keys.LOCAL_MARKDOWN_NEW_ENABLED] ?: true,
        localMarkdownBaseUrl = this[Keys.LOCAL_MARKDOWN_BASE_URL]
            ?: DevicePrefs.DEFAULT_LOCAL_MARKDOWN_BASE_URL,
        localMarkdownDailyLimit = this[Keys.LOCAL_MARKDOWN_DAILY_LIMIT]
            ?: DevicePrefs.DEFAULT_LOCAL_MARKDOWN_DAILY_LIMIT,
        localNormalizeEnabled = this[Keys.LOCAL_NORMALIZE_ENABLED] ?: true,
        localChunkTokensDefault = this[Keys.LOCAL_CHUNK_TOKENS_DEFAULT]
            ?: DevicePrefs.DEFAULT_LOCAL_CHUNK_TOKENS,
        localMaxRetries = this[Keys.LOCAL_MAX_RETRIES] ?: DevicePrefs.DEFAULT_LOCAL_MAX_RETRIES,
        localRequestTimeoutSeconds = this[Keys.LOCAL_REQUEST_TIMEOUT_SECONDS]
            ?: DevicePrefs.DEFAULT_LOCAL_REQUEST_TIMEOUT_SECONDS
    )

    private object Keys {
        val LIBRARY_SEARCH_HISTORY = stringPreferencesKey("library_search_history")
        val READER_THEME = stringPreferencesKey("reader_theme")
        val READER_FONT = stringPreferencesKey("reader_font")
        val READER_WIDTH = stringPreferencesKey("reader_width")
        val MOTION_CUES_MODE = stringPreferencesKey("motion_cues_mode")
        val SHOW_READER_MARKS = booleanPreferencesKey("show_reader_marks")
        val LAST_LOGIN_USERNAME = stringPreferencesKey("last_login_username")
        val BACKGROUND_SYNC_INTERVAL_MINUTES = intPreferencesKey("background_sync_interval_minutes")
        val PREFETCH_IMAGES = booleanPreferencesKey("prefetch_images")
        val PREFETCH_IMAGES_WIFI_ONLY = booleanPreferencesKey("prefetch_images_wifi_only")
        val SEND_ERROR_REPORTS = booleanPreferencesKey("send_error_reports")
        val APP_LOG_ENABLED = booleanPreferencesKey("app_log_enabled")
        val APP_LOG_LEVEL = stringPreferencesKey("app_log_level")
        val DOWNLOAD_TARGET = stringPreferencesKey("download_target")
        val PROCESS_TARGET = stringPreferencesKey("process_target")
        val LOCAL_MARKDOWN_NEW_ENABLED = booleanPreferencesKey("local_markdown_new_enabled")
        val LOCAL_MARKDOWN_BASE_URL = stringPreferencesKey("local_markdown_base_url")
        val LOCAL_MARKDOWN_DAILY_LIMIT = intPreferencesKey("local_markdown_daily_limit")
        val LOCAL_NORMALIZE_ENABLED = booleanPreferencesKey("local_normalize_enabled")
        val LOCAL_CHUNK_TOKENS_DEFAULT = intPreferencesKey("local_chunk_tokens_default")
        val LOCAL_MAX_RETRIES = intPreferencesKey("local_max_retries")
        val LOCAL_REQUEST_TIMEOUT_SECONDS = intPreferencesKey("local_request_timeout_seconds")
    }

    private companion object {
        const val SEARCH_HISTORY_LIMIT = 3
    }
}

private fun String?.toReaderTheme(): ReaderTheme =
    ReaderTheme.entries.firstOrNull { it.name == this } ?: ReaderTheme.LIGHT

private fun String?.toReaderFont(): ReaderFont =
    ReaderFont.entries.firstOrNull { it.name == this } ?: ReaderFont.PT_SERIF

private fun String?.toReaderWidth(): ReaderWidth =
    ReaderWidth.entries.firstOrNull { it.name == this } ?: ReaderWidth.MEDIUM

private fun String?.toMotionCuesMode(): MotionCuesMode =
    MotionCuesMode.entries.firstOrNull { it.name == this } ?: MotionCuesMode.AUTOMATIC

private fun String?.toLogLevel(): LogLevel = LogLevel.entries.firstOrNull { it.name == this } ?: LogLevel.INFO

private fun String?.toStageTarget(fallback: StageTarget): StageTarget =
    StageTarget.entries.firstOrNull { it.name == this } ?: fallback

/** Creates the device preferences store at [file]. */
fun createDevicePreferencesDataStore(
    file: File,
    scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
): DataStore<Preferences> = PreferenceDataStoreFactory.create(
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
    scope = scope,
    produceFile = { file }
)

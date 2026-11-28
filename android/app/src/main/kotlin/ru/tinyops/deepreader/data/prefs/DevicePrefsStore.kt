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
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Reading palette selected on this device. */
enum class ReaderTheme { LIGHT, SEPIA, DARK }

/** Bundled reader typeface selected on this device. */
enum class ReaderFont { PT_SERIF, LIBRE_BASKERVILLE, MERRIWEATHER, ATKINSON_HYPERLEGIBLE }

/** Reading column width selected on this device. */
enum class ReaderWidth { NARROW, MEDIUM, WIDE }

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
    val showReaderMarks: Boolean = true,
    val legendDismissed: Boolean = false,
    val lastLoginUsername: String = "",
    val backgroundSyncIntervalMinutes: Int = DEFAULT_BACKGROUND_SYNC_INTERVAL_MINUTES,
    val prefetchImages: Boolean = true,
    val prefetchImagesWifiOnly: Boolean = false
) {
    companion object {
        const val DEFAULT_BACKGROUND_SYNC_INTERVAL_MINUTES: Int = 30
    }
}

/** Preferences DataStore for device-local reader and app state. */
@Suppress("TooManyFunctions")
@Singleton
class DevicePrefsStore @Inject constructor(private val dataStore: DataStore<Preferences>) {
    val prefs: Flow<DevicePrefs> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { it.toDevicePrefs() }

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

    suspend fun setShowReaderMarks(enabled: Boolean) {
        dataStore.edit { it[Keys.SHOW_READER_MARKS] = enabled }
    }

    suspend fun setLegendDismissed(dismissed: Boolean) {
        dataStore.edit { it[Keys.LEGEND_DISMISSED] = dismissed }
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

    private fun Preferences.toDevicePrefs(): DevicePrefs = DevicePrefs(
        readerTheme = this[Keys.READER_THEME].toReaderTheme(),
        readerFont = this[Keys.READER_FONT].toReaderFont(),
        readerWidth = this[Keys.READER_WIDTH].toReaderWidth(),
        showReaderMarks = this[Keys.SHOW_READER_MARKS] ?: true,
        legendDismissed = this[Keys.LEGEND_DISMISSED] ?: false,
        lastLoginUsername = this[Keys.LAST_LOGIN_USERNAME] ?: "",
        backgroundSyncIntervalMinutes = this[Keys.BACKGROUND_SYNC_INTERVAL_MINUTES]
            ?: DevicePrefs.DEFAULT_BACKGROUND_SYNC_INTERVAL_MINUTES,
        prefetchImages = this[Keys.PREFETCH_IMAGES] ?: true,
        prefetchImagesWifiOnly = this[Keys.PREFETCH_IMAGES_WIFI_ONLY] ?: false
    )

    private object Keys {
        val READER_THEME = stringPreferencesKey("reader_theme")
        val READER_FONT = stringPreferencesKey("reader_font")
        val READER_WIDTH = stringPreferencesKey("reader_width")
        val SHOW_READER_MARKS = booleanPreferencesKey("show_reader_marks")
        val LEGEND_DISMISSED = booleanPreferencesKey("legend_dismissed")
        val LAST_LOGIN_USERNAME = stringPreferencesKey("last_login_username")
        val BACKGROUND_SYNC_INTERVAL_MINUTES = intPreferencesKey("background_sync_interval_minutes")
        val PREFETCH_IMAGES = booleanPreferencesKey("prefetch_images")
        val PREFETCH_IMAGES_WIFI_ONLY = booleanPreferencesKey("prefetch_images_wifi_only")
    }
}

private fun String?.toReaderTheme(): ReaderTheme =
    ReaderTheme.entries.firstOrNull { it.name == this } ?: ReaderTheme.LIGHT

private fun String?.toReaderFont(): ReaderFont =
    ReaderFont.entries.firstOrNull { it.name == this } ?: ReaderFont.PT_SERIF

private fun String?.toReaderWidth(): ReaderWidth =
    ReaderWidth.entries.firstOrNull { it.name == this } ?: ReaderWidth.MEDIUM

/** Creates the device preferences store at [file]. */
fun createDevicePreferencesDataStore(
    file: File,
    scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
): DataStore<Preferences> = PreferenceDataStoreFactory.create(
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
    scope = scope,
    produceFile = { file }
)

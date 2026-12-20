package ru.tinyops.deepreader.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.cash.turbine.test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
import ru.tinyops.deepreader.data.log.LogLevel

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DevicePrefsStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var file: File
    private lateinit var scope: CoroutineScope
    private lateinit var store: DevicePrefsStore

    @Before
    fun setUp() {
        file = File(tempFolder.root, "device_prefs.preferences_pb")
        store = DevicePrefsStore(newDataStore())
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun defaultsMatchTheDocumentedValues() = runTest {
        assertEquals(DevicePrefs(), store.current())

        val defaults = store.current()
        assertEquals(ReaderTheme.LIGHT, defaults.readerTheme)
        assertEquals(ReaderFont.PT_SERIF, defaults.readerFont)
        assertEquals(ReaderWidth.MEDIUM, defaults.readerWidth)
        assertEquals(MotionCuesMode.AUTOMATIC, defaults.motionCuesMode)
        assertTrue(defaults.showReaderMarks)
        assertEquals("", defaults.lastLoginUsername)
        assertEquals(30, defaults.backgroundSyncIntervalMinutes)
        assertTrue(defaults.prefetchImages)
        assertEquals(false, defaults.prefetchImagesWifiOnly)
        assertEquals(false, defaults.appLogEnabled)
        assertEquals(LogLevel.INFO, defaults.appLogLevel)
    }

    @Test
    fun everySetterPersistsAcrossStoreInstances() = runTest {
        store.setReaderTheme(ReaderTheme.SEPIA)
        store.setReaderFont(ReaderFont.MERRIWEATHER)
        store.setReaderWidth(ReaderWidth.WIDE)
        store.setMotionCuesMode(MotionCuesMode.ON)
        store.setShowReaderMarks(false)
        store.setLastLoginUsername("eugene")
        store.setBackgroundSyncIntervalMinutes(120)
        store.setPrefetchImages(false)
        store.setPrefetchImagesWifiOnly(true)
        store.setSendErrorReports(true)
        store.setAppLogEnabled(true)
        store.setAppLogLevel(LogLevel.DEBUG)

        scope.cancel()
        store = DevicePrefsStore(newDataStore())

        assertEquals(
            DevicePrefs(
                readerTheme = ReaderTheme.SEPIA,
                readerFont = ReaderFont.MERRIWEATHER,
                readerWidth = ReaderWidth.WIDE,
                motionCuesMode = MotionCuesMode.ON,
                showReaderMarks = false,
                lastLoginUsername = "eugene",
                backgroundSyncIntervalMinutes = 120,
                prefetchImages = false,
                prefetchImagesWifiOnly = true,
                sendErrorReports = true,
                appLogEnabled = true,
                appLogLevel = LogLevel.DEBUG
            ),
            store.current()
        )
    }

    @Test
    fun librarySearchHistoryKeepsTheLastThreeNonblankAttemptsAcrossRestart() = runTest {
        assertEquals(emptyList(), store.recentLibrarySearches.first())
        store.recordLibrarySearch("oldest")
        store.recordLibrarySearch("repeated")
        store.recordLibrarySearch("no matches")
        store.recordLibrarySearch("  repeated  ")
        store.recordLibrarySearch("   ")

        scope.cancel()
        store = DevicePrefsStore(newDataStore())

        assertEquals(listOf("repeated", "no matches", "repeated"), store.recentLibrarySearches.first())
    }

    @Test
    fun localPipelineDefaultsMatchTheDocumentedValues() = runTest {
        val defaults = store.current()
        assertFalse(defaults.sendErrorReports)
        assertTrue(defaults.localMarkdownNewEnabled)
        assertEquals("https://markdown.new", defaults.localMarkdownBaseUrl)
        assertEquals(500, defaults.localMarkdownDailyLimit)
        assertTrue(defaults.localNormalizeEnabled)
        assertEquals(400, defaults.localChunkTokensDefault)
        assertEquals(3, defaults.localMaxRetries)
        assertEquals(120, defaults.localRequestTimeoutSeconds)
    }

    @Test
    fun localPipelineSettersPersistAcrossStoreInstances() = runTest {
        store.setLocalMarkdownNewEnabled(false)
        store.setLocalMarkdownBaseUrl("https://mirror.example/md")
        store.setLocalMarkdownDailyLimit(50)
        store.setLocalNormalizeEnabled(false)
        store.setLocalChunkTokensDefault(800)
        store.setLocalMaxRetries(5)
        store.setLocalRequestTimeoutSeconds(30)

        scope.cancel()
        store = DevicePrefsStore(newDataStore())

        val prefs = store.current()
        assertEquals(false, prefs.localMarkdownNewEnabled)
        assertEquals("https://mirror.example/md", prefs.localMarkdownBaseUrl)
        assertEquals(50, prefs.localMarkdownDailyLimit)
        assertEquals(false, prefs.localNormalizeEnabled)
        assertEquals(800, prefs.localChunkTokensDefault)
        assertEquals(5, prefs.localMaxRetries)
        assertEquals(30, prefs.localRequestTimeoutSeconds)
    }

    @Test
    fun prefsFlowEmitsEachUpdate() = runTest {
        store.prefs.test {
            assertEquals(DevicePrefs(), awaitItem())

            store.setReaderTheme(ReaderTheme.DARK)
            assertEquals(ReaderTheme.DARK, awaitItem().readerTheme)

            store.setReaderWidth(ReaderWidth.NARROW)
            assertEquals(ReaderWidth.NARROW, awaitItem().readerWidth)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun invalidMotionCuesModeFallsBackToAutomatic() = runTest {
        scope.cancel()
        val dataStore = newDataStore()
        dataStore.edit { it[stringPreferencesKey("motion_cues_mode")] = "UNKNOWN_MODE" }
        store = DevicePrefsStore(dataStore)

        assertEquals(MotionCuesMode.AUTOMATIC, store.current().motionCuesMode)
    }

    private fun newDataStore(): DataStore<Preferences> {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        return createDevicePreferencesDataStore(file, scope)
    }
}

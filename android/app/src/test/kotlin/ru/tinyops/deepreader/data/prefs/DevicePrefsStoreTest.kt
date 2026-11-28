package ru.tinyops.deepreader.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import app.cash.turbine.test
import java.io.File
import kotlin.test.assertEquals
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
        assertTrue(defaults.showReaderMarks)
        assertEquals(false, defaults.legendDismissed)
        assertEquals("", defaults.lastLoginUsername)
        assertEquals(30, defaults.backgroundSyncIntervalMinutes)
        assertTrue(defaults.prefetchImages)
        assertEquals(false, defaults.prefetchImagesWifiOnly)
    }

    @Test
    fun everySetterPersistsAcrossStoreInstances() = runTest {
        store.setReaderTheme(ReaderTheme.SEPIA)
        store.setReaderFont(ReaderFont.MERRIWEATHER)
        store.setReaderWidth(ReaderWidth.WIDE)
        store.setShowReaderMarks(false)
        store.setLegendDismissed(true)
        store.setLastLoginUsername("eugene")
        store.setBackgroundSyncIntervalMinutes(120)
        store.setPrefetchImages(false)
        store.setPrefetchImagesWifiOnly(true)

        scope.cancel()
        store = DevicePrefsStore(newDataStore())

        assertEquals(
            DevicePrefs(
                readerTheme = ReaderTheme.SEPIA,
                readerFont = ReaderFont.MERRIWEATHER,
                readerWidth = ReaderWidth.WIDE,
                showReaderMarks = false,
                legendDismissed = true,
                lastLoginUsername = "eugene",
                backgroundSyncIntervalMinutes = 120,
                prefetchImages = false,
                prefetchImagesWifiOnly = true
            ),
            store.current()
        )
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

    private fun newDataStore(): DataStore<Preferences> {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        return createDevicePreferencesDataStore(file, scope)
    }
}

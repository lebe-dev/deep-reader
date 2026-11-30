package ru.tinyops.deepreader.data.log

import androidx.test.core.app.ApplicationProvider
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppLogTest {
    @BeforeTest
    fun setUp() {
        AppLog.resetForTests()
        AppLog.initialize(ApplicationProvider.getApplicationContext())
    }

    @AfterTest
    fun tearDown() {
        AppLog.resetForTests()
    }

    @Test
    fun filterKeepsTheSelectedLevelAndAbove() {
        AppLog.debug(TAG, "debug line")
        AppLog.info(TAG, "info line")
        AppLog.warn(TAG, "warn line")
        AppLog.error(TAG, "error line")

        assertEquals(
            listOf(LogLevel.INFO, LogLevel.WARN, LogLevel.ERROR),
            AppLog.filtered(LogLevel.INFO).map { it.level }
        )
        assertEquals(
            listOf(LogLevel.DEBUG, LogLevel.INFO, LogLevel.WARN, LogLevel.ERROR),
            AppLog.filtered(LogLevel.DEBUG).map { it.level }
        )
        assertEquals(listOf(LogLevel.ERROR), AppLog.filtered(LogLevel.ERROR).map { it.level })
    }

    @Test
    fun exportedTextAppliesTheLevelFilter() {
        AppLog.debug(TAG, "debug line")
        AppLog.info(TAG, "info line")
        AppLog.error(TAG, "error line")

        val info = AppLog.exportText(LogLevel.INFO)
        assertTrue(info.contains("info line"))
        assertTrue(info.contains("error line"))
        assertFalse(info.contains("debug line"))

        val errors = AppLog.exportText(LogLevel.ERROR)
        assertTrue(errors.contains("error line"))
        assertFalse(errors.contains("info line"))
    }

    private companion object {
        const val TAG = "Test"
    }
}

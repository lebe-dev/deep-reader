package ru.tinyops.deepreader.ui

import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import ru.tinyops.deepreader.ui.settings.formatBytes

class UiDatesTest {
    private lateinit var previousLocale: Locale

    @BeforeTest
    fun saveDefaultLocale() {
        previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("ru-RU"))
    }

    @AfterTest
    fun restoreDefaultLocale() {
        Locale.setDefault(previousLocale)
    }

    @Test
    fun formatsDatesInAppUiLocaleRegardlessOfSystemLocale() {
        assertEquals("Nov 29, 2026", formatUiDate("2026-11-29T12:00:00Z", ZoneOffset.UTC))
        assertEquals("29 November", formatUiDayMonth("2026-11-29T12:00:00Z", ZoneOffset.UTC))

        val dateTime = formatUiDateTime("2026-11-29T15:04:05Z", ZoneOffset.UTC)
        assertNotNull(dateTime)
        assertTrue(dateTime.startsWith("Nov 29, 2026"), "Expected English date prefix, got: $dateTime")
        assertTrue(dateTime.contains("PM"), "Expected English AM/PM marker, got: $dateTime")
    }

    @Test
    fun formatsBytesWithAppUiLocaleDecimalSeparator() {
        assertEquals("1.5 KB", formatBytes(1_536L))
        assertEquals("1.5 MB", formatBytes(1_572_864L))
    }

    @Test
    fun ignoresBlankOrInvalidTimestamps() {
        assertNull(formatUiDate(""))
        assertNull(formatUiDate("not-a-date"))
        assertNull(formatUiDateTime(null))
        assertEquals("", formatUiDayMonth(""))
        assertEquals("", formatUiDayMonth("invalid"))
    }
}

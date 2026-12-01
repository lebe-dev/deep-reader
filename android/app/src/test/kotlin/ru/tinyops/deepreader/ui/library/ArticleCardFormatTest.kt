package ru.tinyops.deepreader.ui.library

import java.util.TimeZone
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ArticleCardFormatTest {
    private lateinit var previousZone: TimeZone

    @BeforeTest
    fun useUtc() {
        previousZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @AfterTest
    fun restoreZone() {
        TimeZone.setDefault(previousZone)
    }

    @Test
    fun formatsAValidWireTimestampAsAMediumDate() {
        assertEquals("Jan 2, 2026", formatArticleDate("2026-01-02T03:04:05Z"))
        assertEquals("Dec 31, 2025", formatArticleDate("2025-12-31T23:59:59.999Z"))
    }

    @Test
    fun rendersAnEmptyStringForMissingOrInvalidTimestamps() {
        assertEquals("", formatArticleDate(""))
        assertEquals("", formatArticleDate("yesterday"))
        assertEquals("", formatArticleDate("2026-13-40T00:00:00Z"))
    }

    @Test
    fun acceptsOnlyHttpUrls() {
        assertTrue(isWebUrl("https://example.com/post"))
        assertTrue(isWebUrl("http://example.com/post"))
        assertTrue(isWebUrl("HTTPS://EXAMPLE.COM"))
        assertFalse(isWebUrl("ftp://example.com/file"))
        assertFalse(isWebUrl("javascript:alert(1)"))
        assertFalse(isWebUrl("example.com"))
        assertFalse(isWebUrl(""))
    }
}

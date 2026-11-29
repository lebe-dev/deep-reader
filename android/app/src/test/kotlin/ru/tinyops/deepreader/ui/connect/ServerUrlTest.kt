package ru.tinyops.deepreader.ui.connect

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class ServerUrlTest {
    @Test
    fun trimsWhitespaceAndTrailingSlashes() {
        assertEquals("https://reader.example.com", normalizeServerUrl("  https://reader.example.com/  "))
        assertEquals("http://10.0.0.5:8080", normalizeServerUrl("http://10.0.0.5:8080///"))
    }

    @Test
    fun keepsAPathPrefix() {
        assertEquals("https://example.com/deep-reader", normalizeServerUrl("https://example.com/deep-reader/"))
    }

    @Test
    fun defaultsAMissingSchemeToHttps() {
        assertEquals("https://reader.example.com", normalizeServerUrl("reader.example.com"))
        assertEquals("https://reader.example.com", normalizeServerUrl("reader.example.com/"))
        assertEquals("https://10.0.0.5:8080", normalizeServerUrl("10.0.0.5:8080"))
        assertEquals("https://example.com/deep-reader", normalizeServerUrl("example.com/deep-reader"))
    }

    @Test
    fun rejectsNonHttpSchemes() {
        assertNull(normalizeServerUrl("ftp://reader.example.com"))
        assertNull(normalizeServerUrl("javascript:alert(1)"))
    }

    @Test
    fun rejectsAddressesWithoutAHost() {
        assertNull(normalizeServerUrl("https://"))
        assertNull(normalizeServerUrl("https:///path"))
        assertNull(normalizeServerUrl(""))
        assertNull(normalizeServerUrl("   "))
    }

    @Test
    fun rejectsUserInfoAndQuery() {
        assertNull(normalizeServerUrl("https://user:pass@reader.example.com"))
        assertNull(normalizeServerUrl("https://reader.example.com/?a=1"))
        assertNull(normalizeServerUrl("https://reader.example.com/#fragment"))
    }

    @Test
    fun rejectsWhitespaceInsideTheAddress() {
        assertNull(normalizeServerUrl("https://reader example.com"))
    }
}

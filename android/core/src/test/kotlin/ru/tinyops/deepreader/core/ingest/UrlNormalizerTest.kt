package ru.tinyops.deepreader.core.ingest

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class UrlNormalizerTest {
    @Test
    fun stripsFragmentsAndTrackingParameters() {
        val cases = mapOf(
            "https://example.com/path#section" to "https://example.com/path",
            "https://example.com/path?utm_source=twitter&utm_medium=social&id=42" to
                "https://example.com/path?id=42",
            "https://example.com/path?utm_campaign=x#top" to "https://example.com/path",
            "https://example.com/?UTM_SOURCE=x&keep=1" to "https://example.com/?keep=1",
            "//Example.com/Foo?utm_source=x#frag" to "https://example.com/Foo"
        )
        for ((input, expected) in cases) {
            assertEquals(expected, UrlNormalizer.normalizeUrl(input), input)
        }
    }

    @Test
    fun lowercasesSchemeAndHostOnly() {
        assertEquals("https://example.com/Path", UrlNormalizer.normalizeUrl("https://EXAMPLE.COM/Path"))
        assertEquals("http://example.com/path", UrlNormalizer.normalizeUrl("HTTP://example.com/path"))
        assertEquals(
            "https://user:pass@example.com/Path",
            UrlNormalizer.normalizeUrl("https://user:pass@Example.COM/Path")
        )
        assertEquals(
            "http://example.com:8443/path",
            UrlNormalizer.normalizeUrl("HTTP://Example.COM:8443/path")
        )
    }

    @Test
    fun canonicalizesInternationalHosts() {
        assertEquals("https://m%C3%BCnchen.de/path", UrlNormalizer.normalizeUrl("https://m\u00fcnchen.de/path"))
        assertEquals("https://m%C3%BCnchen.de/path", UrlNormalizer.normalizeUrl("https://M\u00dcNCHEN.de/path"))
        assertEquals(
            "https://ex%C3%A4mple.com/path",
            UrlNormalizer.normalizeUrl("https://ex%c3%a4mple.com/path")
        )
        assertEquals("https://exa%25mple.com/path", UrlNormalizer.normalizeUrl("https://exa%25mple.com/path"))
        assertEquals("https://[::1]:8080/path", UrlNormalizer.normalizeUrl("https://[::1]:8080/path"))
        assertFailsWith<IllegalArgumentException> {
            UrlNormalizer.normalizeUrl("https://exa%6Dple.com/path")
        }
    }

    @Test
    fun defaultsSchemeLessUrlsToHttps() {
        assertEquals("https://example.com/foo", UrlNormalizer.normalizeUrl("//example.com/foo"))
        assertEquals("https://example.com/Foo", UrlNormalizer.normalizeUrl("//Example.com/Foo"))
        assertEquals("http://example.com/path", UrlNormalizer.normalizeUrl("http://example.com/path"))
    }

    @Test
    fun rejectsUnusableUrls() {
        val inputs = listOf(
            "",
            "/relative/path",
            "not a url",
            "ftp://example.com/file",
            "ws://example.com/socket",
            "javascript:alert(1)",
            "mailto:foo@bar.com",
            "https:///missing-host",
            "https://example.com/a%zz"
        )
        for (input in inputs) {
            assertFailsWith<IllegalArgumentException>(input) { UrlNormalizer.normalizeUrl(input) }
        }
    }

    @Test
    fun reencodesQueryLikeTheServer() {
        val cases = mapOf(
            "https://example.com/?page=2&sort=asc" to "https://example.com/?page=2&sort=asc",
            "https://example.com/p?b=2&a=1&a=0" to "https://example.com/p?a=1&a=0&b=2",
            "https://example.com/p?q=caf\u00e9" to "https://example.com/p?q=caf%C3%A9",
            "https://example.com/p?utm_medium=a+b" to "https://example.com/p",
            "https://example.com/p?a=1;b=2&c=3" to "https://example.com/p?c=3",
            "https://example.com/p?=v&a=" to "https://example.com/p?=v&a=",
            "https://example.com/p?x=1#frag?y=2" to "https://example.com/p?x=1",
            "https://example.com/p?q=%FF&a=1" to "https://example.com/p?a=1&q=%FF",
            "https://example.com/p?q=a%2Bb" to "https://example.com/p?q=a%2Bb",
            "https://example.com/p?utm_source=x&UTM_MEDIUM=y&b=2" to "https://example.com/p?b=2"
        )
        for ((input, expected) in cases) {
            assertEquals(expected, UrlNormalizer.normalizeUrl(input), input)
        }
    }

    @Test
    fun preservesAnExplicitEmptyQuery() {
        assertEquals("https://example.com/p?", UrlNormalizer.normalizeUrl("https://example.com/p?"))
        assertEquals("https://example.com/p", UrlNormalizer.normalizeUrl("https://example.com/p?" + "utm_source=x"))
        assertEquals("https://example.com/p?", UrlNormalizer.normalizeUrl("https://example.com/p?#top"))
    }

    @Test
    fun canonicalizesThePathLikeTheServer() {
        val cases = mapOf(
            "https://example.com/article/hello-world" to "https://example.com/article/hello-world",
            "https://example.com/a%2Fb" to "https://example.com/a%2Fb",
            "https://example.com/%7euser" to "https://example.com/%7euser",
            "https://example.com/a%2520b" to "https://example.com/a%2520b",
            "https://example.com/a b" to "https://example.com/a%20b",
            "https://example.com/caf\u00e9" to "https://example.com/caf%C3%A9",
            "https://example.com/a b*" to "https://example.com/a%20b%2A",
            "https://example.com/a*b" to "https://example.com/a*b",
            "https://example.com/a b(c)" to "https://example.com/a%20b%28c%29",
            "https://example.com/a b[1]" to "https://example.com/a%20b%5B1%5D",
            "https://example.com/a b%FF" to "https://example.com/a%20b%FF",
            "https://example.com/a b%7e" to "https://example.com/a%20b~"
        )
        for ((input, expected) in cases) {
            assertEquals(expected, UrlNormalizer.normalizeUrl(input), input)
        }
    }

    @Test
    fun hashesNormalizedUrlsWithLowerCaseHexSha256() {
        val cases = mapOf(
            "https://example.com/path" to
                "5faa4bf4918ff56562141cc328545ec8f7b6dd27470cbdf4a7487593b3e83738",
            "https://example.com/path?id=42" to
                "75dcde661e60f99035f519437121e7cd8c7945aa88c6fdda9e7a066628bdd890",
            "https://example.com/caf%C3%A9" to
                "d111192409cd9af133e4ad4bf2783397392c82832e36b493fa3c311ff969127c"
        )
        for ((url, expected) in cases) {
            assertEquals(expected, UrlNormalizer.urlHash(url), url)
        }
        val hash = UrlNormalizer.urlHash("https://example.com/article")
        assertEquals(64, hash.length)
        assertEquals(hash.lowercase(), hash)
        assertEquals(hash, UrlNormalizer.urlHash("https://example.com/article"))
    }

    @Test
    fun extractsTheHostIncludingThePort() {
        val cases = mapOf(
            "https://example.com/path" to "example.com",
            "https://example.com:8443/path" to "example.com:8443",
            "https://user:pass@Example.COM/path" to "Example.COM",
            "https://ex%C3%A4mple.com/path" to "ex\u00e4mple.com",
            "https://m\u00fcnchen.de/path" to "m\u00fcnchen.de",
            "//example.com/foo" to "example.com",
            "not a url" to "",
            "/relative/path" to "",
            "" to ""
        )
        for ((url, expected) in cases) {
            assertEquals(expected, UrlNormalizer.hostOf(url), url)
        }
    }

    @Test
    fun derivesTitleFromTheFirstNonEmptyLine() {
        assertEquals(
            "First line is the title",
            UrlNormalizer.deriveTitle("First line is the title\nSecond paragraph with the body.")
        )
        assertEquals("Hello", UrlNormalizer.deriveTitle("\n\n   \n  Hello  \r\nbody"))
        assertEquals("Untitled", UrlNormalizer.deriveTitle(""))
        assertEquals("Untitled", UrlNormalizer.deriveTitle("   \n\t\n"))
    }

    @Test
    fun truncatesTitlesTo120CodePoints() {
        val exactly = "a".repeat(120)
        assertEquals(exactly, UrlNormalizer.deriveTitle(exactly))
        assertEquals(exactly + "\u2026", UrlNormalizer.deriveTitle(exactly + "b"))

        val trailingSpace = "a".repeat(119) + " b"
        assertEquals("a".repeat(119) + "\u2026", UrlNormalizer.deriveTitle(trailingSpace))

        val rockets = "\uD83D\uDE80".repeat(120)
        val truncated = UrlNormalizer.deriveTitle(rockets + "x")
        assertEquals(rockets + "\u2026", truncated)
        assertTrue(truncated.codePointCount(0, truncated.length) == 121)
    }
}

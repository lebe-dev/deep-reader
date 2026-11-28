package ru.tinyops.deepreader.core.ingest

import java.security.MessageDigest
import ru.tinyops.deepreader.core.text.lowercaseCodePoints
import ru.tinyops.deepreader.core.text.trimSpace

/**
 * Canonicalizes article URLs, derives stable content hashes and article titles.
 *
 * The behavior matches the server ingestion pipeline: URL normalization keeps
 * on-device deduplication identical to the backend so the same link produces
 * the same `url_hash` regardless of where it was added.
 */
object UrlNormalizer {
    private const val DEFAULT_SCHEME = "https"
    private const val MAX_TITLE_CODE_POINTS = 120
    private const val UNTITLED = "Untitled"
    private const val ELLIPSIS = "\u2026"
    private const val LOWER_HEX = "0123456789abcdef"

    /**
     * Returns the canonical form of [rawUrl] used for deduplication:
     * a missing scheme defaults to `https`, scheme and host are lowercased,
     * `utm_*` query parameters and the fragment are removed.
     *
     * @throws IllegalArgumentException when the URL is empty, has no host, or
     * uses a scheme other than `http` and `https`.
     */
    fun normalizeUrl(rawUrl: String): String {
        require(rawUrl.isNotEmpty()) { "empty URL" }

        val parts = UrlParser.parse(rawUrl)
        val scheme = lowercaseCodePoints(parts.scheme).ifEmpty { DEFAULT_SCHEME }
        require(scheme == "http" || scheme == "https") {
            "unsupported URL scheme \"$scheme\": only http and https are accepted"
        }

        val url = StringBuilder()
        url.append(scheme).append("://")
        url.append(parts.userInfo).append(UrlEncoder.canonicalHost(parts.host))
        url.append(UrlEncoder.canonicalPath(parts.path))

        val parameters = UrlParser.dropTrackingParameters(UrlParser.parseQuery(parts.query))
        val query = UrlEncoder.encodeQuery(parameters)
        when {
            query.isNotEmpty() -> url.append('?').append(query)
            parts.forceQuery -> url.append('?')
        }
        return url.toString()
    }

    /** Returns the lowercase hex SHA-256 of the canonical URL string. */
    fun urlHash(normalizedUrl: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(normalizedUrl.toByteArray(Charsets.UTF_8))
        val out = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            out.append(LOWER_HEX[value ushr 4]).append(LOWER_HEX[value and 0x0F])
        }
        return out.toString()
    }

    /** Returns the host part of [url], including its port, or "" when absent. */
    fun hostOf(url: String): String {
        if (url.isEmpty()) return ""
        return runCatching { UrlEncoder.decodeHost(UrlParser.parse(url).host) }.getOrDefault("")
    }

    /**
     * Builds a short heading from the first non-empty line of [text], truncated
     * to 120 Unicode code points. Returns "Untitled" when nothing is usable.
     */
    fun deriveTitle(text: String): String {
        for (line in text.split('\n')) {
            val title = titleFromLine(line)
            if (title != null) return title
        }
        return UNTITLED
    }

    private fun titleFromLine(line: String): String? {
        val trimmed = trimSpace(line)
        if (trimmed.isEmpty()) return null
        if (trimmed.codePointCount(0, trimmed.length) <= MAX_TITLE_CODE_POINTS) return trimmed
        val end = trimmed.offsetByCodePoints(0, MAX_TITLE_CODE_POINTS)
        return trimSpace(trimmed.substring(0, end)) + ELLIPSIS
    }
}

package ru.tinyops.deepreader.ui.connect

import java.net.URI
import java.net.URISyntaxException

/**
 * Normalizes a typed server address into the form stored in the credentials.
 *
 * Surrounding whitespace and trailing slashes are dropped, and the scheme must
 * be `http://` or `https://`. A path prefix is kept, because a Deep Reader
 * instance may be mounted under one. Returns null for anything that cannot be
 * used as a server base.
 */
fun normalizeServerUrl(raw: String): String? {
    val trimmed = raw.trim().trimEnd('/')
    if (trimmed.isEmpty() || trimmed.any(Char::isWhitespace)) return null
    val uri = try {
        URI(trimmed)
    } catch (_: URISyntaxException) {
        return null
    }
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != HTTP_SCHEME && scheme != HTTPS_SCHEME) return null
    if (uri.host.isNullOrBlank() || uri.userInfo != null) return null
    if (uri.rawQuery != null || uri.rawFragment != null) return null
    return trimmed
}

private const val HTTP_SCHEME = "http"
private const val HTTPS_SCHEME = "https"

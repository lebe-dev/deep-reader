package ru.tinyops.deepreader.ui.connect

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Normalizes a typed server address into the form stored in the credentials.
 *
 * An address typed without a scheme gets `https://`, surrounding whitespace and
 * trailing slashes are dropped, scheme and host are lowercased, and the scheme
 * must be `http://` or `https://`. A path prefix is kept, because a Deep Reader
 * instance may be mounted under one. Returns null for anything that cannot be
 * used as a server base.
 */
fun normalizeServerUrl(raw: String): String? {
    val address = withDefaultScheme(raw.trim()).trimEnd('/')
    if (!hasExplicitHostSyntax(address)) return null
    val parsed = address.toHttpUrlOrNull() ?: return null
    if (!isAllowedServerUrl(parsed)) return null
    return formatNormalizedUrl(parsed)
}

/** Adds `https://` unless the address already names a scheme. */
internal fun withDefaultScheme(raw: String): String =
    if (SCHEME_PREFIX.containsMatchIn(raw)) raw else "${HTTPS_SCHEME}://$raw"

private fun hasExplicitHostSyntax(trimmed: String): Boolean {
    if (trimmed.isEmpty() || trimmed.any(Char::isWhitespace)) return false
    val schemeSep = trimmed.indexOf("://")
    return schemeSep > 0 && !trimmed.substring(schemeSep + 3).startsWith("/")
}

private fun isAllowedServerUrl(parsed: HttpUrl): Boolean =
    (parsed.scheme == HTTP_SCHEME || parsed.scheme == HTTPS_SCHEME) &&
        parsed.host.isNotBlank() &&
        parsed.username.isEmpty() &&
        parsed.password.isEmpty() &&
        parsed.encodedQuery == null &&
        parsed.encodedFragment == null

private fun formatNormalizedUrl(parsed: HttpUrl): String {
    val defaultPort = (parsed.scheme == HTTP_SCHEME && parsed.port == HTTP_DEFAULT_PORT) ||
        (parsed.scheme == HTTPS_SCHEME && parsed.port == HTTPS_DEFAULT_PORT)
    val hostPart = if (':' in parsed.host) "[${parsed.host}]" else parsed.host
    val portPart = if (defaultPort) "" else ":${parsed.port}"
    val pathPart = parsed.encodedPath.trimEnd('/')
    return "${parsed.scheme}://$hostPart$portPart$pathPart"
}

private const val HTTP_SCHEME = "http"
private const val HTTPS_SCHEME = "https"
private val SCHEME_PREFIX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")
private const val HTTP_DEFAULT_PORT = 80
private const val HTTPS_DEFAULT_PORT = 443

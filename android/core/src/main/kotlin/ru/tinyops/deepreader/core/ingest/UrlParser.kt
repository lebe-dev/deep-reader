package ru.tinyops.deepreader.core.ingest

internal class UrlParts(
    val scheme: String,
    val userInfo: String,
    val host: String,
    val path: String,
    val query: String,
    val fragment: String,
    val forceQuery: Boolean
)

internal class QueryParameter(val key: ByteArray, val value: ByteArray)

/** Splits a raw URL into the components normalization needs. */
internal object UrlParser {
    private val SCHEME_PATTERN = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

    private class SplitTail(
        val path: String,
        val query: String,
        val fragment: String,
        val forceQuery: Boolean
    )

    /** Returns the parsed URL, or throws when it has no host or malformed escapes. */
    fun parse(rawUrl: String): UrlParts {
        val parts = parseOrNull(rawUrl) ?: throw IllegalArgumentException("URL has no host: \"$rawUrl\"")
        requireValidEscapes(parts.userInfo)
        requireValidHostEscapes(parts.host)
        requireValidEscapes(parts.fragment)
        return parts
    }

    private fun parseOrNull(rawUrl: String): UrlParts? {
        val (scheme, remainder) = splitScheme(rawUrl)
        if (!remainder.startsWith("//")) return null
        val authority = splitAuthority(remainder.substring(2)) ?: return null
        val tail = splitTail(authority.tail)
        return UrlParts(
            scheme = scheme,
            userInfo = authority.userInfo,
            host = authority.host,
            path = tail.path,
            query = tail.query,
            fragment = tail.fragment,
            forceQuery = tail.forceQuery
        )
    }

    private fun splitScheme(rawUrl: String): Pair<String, String> {
        val match = SCHEME_PATTERN.find(rawUrl) ?: return "" to rawUrl
        return match.value.dropLast(1) to rawUrl.substring(match.value.length)
    }

    private fun splitAuthority(afterSlashes: String): Authority? {
        val end = afterSlashes.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val rawAuthority = if (end < 0) afterSlashes else afterSlashes.substring(0, end)
        val tail = if (end < 0) "" else afterSlashes.substring(end)
        if (rawAuthority.isEmpty()) return null

        val at = rawAuthority.lastIndexOf('@')
        val userInfo = if (at < 0) "" else rawAuthority.substring(0, at + 1)
        val host = if (at < 0) rawAuthority else rawAuthority.substring(at + 1)
        if (host.isEmpty()) return null
        return Authority(userInfo, host, tail)
    }

    private fun splitTail(tail: String): SplitTail {
        val withoutFragment = tail.substringBefore('#')
        val fragment = if ('#' in tail) tail.substringAfter('#') else ""
        val queryIndex = withoutFragment.indexOf('?')
        if (queryIndex < 0) return SplitTail(withoutFragment, "", fragment, forceQuery = false)
        val path = withoutFragment.substring(0, queryIndex)
        val query = withoutFragment.substring(queryIndex + 1)
        return SplitTail(path, query, fragment, forceQuery = query.isEmpty())
    }

    /** Decodes query parameters, dropping pairs the server would discard. */
    fun parseQuery(rawQuery: String): List<QueryParameter> {
        if (rawQuery.isEmpty()) return emptyList()
        val parameters = ArrayList<QueryParameter>()
        for (pair in rawQuery.split('&')) {
            parsePair(pair)?.let(parameters::add)
        }
        return parameters
    }

    private fun parsePair(pair: String): QueryParameter? {
        if (pair.isEmpty() || pair.contains(';')) return null
        val separator = pair.indexOf('=')
        val rawKey = if (separator < 0) pair else pair.substring(0, separator)
        val rawValue = if (separator < 0) "" else pair.substring(separator + 1)
        val key = UrlEncoder.percentDecodeBytes(rawKey, plusAsSpace = true) ?: return null
        val value = UrlEncoder.percentDecodeBytes(rawValue, plusAsSpace = true) ?: return null
        return QueryParameter(key, value)
    }

    /** Removes `utm_*` tracking parameters, case-insensitively. */
    fun dropTrackingParameters(parameters: List<QueryParameter>): List<QueryParameter> =
        parameters.filterNot { isTrackingParameter(it.key) }

    private fun isTrackingParameter(key: ByteArray): Boolean = key.size >= 4 &&
        lowercaseAscii(key[0]) == 'u'.code &&
        lowercaseAscii(key[1]) == 't'.code &&
        lowercaseAscii(key[2]) == 'm'.code &&
        key[3].toInt() == '_'.code
}

private class Authority(val userInfo: String, val host: String, val tail: String)

private fun requireValidEscapes(value: String) {
    val bytes = value.toByteArray(Charsets.UTF_8)
    var index = 0
    while (index < bytes.size) {
        if ((bytes[index].toInt() and 0xFF) == '%'.code) {
            require(index + 2 < bytes.size && isHex(bytes[index + 1]) && isHex(bytes[index + 2])) {
                "invalid URL escape in \"$value\""
            }
            index += 3
        } else {
            index++
        }
    }
}

private fun requireValidHostEscapes(host: String) {
    val bytes = host.toByteArray(Charsets.UTF_8)
    var index = 0
    while (index < bytes.size) {
        if ((bytes[index].toInt() and 0xFF) == '%'.code) {
            require(index + 2 < bytes.size && isHex(bytes[index + 1]) && isHex(bytes[index + 2])) {
                "invalid URL escape in \"$host\""
            }
            val high = hexValue(bytes[index + 1])
            require(high >= 8 || (high == 2 && hexValue(bytes[index + 2]) == 5)) {
                "invalid character in host name: \"$host\""
            }
            index += 3
        } else {
            index++
        }
    }
}

private fun hexValue(byte: Byte): Int = when (val value = byte.toInt() and 0xFF) {
    in '0'.code..'9'.code -> value - '0'.code
    in 'a'.code..'f'.code -> value - 'a'.code + 10
    in 'A'.code..'F'.code -> value - 'A'.code + 10
    else -> -1
}

private fun isHex(byte: Byte): Boolean {
    val value = byte.toInt() and 0xFF
    return value in '0'.code..'9'.code || value in 'a'.code..'f'.code || value in 'A'.code..'F'.code
}

private fun lowercaseAscii(byte: Byte): Int {
    val value = byte.toInt() and 0xFF
    return if (value in 'A'.code..'Z'.code) value + 32 else value
}

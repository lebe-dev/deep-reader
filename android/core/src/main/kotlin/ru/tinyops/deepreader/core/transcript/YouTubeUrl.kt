package ru.tinyops.deepreader.core.transcript

/** Why a user supplied link cannot be used as a transcription source. */
enum class YouTubeUrlError {
    /** The link is not an absolute http or https URL. */
    NOT_HTTP_URL,

    /** The link points at a host that is not YouTube. */
    NOT_YOUTUBE_HOST,

    /** The link is a channel or a playlist with no single video. */
    MISSING_VIDEO_ID,

    /** The link carries a video id that is not a valid YouTube id. */
    INVALID_VIDEO_ID
}

/** A validated YouTube video link. */
data class ParsedYouTubeUrl(val videoId: String) {
    /** The stable form stored as the article source url. */
    val canonicalUrl: String = "https://www.youtube.com/watch?v=$videoId"

    /** A compact link that opens the video at [seconds]. */
    fun timestampUrl(seconds: Int): String = "https://youtu.be/$videoId?t=${seconds.coerceAtLeast(0)}"
}

/** Outcome of parsing a user supplied link. */
sealed interface YouTubeUrlResult {
    data class Valid(val url: ParsedYouTubeUrl) : YouTubeUrlResult

    data class Invalid(val error: YouTubeUrlError) : YouTubeUrlResult
}

/**
 * Parses YouTube links into a validated video id.
 *
 * Supported hosts are `youtube.com`, `www.youtube.com`, `m.youtube.com`,
 * `music.youtube.com`, and `youtu.be`. Supported shapes are `/watch?v=<id>`,
 * `/<id>` on the short host, `/shorts/<id>`, `/live/<id>`, and `/embed/<id>`.
 * Extra query parameters and fragments are ignored.
 */
object YouTubeUrl {
    private const val SHORT_HOST = "youtu.be"

    private val VIDEO_HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com")

    private val VIDEO_ID_REGEX = Regex("[A-Za-z0-9_-]{11}")

    private val PATH_PREFIXES = setOf("shorts", "live", "embed", "v", "e")

    /** Returns the parsed link, or null when [raw] is not a YouTube video link. */
    fun parse(raw: String): ParsedYouTubeUrl? = when (val result = validate(raw)) {
        is YouTubeUrlResult.Valid -> result.url
        is YouTubeUrlResult.Invalid -> null
    }

    /** Parses [raw] and reports the reason when it is rejected. */
    fun validate(raw: String): YouTubeUrlResult {
        val value = raw.trim()
        val schemeEnd = value.indexOf("://")
        if (schemeEnd <= 0) return invalid(YouTubeUrlError.NOT_HTTP_URL)
        if (!isWebScheme(value.substring(0, schemeEnd))) return invalid(YouTubeUrlError.NOT_HTTP_URL)

        val rest = value.substring(schemeEnd + 3)
        val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) rest.length else it }
        val host = rest.substring(0, authorityEnd)
            .substringAfterLast('@')
            .substringBefore(':')
            .lowercase()
            .removeSuffix(".")
        return resolve(host, rest.substring(authorityEnd))
    }

    private fun isWebScheme(raw: String): Boolean {
        val scheme = raw.lowercase()
        return scheme == "http" || scheme == "https"
    }

    private fun resolve(host: String, remainder: String): YouTubeUrlResult {
        val (path, query) = splitRemainder(remainder)
        if (host == SHORT_HOST) return validateId(path.trim('/').substringBefore('/'))
        if (host !in VIDEO_HOSTS) return invalid(YouTubeUrlError.NOT_YOUTUBE_HOST)
        return resolvePath(path, query)
    }

    private fun resolvePath(path: String, query: String): YouTubeUrlResult {
        val segments = path.split('/').filter { it.isNotEmpty() }
        return when {
            segments.size >= 2 && isPrefixedPath(segments[0]) -> validateId(segments[1])
            segments.isEmpty() -> validateId(queryParameter(query, "v"))
            segments[0].lowercase() == "watch" -> validateId(queryParameter(query, "v"))
            else -> invalid(YouTubeUrlError.MISSING_VIDEO_ID)
        }
    }

    private fun isPrefixedPath(prefix: String): Boolean = prefix.lowercase() in PATH_PREFIXES

    private fun splitRemainder(remainder: String): Pair<String, String> {
        val fragmentStart = remainder.indexOf('#')
        val withoutFragment = if (fragmentStart >= 0) remainder.substring(0, fragmentStart) else remainder
        val queryStart = withoutFragment.indexOf('?')
        val path = if (queryStart >= 0) withoutFragment.substring(0, queryStart) else withoutFragment
        val query = if (queryStart >= 0) withoutFragment.substring(queryStart + 1) else ""
        return path to query
    }

    private fun validateId(rawId: String?): YouTubeUrlResult {
        val id = rawId?.trim().orEmpty()
        if (id.isEmpty()) return invalid(YouTubeUrlError.MISSING_VIDEO_ID)
        if (!VIDEO_ID_REGEX.matches(id)) return invalid(YouTubeUrlError.INVALID_VIDEO_ID)
        return YouTubeUrlResult.Valid(ParsedYouTubeUrl(id))
    }

    private fun queryParameter(query: String, name: String): String? {
        for (part in query.split('&')) {
            val separator = part.indexOf('=')
            if (separator <= 0) continue
            if (part.substring(0, separator) == name) return part.substring(separator + 1)
        }
        return null
    }

    private fun invalid(error: YouTubeUrlError): YouTubeUrlResult = YouTubeUrlResult.Invalid(error)
}

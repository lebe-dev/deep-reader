package ru.tinyops.deepreader.data.share

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.tinyops.deepreader.core.transcript.YouTubeUrl

/** Add mode the share sheet opens with. */
enum class ShareMode { YOUTUBE, URL, TEXT }

/** Trimmed share intent content with the mode already suggested. */
data class SharePayload(
    val mode: ShareMode,
    val url: String = "",
    val title: String = "",
    val text: String = ""
)

/**
 * Classifies the text extras of a share intent.
 *
 * A single link, or a short one-line share such as "Title - Site https://...",
 * opens in URL mode with the link extracted and the rest kept as the title.
 * A YouTube video link in either shape opens in YOUTUBE mode with the canonical
 * watch url and the resolved title. Anything else becomes a text payload with
 * the shared text as the body and the share subject as the title. The sheet
 * lets the user change the suggested mode before saving.
 */
@Suppress("TooManyFunctions")
object SharePayloadParser {
    private val URL_PATTERN = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)

    /** Longer text is treated as content, not as a share line with a title. */
    private const val MAX_SHARE_LINE_LENGTH = 280

    /** Longest prefix accepted as a title in front of a shared link. */
    private const val MAX_SHARE_TITLE_LENGTH = 120

    private const val TRAILING_URL_PUNCTUATION = ".,;:!?'\""
    private const val TRAILING_TITLE_SEPARATORS = "-|:,;."

    /** Returns null when the intent carries neither text nor a subject. */
    fun parse(extraText: String?, extraSubject: String?): SharePayload? {
        val text = extraText?.trim().orEmpty()
        val subject = extraSubject?.trim().orEmpty()
        if (text.isEmpty() && subject.isEmpty()) return null
        if (text.isEmpty()) return SharePayload(mode = ShareMode.TEXT, title = subject)

        val bareUrl = parseBareUrl(text)
        if (bareUrl != null) return payloadForUrl(url = bareUrl, title = subject)

        val shareLine = parseShareLine(text)
        if (shareLine != null) {
            return payloadForUrl(
                url = shareLine.url,
                title = subject.ifEmpty { shareLine.title }
            )
        }

        return SharePayload(mode = ShareMode.TEXT, title = subject, text = text)
    }

    /** A YouTube video link opens in YOUTUBE mode with its canonical url. */
    private fun payloadForUrl(url: String, title: String): SharePayload {
        val youtube = YouTubeUrl.parse(url) ?: return SharePayload(mode = ShareMode.URL, url = url, title = title)
        return SharePayload(mode = ShareMode.YOUTUBE, url = youtube.canonicalUrl, title = title)
    }

    /** Accepts a link that fills the whole payload, with optional punctuation. */
    private fun parseBareUrl(text: String): String? {
        val match = URL_PATTERN.matchEntire(text) ?: return null
        return match.value.trimUrl()?.takeIf { isValidHttpUrl(it) }
    }

    /**
     * Accepts a single line that ends with one link, such as
     * "Article Title - Site https://example.com/post".
     */
    private fun parseShareLine(text: String): SharePayload? {
        if (text.length > MAX_SHARE_LINE_LENGTH) return null
        if (text.any { it == '\n' || it == '\r' }) return null
        if (URL_PATTERN.findAll(text).count() != 1) return null

        val match = URL_PATTERN.find(text) ?: return null
        val url = match.value.trimUrl()?.takeIf { isValidHttpUrl(it) } ?: return null

        val prefix = text.substring(0, match.range.first).trim()
        if (prefix.isEmpty()) return null
        if (prefix.length > MAX_SHARE_TITLE_LENGTH) return null
        if (prefix.contains(". ")) return null

        val suffix = text.substring(match.range.last + 1).trim()
        if (suffix.any { !it.isTrailingUrlPunctuation() }) return null

        return SharePayload(mode = ShareMode.URL, url = url, title = prefix.trimTitleSeparators())
    }

    /** Whether [value] is a syntactically valid http(s) URL with a host. */
    fun isValidHttpUrl(value: String): Boolean {
        val parsed = value.trim().toHttpUrlOrNull() ?: return false
        return parsed.host.isNotBlank()
    }

    /** Whether [value] is a link to a single YouTube video. */
    fun isValidYouTubeUrl(value: String): Boolean = YouTubeUrl.parse(value) != null

    private fun Char.isTrailingUrlPunctuation(): Boolean = this in TRAILING_URL_PUNCTUATION || this == ')' ||
        this == ']' || this == '}' || this == '>'

    private fun String.trimUrl(): String? {
        var candidate = trim()
        while (candidate.isNotEmpty()) {
            val next = when {
                candidate.last() in TRAILING_URL_PUNCTUATION -> candidate.dropLast(1)
                hasUnbalancedClosing(candidate, '(', ')') -> candidate.dropLast(1)
                hasUnbalancedClosing(candidate, '[', ']') -> candidate.dropLast(1)
                hasUnbalancedClosing(candidate, '{', '}') -> candidate.dropLast(1)
                hasUnbalancedClosing(candidate, '<', '>') -> candidate.dropLast(1)
                else -> break
            }
            candidate = next
        }
        if (candidate.isEmpty()) return null
        return normalizeScheme(candidate)
    }

    private fun hasUnbalancedClosing(value: String, open: Char, close: Char): Boolean =
        value.endsWith(close) && value.count { it == open } < value.count { it == close }

    private fun normalizeScheme(url: String): String {
        val idx = url.indexOf("://")
        if (idx <= 0) return url
        return url.substring(0, idx).lowercase() + url.substring(idx)
    }

    private fun String.trimTitleSeparators(): String = trim().trimEnd { it in TRAILING_TITLE_SEPARATORS }.trim()
}

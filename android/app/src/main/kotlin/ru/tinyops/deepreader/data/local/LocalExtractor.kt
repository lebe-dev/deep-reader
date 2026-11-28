package ru.tinyops.deepreader.data.local

import java.io.ByteArrayOutputStream
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.SourceType

/** Content produced by an on-device extractor, ready for the local pipeline. */
data class ExtractedArticle(
    val title: String,
    val author: String,
    val lang: String,
    val canonicalUrl: String,
    val text: String,
    val contentFormat: String = ContentFormat.PLAIN,
    val sourceType: String = SourceType.ARTICLE
)

/**
 * Failure of one extraction.
 *
 * [TemporaryError] marks a condition a retry can clear: a transport fault, a
 * rate limit, or a server error. [PermanentError] marks a deterministic
 * failure, such as an unsupported scheme or a page without readable content.
 */
sealed class ExtractionError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Whether repeating the same request can succeed. */
    abstract val retryable: Boolean

    class TemporaryError(message: String, cause: Throwable? = null) : ExtractionError(message, cause) {
        override val retryable: Boolean get() = true
    }

    class PermanentError(message: String, cause: Throwable? = null) : ExtractionError(message, cause) {
        override val retryable: Boolean get() = false
    }
}

/** Fetches one URL and returns the readable content it carries. */
interface LocalExtractor {
    suspend fun extract(url: String): ExtractedArticle
}

/** User agent sent by every extractor request. */
internal const val DEEP_READER_USER_AGENT =
    "Mozilla/5.0 (compatible; DeepReader/1.0; +https://github.com/deep-reader)"

/** Bytes of a failing response body kept for offline inspection. */
internal const val MAX_ERROR_BODY_BYTES: Int = 8 * 1024

/** Media type of every JSON request body sent by the local pipeline. */
internal val JSON_MEDIA_TYPE = "application/json".toMediaType()

private const val READ_BUFFER_BYTES = 16 * 1024

/**
 * Reads at most [maxBytes] from the body, or returns null when the body is
 * longer than that.
 *
 * The declared length is checked first, so a known oversized response is
 * rejected before any of it is buffered.
 */
internal fun ResponseBody.readLimited(maxBytes: Long): ByteArray? {
    if (contentLength() > maxBytes) return null
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(READ_BUFFER_BYTES)
    byteStream().use { stream ->
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            if (out.size() + read > maxBytes) return null
            out.write(buffer, 0, read)
        }
    }
    return out.toByteArray()
}

/** The leading bytes of a failing body, decoded for the error report. */
internal fun errorSnippet(body: ByteArray): String =
    body.copyOf(minOf(body.size, MAX_ERROR_BODY_BYTES)).decodeToString()

/** The leading characters of a decoded answer, capped for the error report. */
internal fun errorSnippet(text: String): String = text.take(MAX_ERROR_BODY_BYTES)

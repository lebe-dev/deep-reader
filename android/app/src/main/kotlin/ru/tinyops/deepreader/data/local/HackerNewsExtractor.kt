package ru.tinyops.deepreader.data.local

import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import ru.tinyops.deepreader.core.comments.HnItem
import ru.tinyops.deepreader.core.comments.extractItemId
import ru.tinyops.deepreader.core.comments.hackerNewsItemUrl
import ru.tinyops.deepreader.core.comments.renderThread
import ru.tinyops.deepreader.core.comments.threadTitle
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.di.PlainOkHttpClient

/**
 * Reads Hacker News discussions through the public Algolia items API.
 *
 * The API returns a whole thread, story plus every nested comment, in one
 * request. This extractor never falls back to the web article extractors: a
 * thread that cannot be fetched stays a thread.
 */
@Singleton
class HackerNewsExtractor @Inject constructor(
    @PlainOkHttpClient client: OkHttpClient,
    private val json: Json
) : LocalExtractor {
    private val httpClient = client.newBuilder()
        .callTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    private var apiBaseUrl: String = HN_API_BASE_URL

    /** Points this extractor at [baseUrl] instead of the public API; used by tests. */
    internal fun withBaseUrl(baseUrl: String): HackerNewsExtractor = apply {
        apiBaseUrl = baseUrl.trim().trimEnd('/')
    }

    override suspend fun extract(url: String): ExtractedArticle {
        val id = extractItemId(url)
            ?: throw ExtractionError.PermanentError("Not a Hacker News item URL: $url")
        val item = fetchItem(id)
        val thread = renderThread(item)
        if (thread.text.isBlank()) {
            throw ExtractionError.PermanentError("Hacker News thread $id has no comments yet")
        }
        return ExtractedArticle(
            title = threadTitle(item),
            author = item.author.orEmpty(),
            lang = "en",
            canonicalUrl = hackerNewsItemUrl(id),
            text = thread.text,
            contentFormat = ContentFormat.MARKDOWN,
            sourceType = SourceType.COMMENTS
        )
    }

    private suspend fun fetchItem(id: String): HnItem = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$apiBaseUrl/items/$id")
            .header("Accept", "application/json")
            .get()
            .build()
        val response = try {
            httpClient.newCall(request).execute()
        } catch (error: IOException) {
            throw ExtractionError.TemporaryError("Hacker News item $id request failed", error)
        }
        response.use { fetched ->
            if (fetched.code != 200) throw itemStatusError(id, fetched.code)
            val body = fetched.body?.readLimited(MAX_BODY_BYTES)
                ?: throw ExtractionError.PermanentError(
                    "Hacker News item $id response exceeds $MAX_BODY_BYTES bytes"
                )
            decodeItem(id, body)
        }
    }

    private fun decodeItem(id: String, body: ByteArray): HnItem = try {
        json.decodeFromString(HnItem.serializer(), body.decodeToString())
    } catch (error: SerializationException) {
        throw ExtractionError.PermanentError("Hacker News item $id response could not be decoded", error)
    }

    private fun itemStatusError(id: String, status: Int): ExtractionError =
        if (status == 404 || status == 429 || status >= 500) {
            ExtractionError.TemporaryError("Hacker News item $id returned HTTP $status")
        } else {
            ExtractionError.PermanentError("Hacker News item $id returned HTTP $status")
        }
}

/** Algolia Hacker News search API root. */
private const val HN_API_BASE_URL = "https://hn.algolia.com/api/v1"

/** Largest thread response accepted; the biggest threads serialize to a few megabytes. */
private const val MAX_BODY_BYTES: Long = 32L * 1024 * 1024

private const val REQUEST_TIMEOUT_SECONDS = 30L

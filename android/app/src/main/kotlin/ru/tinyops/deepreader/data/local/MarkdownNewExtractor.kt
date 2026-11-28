package ru.tinyops.deepreader.data.local

import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import ru.tinyops.deepreader.core.markdown.isPlaceholderTitle
import ru.tinyops.deepreader.core.markdown.markdownToText
import ru.tinyops.deepreader.core.markdown.titleFromMarkdown
import ru.tinyops.deepreader.di.PlainOkHttpClient

/**
 * Converts a public page to plain text through a markdown.new compatible
 * service.
 *
 * The service fetches the page itself, so only the target scheme is validated
 * here. The response Markdown is reduced to the prose the tokenizer consumes.
 */
@Singleton
class MarkdownNewExtractor @Inject constructor(
    @PlainOkHttpClient client: OkHttpClient,
    private val json: Json
) {
    private val httpClient = client.newBuilder()
        .callTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /** Converts [url] through the service rooted at [baseUrl]. */
    suspend fun extract(url: String, baseUrl: String): ExtractedArticle = withContext(Dispatchers.IO) {
        val target = url.toHttpUrlOrNull()
            ?: throw ExtractionError.PermanentError("Unsupported URL: $url")
        val endpoint = (baseUrl.trim().trimEnd('/') + "/").toHttpUrlOrNull()
            ?: throw ExtractionError.PermanentError("Unsupported conversion service URL: $baseUrl")
        val payload = json.encodeToString(
            MarkdownNewRequest.serializer(),
            MarkdownNewRequest(url = target.toString(), method = "auto", retainImages = false)
        ).toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url(endpoint)
            .header("Accept", "application/json")
            .header("User-Agent", DEEP_READER_USER_AGENT)
            .post(payload)
            .build()
        val response = try {
            httpClient.newCall(request).execute()
        } catch (error: IOException) {
            throw ExtractionError.TemporaryError("Conversion request failed", error)
        }
        response.use { fetched ->
            readArticle(target.toString(), fetched.code, fetched.body?.readLimited(MAX_BODY_BYTES))
        }
    }

    private fun readArticle(url: String, status: Int, body: ByteArray?): ExtractedArticle {
        validateStatus(status)
        val answer = decodeAnswer(body)
        if (!answer.success) {
            throw ExtractionError.PermanentError(
                "Conversion failed: " + answer.error.ifBlank { "service reported failure" }
            )
        }
        val text = markdownToText(answer.content)
        if (text.isBlank()) {
            throw ExtractionError.PermanentError("Conversion returned empty content")
        }
        return ExtractedArticle(
            title = resolvedTitle(answer),
            author = "",
            lang = "",
            canonicalUrl = answer.url.ifBlank { url },
            text = text
        )
    }

    private fun validateStatus(status: Int) {
        if (status in 200..299) return
        throw if (status == 429 || status >= 500) {
            ExtractionError.TemporaryError("Conversion service returned HTTP $status")
        } else {
            ExtractionError.PermanentError("Conversion service returned HTTP $status")
        }
    }

    private fun decodeAnswer(body: ByteArray?): MarkdownNewResponse {
        if (body == null) {
            throw ExtractionError.PermanentError("Conversion response exceeds $MAX_BODY_BYTES bytes")
        }
        return try {
            json.decodeFromString(MarkdownNewResponse.serializer(), body.decodeToString())
        } catch (error: SerializationException) {
            throw ExtractionError.PermanentError("Conversion response could not be decoded", error)
        }
    }

    private fun resolvedTitle(answer: MarkdownNewResponse): String {
        val title = answer.title.trim()
        if (!isPlaceholderTitle(title)) return title
        return titleFromMarkdown(answer.content)
    }
}

@Serializable
private data class MarkdownNewRequest(
    val url: String,
    val method: String,
    @SerialName("retain_images") val retainImages: Boolean
)

@Serializable
private data class MarkdownNewResponse(
    val success: Boolean = false,
    val url: String = "",
    val title: String = "",
    val content: String = "",
    val error: String = ""
)

private const val MAX_BODY_BYTES: Long = 16L * 1024 * 1024

private const val REQUEST_TIMEOUT_SECONDS = 60L

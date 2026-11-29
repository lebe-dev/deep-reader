package ru.tinyops.deepreader.data.audio

import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import ru.tinyops.deepreader.core.transcript.TranscriptSegment
import ru.tinyops.deepreader.core.transcript.VideoChapter
import ru.tinyops.deepreader.data.prefs.AudioTranscriptionConfig
import ru.tinyops.deepreader.di.AudioTranscriptionOkHttpClient

/**
 * Splits a finished transcript into topical chapters with the configured chat
 * model.
 *
 * The outline runs only when the creator published no chapters and the audio
 * config names an outline model. It is best effort: a provider failure or a
 * malformed answer leaves the transcript without chapters instead of failing
 * the transcription.
 *
 * The transcription base URL and key are reused, so no second credential is
 * required.
 */
@Singleton
class TranscriptOutliner @Inject constructor(
    @AudioTranscriptionOkHttpClient private val client: OkHttpClient,
    private val json: Json
) {
    /**
     * Returns sections covering [segments], or an empty list when the feature
     * is off or the provider could not produce a usable outline.
     */
    suspend fun outline(
        config: AudioTranscriptionConfig,
        title: String,
        segments: List<TranscriptSegment>,
        durationSeconds: Int
    ): List<VideoChapter> {
        val model = config.outlineModel.trim()
        if (model.isEmpty() || segments.isEmpty()) return emptyList()
        return try {
            withContext(Dispatchers.IO) {
                val endpoint = resolveChatEndpoint(config.baseUrl)
                val duration = durationSeconds.takeIf { it > 0 } ?: segments.last().endSec.toInt()
                val sections = transcriptWindows(segments).flatMap { window ->
                    requestSections(config, model, title, endpoint, window, duration)
                }
                toChapters(sections, duration)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            // Chaptering is optional: the transcript is still worth keeping.
            emptyList()
        }
    }

    private suspend fun requestSections(
        config: AudioTranscriptionConfig,
        model: String,
        title: String,
        endpoint: String,
        segments: List<TranscriptSegment>,
        durationSeconds: Int
    ): List<OutlineSectionDto> {
        val first = postOutline(config, model, endpoint, title, segments, durationSeconds, jsonSchema = true)
        val body = if (first.isSuccessful) {
            first.body.orEmpty()
        } else {
            val retryable = first.status == HTTP_BAD_REQUEST || first.status == HTTP_UNPROCESSABLE_ENTITY
            if (!retryable) return emptyList()
            val retry = postOutline(config, model, endpoint, title, segments, durationSeconds, jsonSchema = false)
            if (!retry.isSuccessful) return emptyList()
            retry.body.orEmpty()
        }
        return decodeSections(body)
    }

    private fun postOutline(
        config: AudioTranscriptionConfig,
        model: String,
        endpoint: String,
        title: String,
        segments: List<TranscriptSegment>,
        durationSeconds: Int,
        jsonSchema: Boolean
    ): OutlineHttpResult {
        val payload = OutlineRequest(
            model = model,
            messages = listOf(
                OutlineMessage(role = ROLE_SYSTEM, content = SYSTEM_PROMPT),
                OutlineMessage(role = ROLE_USER, content = userPrompt(title, segments, durationSeconds))
            ),
            responseFormat = OutlineResponseFormat(
                type = if (jsonSchema) FORMAT_JSON_SCHEMA else FORMAT_JSON_OBJECT,
                jsonSchema = if (jsonSchema) OutlineJsonSchema(SECTIONS_SCHEMA_NAME, sectionsSchema()) else null
            )
        )
        val request = Request.Builder()
            .url(endpoint)
            .header("Accept", "application/json")
            .withOutlineHeaders(config, endpoint)
            .post(json.encodeToString(OutlineRequest.serializer(), payload).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(request).execute().use { response ->
            return OutlineHttpResult(response.code, response.body?.string())
        }
    }

    @Suppress("SwallowedException")
    private fun decodeSections(body: String): List<OutlineSectionDto> {
        val answer = runCatching {
            json.decodeFromString(OutlineResponse.serializer(), body)
        }.getOrNull()?.choices?.firstOrNull()?.message?.content ?: return emptyList()
        val raw = FENCE_REGEX.replace(answer.trim(), "").trim()
        return runCatching {
            json.decodeFromString(OutlineSections.serializer(), raw).sections
        }.getOrDefault(emptyList())
    }

    private fun userPrompt(title: String, segments: List<TranscriptSegment>, durationSeconds: Int): String {
        val lines = segments.joinToString("\n") { segment ->
            val start = segment.startSec.coerceAtLeast(0.0).toInt()
            "[${start}s] ${segment.text}"
        }
        val named = if (title.isBlank()) "" else "The video is titled \"${title.trim()}\".\n"
        return "$named The video is $durationSeconds seconds long.\n\n" +
            "Split the transcript into topical chapters. Return between 3 and 10 chapters.\n" +
            "Start every chapter at a timestamp that appears in the transcript.\n" +
            "Title each chapter with 2 to 6 words in the language of the transcript, " +
            "naming the topic rather than the words that happen to be spoken first.\n\n" +
            "Transcript:\n$lines"
    }

    private fun sectionsSchema(): JsonObject = buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
        put("required", buildJsonArray { add(JsonPrimitive("sections")) })
        put("properties", sectionsProperty())
    }

    private fun sectionsProperty(): JsonObject = buildJsonObject {
        put(
            "sections",
            buildJsonObject {
                put("type", "array")
                put("items", sectionSchema())
            }
        )
    }

    private fun sectionSchema(): JsonObject = buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
        put(
            "required",
            buildJsonArray {
                add(JsonPrimitive("start"))
                add(JsonPrimitive("title"))
            }
        )
        put(
            "properties",
            buildJsonObject {
                put(
                    "start",
                    buildJsonObject {
                        put("type", "integer")
                        put("description", "Chapter start in seconds from the beginning")
                    }
                )
                put(
                    "title",
                    buildJsonObject {
                        put("type", "string")
                        put("description", "Short chapter title")
                    }
                )
            }
        )
    }

    private fun Request.Builder.withOutlineHeaders(
        config: AudioTranscriptionConfig,
        endpoint: String
    ): Request.Builder {
        val key = config.apiKey.trim()
        if (key.isNotEmpty()) header("Authorization", "Bearer $key")
        if (isOpenRouterEndpoint(endpoint)) header("X-Title", APP_TITLE)
        return this
    }
}

/**
 * Turns raw provider sections into chapters, dropping anything that cannot be
 * placed on the timeline and keeping one section per topic.
 */
internal fun toChapters(sections: List<OutlineSectionDto>, durationSeconds: Int): List<VideoChapter> {
    val duration = durationSeconds.coerceAtLeast(0).toDouble()
    val cleaned = sections
        .mapNotNull { section ->
            val title = cleanTitle(section.title)
            if (title.isEmpty() || section.start < 0) return@mapNotNull null
            if (duration > 0 && section.start > duration) return@mapNotNull null
            section.copy(title = title)
        }
        .sortedBy { it.start }

    val unique = mutableListOf<OutlineSectionDto>()
    for (section in cleaned) {
        val previous = unique.lastOrNull()
        if (previous == null) {
            unique += section
            continue
        }
        val tooClose = section.start - previous.start < MIN_SECTION_GAP_SECONDS
        val sameTopic = section.title.equals(previous.title, ignoreCase = true)
        if (!tooClose && !sameTopic) unique += section
    }
    if (unique.size < MIN_SECTIONS) return emptyList()

    val bounded = unique.take(MAX_SECTIONS)
    return bounded.mapIndexed { index, section ->
        val start = section.start.toDouble()
        val end = bounded.getOrNull(index + 1)?.start?.toDouble() ?: maxOf(duration, start + 1.0)
        VideoChapter(startSec = start, endSec = end, title = section.title)
    }
}

/** Splits [segments] into windows that each fit one outline request. */
internal fun transcriptWindows(segments: List<TranscriptSegment>): List<List<TranscriptSegment>> {
    val windows = mutableListOf<List<TranscriptSegment>>()
    var window = mutableListOf<TranscriptSegment>()
    var length = 0
    for (segment in segments) {
        if (window.isNotEmpty() && length + segment.text.length > WINDOW_CHARS) {
            windows += window
            window = mutableListOf()
            length = 0
        }
        window += segment
        length += segment.text.length + 1
    }
    if (window.isNotEmpty()) windows += window
    return windows.ifEmpty { listOf(segments) }
}

private fun cleanTitle(raw: String): String = raw
    .replace(WHITESPACE, " ")
    .trim()
    .trimStart('#', '-', '*', '>')
    .trim()
    .take(MAX_TITLE_CHARS)

/** Resolves and validates the chat completions endpoint from the audio base URL. */
internal fun resolveChatEndpoint(baseUrl: String): String {
    val trimmed = baseUrl.trim()
    val hasWebScheme = trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    val parsed = trimmed
        .takeIf { hasWebScheme && trimmed.none { ch -> ch.isWhitespace() || ch.isISOControl() } }
        ?.toHttpUrlOrNull()
        ?.takeIf { it.host.isNotBlank() }
        ?: throw AudioTranscriptionError.ProviderError(null, "The transcription base URL is invalid")
    val normalized = parsed.toString().trimEnd('/')
    return when {
        normalized.endsWith(CHAT_PATH) -> normalized
        normalized.endsWith(TRANSCRIPTIONS_PATH) -> normalized.removeSuffix(TRANSCRIPTIONS_PATH) + CHAT_PATH
        else -> normalized + CHAT_PATH
    }
}

/** One section as the provider returned it, in seconds from the start. */
@Serializable
internal data class OutlineSectionDto(
    val start: Int = 0,
    val title: String = ""
)

@Serializable
private data class OutlineRequest(
    val model: String,
    val messages: List<OutlineMessage>,
    @SerialName("response_format") val responseFormat: OutlineResponseFormat
)

@Serializable
private data class OutlineMessage(val role: String, val content: String)

@Serializable
private data class OutlineResponseFormat(
    val type: String,
    @SerialName("json_schema") val jsonSchema: OutlineJsonSchema? = null
)

@Serializable
private data class OutlineJsonSchema(
    val name: String,
    val schema: JsonObject,
    val strict: Boolean = true
)

@Serializable
private data class OutlineResponse(val choices: List<OutlineChoice> = emptyList())

@Serializable
private data class OutlineChoice(val message: OutlineMessage? = null)

@Serializable
internal data class OutlineSections(val sections: List<OutlineSectionDto> = emptyList())

/** Status and body of one outline request. */
private data class OutlineHttpResult(val status: Int, val body: String?) {
    val isSuccessful: Boolean get() = status in 200..299
}

private const val ROLE_SYSTEM = "system"
private const val ROLE_USER = "user"
private const val FORMAT_JSON_SCHEMA = "json_schema"
private const val FORMAT_JSON_OBJECT = "json_object"
private const val SECTIONS_SCHEMA_NAME = "transcript_sections"
private const val CHAT_PATH = "/chat/completions"
private const val TRANSCRIPTIONS_PATH = "/audio/transcriptions"
private const val APP_TITLE = "Deep Reader"
private const val HTTP_BAD_REQUEST = 400
private const val HTTP_UNPROCESSABLE_ENTITY = 422

private const val WINDOW_CHARS = 20_000
private const val MIN_SECTIONS = 2
private const val MAX_SECTIONS = 30
private const val MIN_SECTION_GAP_SECONDS = 45
private const val MAX_TITLE_CHARS = 80

private val JSON_MEDIA_TYPE = "application/json".toMediaType()
private val WHITESPACE = Regex("\\s+")
private val FENCE_REGEX = Regex("^```[a-zA-Z]*\\s*|\\s*```$")

private const val SYSTEM_PROMPT =
    "You outline spoken video transcripts into topical chapters. " +
        "Answer with JSON only and never invent timestamps."

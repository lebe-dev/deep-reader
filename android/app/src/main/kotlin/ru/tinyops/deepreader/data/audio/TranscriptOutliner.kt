package ru.tinyops.deepreader.data.audio

import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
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
                val duration = durationSeconds.takeIf { it > 0 }
                    ?: maxOf(segments.last().endSec.roundToInt(), segments.last().startSec.roundToInt() + 1)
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

    private fun requestSections(
        config: AudioTranscriptionConfig,
        model: String,
        title: String,
        endpoint: String,
        segments: List<TranscriptSegment>,
        durationSeconds: Int
    ): List<OutlineSectionDto> {
        val attempts = listOf(
            OutlineResponseFormat(
                type = FORMAT_JSON_SCHEMA,
                jsonSchema = OutlineJsonSchema(SECTIONS_SCHEMA_NAME, sectionsSchema(), strict = true)
            ),
            OutlineResponseFormat(type = FORMAT_JSON_OBJECT),
            null
        )
        for (format in attempts) {
            val result = postOutline(config, model, endpoint, title, segments, durationSeconds, format)
            if (result.isSuccessful) {
                return decodeSections(result.body.orEmpty())
            }
            val retryable = result.status == HTTP_BAD_REQUEST || result.status == HTTP_UNPROCESSABLE_ENTITY
            if (!retryable) return emptyList()
        }
        return emptyList()
    }

    private fun postOutline(
        config: AudioTranscriptionConfig,
        model: String,
        endpoint: String,
        title: String,
        segments: List<TranscriptSegment>,
        durationSeconds: Int,
        responseFormat: OutlineResponseFormat?
    ): OutlineHttpResult {
        val payload = OutlineRequest(
            model = model,
            messages = listOf(
                OutlineMessage(role = ROLE_SYSTEM, content = SYSTEM_PROMPT),
                OutlineMessage(role = ROLE_USER, content = userPrompt(title, segments, durationSeconds))
            ),
            responseFormat = responseFormat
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
        return parseSectionsAnswer(json, answer)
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
            "naming the topic rather than the words that happen to be spoken first.\n" +
            "Return JSON only with a \"sections\" array of " +
            "{\"start\": <seconds>, \"title\": \"<title>\"} objects.\n\n" +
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
    @SerialName("response_format") val responseFormat: OutlineResponseFormat? = null
)

@Serializable
private data class OutlineMessage(val role: String = "", val content: String = "")

@Serializable
private data class OutlineResponseFormat(
    val type: String,
    @SerialName("json_schema") val jsonSchema: OutlineJsonSchema? = null
)

@Serializable
private data class OutlineJsonSchema(
    val name: String,
    val schema: JsonObject,
    val strict: Boolean
)

@Serializable
private data class OutlineResponse(val choices: List<OutlineChoice> = emptyList())

@Serializable
private data class OutlineChoice(val message: OutlineMessage? = null)

/** Status and body of one outline request. */
private data class OutlineHttpResult(val status: Int, val body: String?) {
    val isSuccessful: Boolean get() = status in 200..299
}

internal fun parseSectionsAnswer(json: Json, answer: String): List<OutlineSectionDto> {
    val element = parseJsonPayload(json, answer) ?: return emptyList()
    val items = when (element) {
        is JsonArray -> element
        is JsonObject -> SECTION_LIST_KEYS.firstNotNullOfOrNull { key -> element[key] as? JsonArray }
        else -> null
    } ?: return emptyList()
    return items.mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        val start = START_KEYS.firstNotNullOfOrNull { key -> parseStartSeconds(obj[key]) } ?: return@mapNotNull null
        val title = TITLE_KEYS.firstNotNullOfOrNull { key ->
            (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }
        } ?: return@mapNotNull null
        OutlineSectionDto(start = start, title = title)
    }
}

private fun parseJsonPayload(json: Json, answer: String): JsonElement? {
    val trimmed = answer.trim()
    val fenced = FENCED_BLOCK_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.trim()
    val candidates = buildList {
        if (fenced != null) add(fenced)
        add(trimmed)
        extractDelimitedJson(trimmed, '{', '}')?.let(::add)
        extractDelimitedJson(trimmed, '[', ']')?.let(::add)
    }
    return candidates.firstNotNullOfOrNull { candidate ->
        runCatching { json.parseToJsonElement(candidate) }.getOrNull()
    }
}

private fun extractDelimitedJson(text: String, open: Char, close: Char): String? {
    val start = text.indexOf(open)
    val end = text.lastIndexOf(close)
    if (start < 0 || end <= start) return null
    return text.substring(start, end + 1)
}

private fun parseStartSeconds(element: JsonElement?): Int? {
    val primitive = element as? JsonPrimitive ?: return null
    primitive.doubleOrNull?.let { return it.roundToInt() }
    val text = primitive.contentOrNull?.trim()?.removeSuffix("s")?.trim() ?: return null
    text.toDoubleOrNull()?.let { return it.roundToInt() }
    val parts = text.split(':')
    if (parts.size !in 2..3) return null
    val numbers = parts.map { it.toIntOrNull() ?: return null }
    return if (numbers.size == 2) {
        numbers[0] * SECONDS_PER_MINUTE + numbers[1]
    } else {
        numbers[0] * SECONDS_PER_HOUR + numbers[1] * SECONDS_PER_MINUTE + numbers[2]
    }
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
private const val MIN_SECTION_GAP_SECONDS = 20
private const val MAX_TITLE_CHARS = 80
private const val SECONDS_PER_MINUTE = 60
private const val SECONDS_PER_HOUR = 3_600

private val SECTION_LIST_KEYS = listOf("sections", "chapters", "outline", "topics", "items")
private val START_KEYS = listOf("start", "start_sec", "startSec", "start_seconds", "timestamp", "time")
private val TITLE_KEYS = listOf("title", "topic", "name", "heading")
private val JSON_MEDIA_TYPE = "application/json".toMediaType()
private val WHITESPACE = Regex("\\s+")
private val FENCED_BLOCK_REGEX = Regex("```(?:[a-zA-Z0-9_-]+)?\\s*([\\s\\S]*?)```")

private const val SYSTEM_PROMPT =
    "You outline spoken video transcripts into topical chapters. " +
        "Answer with JSON only and never invent timestamps."

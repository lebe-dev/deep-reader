package ru.tinyops.deepreader.data.audio

import java.io.File
import java.io.IOException
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import ru.tinyops.deepreader.data.prefs.AudioTranscriptionConfig
import ru.tinyops.deepreader.di.AudioTranscriptionOkHttpClient

/**
 * Direct client for OpenAI-compatible and OpenRouter audio transcription endpoints.
 *
 * The device talks to the user-configured provider itself, so the client relies
 * on a dedicated HTTP stack without the Deep Reader interceptors. A chunk is
 * sent as verbose multipart first. When a provider rejects that shape, the
 * client retries once with a plain JSON answer and, on OpenRouter, with an
 * inline `input_audio` body. Transient failures are retried with exponential
 * backoff before a typed error reaches the caller.
 *
 * The client keeps no log of requests or answers: API keys and transcript text
 * stay out of diagnostics.
 */
@Suppress("TooManyFunctions")
@Singleton
class AudioTranscriptionClient internal constructor(
    private val client: OkHttpClient,
    private val json: Json,
    private val pause: suspend (Long) -> Unit
) {
    @Inject
    constructor(
        @AudioTranscriptionOkHttpClient client: OkHttpClient,
        json: Json
    ) : this(client, json, { millis -> delay(millis) })

    /**
     * Transcribes one in-memory audio chunk.
     *
     * @param audio encoded chunk bytes, MP3 by default.
     * @param chunkDurationSec duration of the chunk in seconds; a provider answer
     * without segments becomes one segment spanning the whole chunk.
     * @param prompt continuity hint, usually the tail of the previous chunk.
     * @return chunk-relative segments that the caller shifts by its offset.
     */
    suspend fun transcribeChunk(
        config: AudioTranscriptionConfig,
        audio: ByteArray,
        chunkDurationSec: Double,
        prompt: String? = null,
        fileName: String = DEFAULT_FILE_NAME
    ): AudioChunkTranscript = transcribeSource(
        config = config,
        source = AudioSource.Bytes(audio, fileName),
        chunkDurationSec = chunkDurationSec,
        prompt = prompt
    )

    /**
     * Transcribes one audio chunk stored on disk, streaming multipart uploads
     * directly from [audioFile] without loading the whole file into memory.
     */
    suspend fun transcribeChunkFile(
        config: AudioTranscriptionConfig,
        audioFile: File,
        chunkDurationSec: Double,
        prompt: String? = null
    ): AudioChunkTranscript = transcribeSource(
        config = config,
        source = AudioSource.DiskFile(audioFile),
        chunkDurationSec = chunkDurationSec,
        prompt = prompt
    )

    /**
     * Checks whether the configured provider accepts the key and the model.
     *
     * The request uploads a short silent WAV and runs without retries, so the
     * settings screen reports the real answer immediately. On OpenRouter, a
     * multipart rejection falls back once to the inline `input_audio` body.
     */
    @Suppress("SwallowedException")
    suspend fun testConnection(config: AudioTranscriptionConfig): TestConnectionResult = withContext(Dispatchers.IO) {
        val wav = SilentWavGenerator.silentWav()
        val (endpoint, multipartRequest) = try {
            val resolved = resolveTranscriptionEndpoint(config.baseUrl)
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(FIELD_FILE, SILENCE_FILE_NAME, wav.toRequestBody(WAV_MEDIA_TYPE))
                .addFormDataPart(FIELD_MODEL, config.model.trim())
                .addFormDataPart(FIELD_RESPONSE_FORMAT, RESPONSE_FORMAT_JSON)
                .addLanguage(config)
                .build()
            val request = Request.Builder()
                .url(resolved)
                .withProviderHeaders(config, resolved)
                .post(body)
                .build()
            resolved to request
        } catch (error: AudioTranscriptionError) {
            return@withContext TestConnectionResult.Error(error.message.orEmpty())
        }

        val first = runTestCall(multipartRequest)
        if (first is TestProbeOutcome.Rejected && isOpenRouterEndpoint(endpoint)) {
            val fallbackRequest = try {
                Request.Builder()
                    .url(endpoint)
                    .withProviderHeaders(config, endpoint)
                    .post(openRouterBody(config, wav, OPENROUTER_WAV_FORMAT))
                    .build()
            } catch (error: AudioTranscriptionError) {
                return@withContext TestConnectionResult.Error(error.message.orEmpty())
            }
            return@withContext runTestCall(fallbackRequest).toResult()
        }
        first.toResult()
    }

    @Suppress("SwallowedException")
    private suspend fun runTestCall(request: Request): TestProbeOutcome = try {
        client.newCall(request).awaitResponse().use { response ->
            val status = response.code
            when {
                response.isSuccessful -> TestProbeOutcome.Done(TestConnectionResult.Ok)
                status == HTTP_UNAUTHORIZED || status == HTTP_FORBIDDEN ->
                    TestProbeOutcome.Done(TestConnectionResult.Unauthorized)
                status == HTTP_NOT_FOUND -> TestProbeOutcome.Done(TestConnectionResult.ModelNotFound)
                isRejectedStatus(status) -> TestProbeOutcome.Rejected(status)
                else -> TestProbeOutcome.Done(TestConnectionResult.Error("The provider returned HTTP $status"))
            }
        }
    } catch (error: IOException) {
        currentCoroutineContext().ensureActive()
        TestProbeOutcome.Done(TestConnectionResult.Unreachable)
    }

    private suspend fun transcribeSource(
        config: AudioTranscriptionConfig,
        source: AudioSource,
        chunkDurationSec: Double,
        prompt: String?
    ): AudioChunkTranscript = withContext(Dispatchers.IO) {
        val endpoint = resolveTranscriptionEndpoint(config.baseUrl)
        val formats = buildList {
            add(RequestFormat.VERBOSE_MULTIPART)
            add(RequestFormat.SIMPLE_MULTIPART)
            if (isOpenRouterEndpoint(endpoint) && source.sizeBytes <= MAX_INPUT_AUDIO_BYTES) {
                add(RequestFormat.OPENROUTER_JSON)
            }
        }
        var lastRejection: AudioTranscriptionError? = null
        for (format in formats) {
            val outcome = sendWithRetries { buildRequest(format, config, endpoint, source, prompt) }
            when (outcome) {
                is Outcome.Success -> return@withContext decode(outcome.body, chunkDurationSec)
                is Outcome.Rejected -> lastRejection = AudioTranscriptionError.ProviderError(
                    outcome.status,
                    "The provider rejected the request with HTTP ${outcome.status}"
                )
                is Outcome.Error -> throw outcome.error
            }
        }
        throw lastRejection ?: AudioTranscriptionError.ProviderError(null, REJECTED_MESSAGE)
    }

    private suspend fun sendWithRetries(request: () -> Request): Outcome {
        var retries = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val outcome = send(request())
            if (outcome !is Outcome.Transient) {
                return outcome
            }
            if (retries >= MAX_RETRIES) {
                throw outcome.error
            }
            pause(outcome.retryAfterMillis ?: retryDelaysMillis[retries])
            retries++
        }
    }

    private suspend fun send(request: Request): Outcome = try {
        client.newCall(request).awaitResponse().use { response -> classify(response) }
    } catch (error: IOException) {
        currentCoroutineContext().ensureActive()
        Outcome.Transient(AudioTranscriptionError.NetworkError(error), null)
    }

    private fun classify(response: Response): Outcome {
        val status = response.code
        return when {
            response.isSuccessful -> {
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) {
                    Outcome.Transient(AudioTranscriptionError.ProviderError(status, EMPTY_RESPONSE_MESSAGE), null)
                } else {
                    Outcome.Success(body)
                }
            }
            status == HTTP_UNAUTHORIZED || status == HTTP_FORBIDDEN ->
                Outcome.Failure(AudioTranscriptionError.Unauthorized())
            status == HTTP_NOT_FOUND -> Outcome.Failure(AudioTranscriptionError.ModelNotFound())
            status == HTTP_PAYLOAD_TOO_LARGE -> Outcome.Failure(AudioTranscriptionError.PayloadTooLarge())
            status == HTTP_TOO_MANY_REQUESTS -> {
                val retryAfterMillis = retryAfterMillis(response)
                Outcome.Transient(
                    AudioTranscriptionError.RateLimited(retryAfterMillis?.div(MILLIS_PER_SECOND)),
                    retryAfterMillis
                )
            }
            isRejectedStatus(status) -> Outcome.Rejected(status)
            status >= HTTP_SERVER_ERROR -> Outcome.Transient(
                AudioTranscriptionError.ProviderError(status, "The provider returned HTTP $status"),
                null
            )
            else -> Outcome.Failure(AudioTranscriptionError.ProviderError(status, "The provider returned HTTP $status"))
        }
    }

    private fun isRejectedStatus(status: Int): Boolean =
        status == HTTP_BAD_REQUEST || status == HTTP_UNSUPPORTED_MEDIA_TYPE || status == HTTP_UNPROCESSABLE_ENTITY

    private fun retryAfterMillis(response: Response): Long? {
        val seconds = response.header(HEADER_RETRY_AFTER)?.trim()?.toLongOrNull() ?: return null
        return (seconds * MILLIS_PER_SECOND).coerceIn(0L, MAX_RETRY_AFTER_MILLIS)
    }

    private fun buildRequest(
        format: RequestFormat,
        config: AudioTranscriptionConfig,
        endpoint: String,
        source: AudioSource,
        prompt: String?
    ): Request {
        val body = when (format) {
            RequestFormat.VERBOSE_MULTIPART -> multipartBody(config, source, prompt, verbose = true)
            RequestFormat.SIMPLE_MULTIPART -> multipartBody(config, source, prompt, verbose = false)
            RequestFormat.OPENROUTER_JSON -> openRouterBody(config, source.readBytes(), OPENROUTER_AUDIO_FORMAT)
        }
        return Request.Builder()
            .url(endpoint)
            .withProviderHeaders(config, endpoint)
            .post(body)
            .build()
    }

    private fun multipartBody(
        config: AudioTranscriptionConfig,
        source: AudioSource,
        prompt: String?,
        verbose: Boolean
    ): RequestBody {
        val builder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(FIELD_FILE, source.fileName, source.asMp3RequestBody())
            .addFormDataPart(FIELD_MODEL, config.model.trim())
            .addFormDataPart(
                FIELD_RESPONSE_FORMAT,
                if (verbose) RESPONSE_FORMAT_VERBOSE_JSON else RESPONSE_FORMAT_JSON
            )
            .addLanguage(config)
        if (verbose) {
            builder.addFormDataPart(FIELD_TIMESTAMP_GRANULARITIES, TIMESTAMP_GRANULARITY_SEGMENT)
        }
        val trimmedPrompt = prompt?.trim().orEmpty()
        if (trimmedPrompt.isNotEmpty()) {
            builder.addFormDataPart(FIELD_PROMPT, trimmedPrompt)
        }
        return builder.build()
    }

    private fun openRouterBody(config: AudioTranscriptionConfig, audio: ByteArray, format: String): RequestBody {
        val payload = OpenRouterAudioRequest(
            model = config.model.trim(),
            inputAudio = OpenRouterInputAudio(
                data = Base64.getEncoder().encodeToString(audio),
                format = format
            )
        )
        return json.encodeToString(OpenRouterAudioRequest.serializer(), payload).toRequestBody(JSON_MEDIA_TYPE)
    }

    // Raw SerializationException messages can carry response snippets, so they
    // are never forwarded as causes to callers or telemetry.
    @Suppress("SwallowedException")
    private fun decode(body: String, chunkDurationSec: Double): AudioChunkTranscript {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        val response = root
            ?.takeIf { "text" in it || "segments" in it }
            ?.let { decodeTranscriptPayload(body) }
            ?: throw AudioTranscriptionError.ProviderError(null, MALFORMED_RESPONSE_MESSAGE)
        val text = response.text.trim()
        val segments = response.segments.orEmpty().mapNotNull { segment ->
            val segmentText = segment.text.trim()
            if (segmentText.isEmpty()) {
                null
            } else {
                AudioTranscriptSegment(startSec = segment.start, endSec = segment.end, text = segmentText)
            }
        }
        val resolvedSegments = if (segments.isEmpty() && text.isNotEmpty()) {
            splitUntimedText(text, chunkDurationSec)
        } else {
            segments
        }
        return AudioChunkTranscript(
            text = text.ifEmpty { resolvedSegments.joinToString(separator = " ") { it.text } },
            segments = resolvedSegments
        )
    }

    @Suppress("SwallowedException")
    private fun decodeTranscriptPayload(body: String): VerboseTranscriptionResponse? = try {
        json.decodeFromString(VerboseTranscriptionResponse.serializer(), body)
    } catch (verboseError: SerializationException) {
        try {
            val plain = json.decodeFromString(SimpleTranscriptionResponse.serializer(), body)
            VerboseTranscriptionResponse(text = plain.text)
        } catch (plainError: SerializationException) {
            null
        }
    }
}

/** Suspends until [Call] completes and cancels the underlying call when the coroutine cancels. */
private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) {
                    continuation.resume(response)
                } else {
                    response.close()
                }
            }
        }
    )
}

/** Audio chunk payload, either in memory or streamed from disk. */
private sealed interface AudioSource {
    val fileName: String
    val sizeBytes: Long
    fun asMp3RequestBody(): RequestBody
    fun readBytes(): ByteArray

    class Bytes(private val bytes: ByteArray, override val fileName: String) : AudioSource {
        override val sizeBytes: Long get() = bytes.size.toLong()
        override fun asMp3RequestBody(): RequestBody = bytes.toRequestBody(MP3_MEDIA_TYPE)
        override fun readBytes(): ByteArray = bytes
    }

    class DiskFile(private val file: File) : AudioSource {
        override val fileName: String get() = file.name
        override val sizeBytes: Long get() = file.length()
        override fun asMp3RequestBody(): RequestBody = file.asRequestBody(MP3_MEDIA_TYPE)
        override fun readBytes(): ByteArray = file.readBytes()
    }
}

/** Resolves and validates the transcription endpoint from a configured base URL. */
internal fun resolveTranscriptionEndpoint(baseUrl: String): String {
    val trimmed = baseUrl.trim()
    if (trimmed.isEmpty()) {
        throw AudioTranscriptionError.ProviderError(null, "The transcription base URL is empty")
    }
    val hasWebScheme = trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    val parsedBase = trimmed
        .takeIf { hasWebScheme && trimmed.none { ch -> ch.isWhitespace() || ch.isISOControl() } }
        ?.toHttpUrlOrNull()
        ?.takeIf { it.host.isNotBlank() }
        ?: throw AudioTranscriptionError.ProviderError(null, "The transcription base URL is invalid")
    val normalized = parsedBase.toString().trimEnd('/')
    return if (normalized.endsWith(TRANSCRIPTIONS_PATH)) normalized else normalized + TRANSCRIPTIONS_PATH
}

/** Whether [endpoint] points at OpenRouter, which wants its own request shape. */
internal fun isOpenRouterEndpoint(endpoint: String): Boolean {
    val host = endpoint.toHttpUrlOrNull()?.host ?: return false
    return host == OPENROUTER_HOST || host.endsWith(".$OPENROUTER_HOST")
}

private fun Request.Builder.withProviderHeaders(config: AudioTranscriptionConfig, endpoint: String): Request.Builder {
    val key = config.apiKey.trim()
    if (key.isNotEmpty()) {
        if (!isValidHeaderValue(key)) {
            throw AudioTranscriptionError.ProviderError(null, INVALID_API_KEY_MESSAGE)
        }
        header(HEADER_AUTHORIZATION, "Bearer $key")
    }
    if (isOpenRouterEndpoint(endpoint)) {
        header(HEADER_TITLE, APP_TITLE)
    }
    return this
}

private fun isValidHeaderValue(value: String): Boolean = value.all { ch -> ch == '\t' || ch in '\u0020'..'\u007e' }

private fun MultipartBody.Builder.addLanguage(config: AudioTranscriptionConfig): MultipartBody.Builder {
    val language = config.language.trim()
    if (language.isNotEmpty() && !language.equals(AudioTranscriptionConfig.LANGUAGE_AUTO, ignoreCase = true)) {
        addFormDataPart(FIELD_LANGUAGE, language)
    }
    return this
}

/** Request shapes tried in order until one is accepted. */
private enum class RequestFormat { VERBOSE_MULTIPART, SIMPLE_MULTIPART, OPENROUTER_JSON }

/** Outcome of one connection probe request before optional OpenRouter fallback. */
private sealed interface TestProbeOutcome {
    data class Done(val result: TestConnectionResult) : TestProbeOutcome
    data class Rejected(val status: Int) : TestProbeOutcome

    fun toResult(): TestConnectionResult = when (this) {
        is Done -> result
        is Rejected -> TestConnectionResult.Error("The provider returned HTTP $status")
    }
}

/** One classified provider answer. */
private sealed interface Outcome {
    data class Success(val body: String) : Outcome
    data class Rejected(val status: Int) : Outcome
    sealed interface Error : Outcome {
        val error: AudioTranscriptionError
    }
    data class Failure(override val error: AudioTranscriptionError) : Error
    data class Transient(
        override val error: AudioTranscriptionError,
        val retryAfterMillis: Long?
    ) : Error
}

private const val TRANSCRIPTIONS_PATH = "/audio/transcriptions"
private const val OPENROUTER_HOST = "openrouter.ai"
private const val OPENROUTER_AUDIO_FORMAT = "mp3"
private const val OPENROUTER_WAV_FORMAT = "wav"
private const val APP_TITLE = "Deep Reader"
private const val DEFAULT_FILE_NAME = "chunk.mp3"
private const val SILENCE_FILE_NAME = "silence.wav"

private const val FIELD_FILE = "file"
private const val FIELD_MODEL = "model"
private const val FIELD_RESPONSE_FORMAT = "response_format"
private const val FIELD_LANGUAGE = "language"
private const val FIELD_PROMPT = "prompt"
private const val FIELD_TIMESTAMP_GRANULARITIES = "timestamp_granularities[]"
private const val RESPONSE_FORMAT_VERBOSE_JSON = "verbose_json"
private const val RESPONSE_FORMAT_JSON = "json"
private const val TIMESTAMP_GRANULARITY_SEGMENT = "segment"

private const val HEADER_AUTHORIZATION = "Authorization"
private const val HEADER_TITLE = "X-Title"
private const val HEADER_RETRY_AFTER = "Retry-After"

private const val HTTP_BAD_REQUEST = 400
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
private const val HTTP_NOT_FOUND = 404
private const val HTTP_PAYLOAD_TOO_LARGE = 413
private const val HTTP_UNSUPPORTED_MEDIA_TYPE = 415
private const val HTTP_UNPROCESSABLE_ENTITY = 422
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val HTTP_SERVER_ERROR = 500

private const val MAX_RETRIES = 3
private const val MILLIS_PER_SECOND = 1_000L
private const val MAX_RETRY_AFTER_MILLIS = 60_000L
private const val MAX_INPUT_AUDIO_BYTES = 10 * 1024 * 1024
private const val MAX_UNTIMED_SEGMENT_CHARS = 240
private const val TARGET_UNTIMED_SEGMENT_CHARS = 200
private const val MIN_SPLIT_DURATION_SECONDS = 10.0

private const val EMPTY_RESPONSE_MESSAGE = "The provider returned an empty response"
private const val MALFORMED_RESPONSE_MESSAGE = "The provider response could not be read"
private const val REJECTED_MESSAGE = "The provider rejected the transcription request"
private const val INVALID_API_KEY_MESSAGE = "The API key contains unsupported characters"

private val retryDelaysMillis = longArrayOf(2_000L, 6_000L, 18_000L)
private val SENTENCE_BOUNDARY_REGEX = Regex("""([.!?…]["'”’»)\]]*)\s+""")
private val WHITESPACE_REGEX = Regex("\\s+")
private val MP3_MEDIA_TYPE = "audio/mpeg".toMediaType()
private val WAV_MEDIA_TYPE = "audio/wav".toMediaType()
private val JSON_MEDIA_TYPE = "application/json".toMediaType()

/**
 * Splits a plain-text transcript returned without segment timestamps into
 * sentence pieces with proportional offsets so outlining and chapter grouping
 * still work when the transcription endpoint omits `segments`.
 */
internal fun splitUntimedText(text: String, chunkDurationSec: Double): List<AudioTranscriptSegment> {
    val normalized = text.trim().replace(WHITESPACE_REGEX, " ")
    if (normalized.isEmpty()) return emptyList()
    val duration = chunkDurationSec.coerceAtLeast(0.0)
    val pieces = splitSentencesOrChunks(normalized, duration)
    if (pieces.size <= 1) {
        return listOf(AudioTranscriptSegment(startSec = 0.0, endSec = duration, text = normalized))
    }
    val totalChars = pieces.sumOf { it.length }.coerceAtLeast(1).toDouble()
    var consumedChars = 0
    return pieces.map { piece ->
        val start = duration * (consumedChars / totalChars)
        consumedChars += piece.length
        val end = duration * (consumedChars / totalChars)
        AudioTranscriptSegment(startSec = start, endSec = end, text = piece)
    }
}

private fun splitSentencesOrChunks(text: String, durationSec: Double): List<String> {
    val sentences = text.replace(SENTENCE_BOUNDARY_REGEX) { match ->
        "${match.groupValues[1]}\u0000"
    }.split('\u0000')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    if (sentences.size > 1) return sentences
    if (text.length <= MAX_UNTIMED_SEGMENT_CHARS || durationSec < MIN_SPLIT_DURATION_SECONDS) {
        return listOf(text)
    }
    val chunks = mutableListOf<String>()
    val current = StringBuilder()
    for (word in text.split(' ')) {
        if (current.isNotEmpty() && current.length + 1 + word.length > TARGET_UNTIMED_SEGMENT_CHARS) {
            chunks += current.toString()
            current.clear()
        }
        if (current.isNotEmpty()) current.append(' ')
        current.append(word)
    }
    if (current.isNotEmpty()) chunks += current.toString()
    return chunks
}

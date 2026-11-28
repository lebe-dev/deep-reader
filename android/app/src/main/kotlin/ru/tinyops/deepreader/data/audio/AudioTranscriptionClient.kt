package ru.tinyops.deepreader.data.audio

import java.io.IOException
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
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
     * Transcribes one audio chunk.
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
    ): AudioChunkTranscript = withContext(Dispatchers.IO) {
        val endpoint = resolveTranscriptionEndpoint(config.baseUrl)
        transcribeOnce(config, endpoint, audio, chunkDurationSec, prompt, fileName)
    }

    /**
     * Checks whether the configured provider accepts the key and the model.
     *
     * The request uploads a short silent WAV and runs without retries, so the
     * settings screen reports the real answer immediately.
     */
    @Suppress("SwallowedException")
    suspend fun testConnection(config: AudioTranscriptionConfig): TestConnectionResult = withContext(Dispatchers.IO) {
        val endpoint = try {
            resolveTranscriptionEndpoint(config.baseUrl)
        } catch (error: AudioTranscriptionError) {
            return@withContext TestConnectionResult.Error(error.message.orEmpty())
        }
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                FIELD_FILE,
                SILENCE_FILE_NAME,
                SilentWavGenerator.silentWav().toRequestBody(WAV_MEDIA_TYPE)
            )
            .addFormDataPart(FIELD_MODEL, config.model.trim())
            .addFormDataPart(FIELD_RESPONSE_FORMAT, RESPONSE_FORMAT_JSON)
            .addLanguage(config)
            .build()
        val request = Request.Builder()
            .url(endpoint)
            .withProviderHeaders(config, endpoint)
            .post(body)
            .build()
        try {
            client.newCall(request).execute().use { response ->
                when {
                    response.isSuccessful -> TestConnectionResult.Ok
                    response.code == HTTP_UNAUTHORIZED || response.code == HTTP_FORBIDDEN ->
                        TestConnectionResult.Unauthorized
                    response.code == HTTP_NOT_FOUND -> TestConnectionResult.ModelNotFound
                    else -> TestConnectionResult.Error("The provider returned HTTP ${response.code}")
                }
            }
        } catch (error: IOException) {
            TestConnectionResult.Unreachable
        }
    }

    private suspend fun transcribeOnce(
        config: AudioTranscriptionConfig,
        endpoint: String,
        audio: ByteArray,
        chunkDurationSec: Double,
        prompt: String?,
        fileName: String
    ): AudioChunkTranscript {
        val formats = buildList {
            add(RequestFormat.VERBOSE_MULTIPART)
            add(RequestFormat.SIMPLE_MULTIPART)
            if (isOpenRouterEndpoint(endpoint) && audio.size <= MAX_INPUT_AUDIO_BYTES) {
                add(RequestFormat.OPENROUTER_JSON)
            }
        }
        var lastRejection: AudioTranscriptionError? = null
        for (format in formats) {
            val outcome = sendWithRetries { buildRequest(format, config, endpoint, audio, fileName, prompt) }
            when (outcome) {
                is Outcome.Success -> return decode(outcome.body, chunkDurationSec)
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

    private fun send(request: Request): Outcome = try {
        client.newCall(request).execute().use { response -> classify(response) }
    } catch (error: IOException) {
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
            status == HTTP_BAD_REQUEST || status == HTTP_UNSUPPORTED_MEDIA_TYPE ||
                status == HTTP_UNPROCESSABLE_ENTITY -> Outcome.Rejected(status)
            status >= HTTP_SERVER_ERROR -> Outcome.Transient(
                AudioTranscriptionError.ProviderError(status, "The provider returned HTTP $status"),
                null
            )
            else -> Outcome.Failure(AudioTranscriptionError.ProviderError(status, "The provider returned HTTP $status"))
        }
    }

    private fun retryAfterMillis(response: Response): Long? {
        val seconds = response.header(HEADER_RETRY_AFTER)?.trim()?.toLongOrNull() ?: return null
        return (seconds * MILLIS_PER_SECOND).coerceIn(0L, MAX_RETRY_AFTER_MILLIS)
    }

    private fun buildRequest(
        format: RequestFormat,
        config: AudioTranscriptionConfig,
        endpoint: String,
        audio: ByteArray,
        fileName: String,
        prompt: String?
    ): Request {
        val body = when (format) {
            RequestFormat.VERBOSE_MULTIPART -> multipartBody(config, audio, fileName, prompt, verbose = true)
            RequestFormat.SIMPLE_MULTIPART -> multipartBody(config, audio, fileName, prompt, verbose = false)
            RequestFormat.OPENROUTER_JSON -> openRouterBody(config, audio)
        }
        return Request.Builder()
            .url(endpoint)
            .withProviderHeaders(config, endpoint)
            .post(body)
            .build()
    }

    private fun multipartBody(
        config: AudioTranscriptionConfig,
        audio: ByteArray,
        fileName: String,
        prompt: String?,
        verbose: Boolean
    ): RequestBody {
        val builder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(FIELD_FILE, fileName, audio.toRequestBody(MP3_MEDIA_TYPE))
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

    private fun openRouterBody(config: AudioTranscriptionConfig, audio: ByteArray): RequestBody {
        val payload = OpenRouterAudioRequest(
            model = config.model.trim(),
            inputAudio = OpenRouterInputAudio(
                data = Base64.getEncoder().encodeToString(audio),
                format = OPENROUTER_AUDIO_FORMAT
            )
        )
        return json.encodeToString(OpenRouterAudioRequest.serializer(), payload).toRequestBody(JSON_MEDIA_TYPE)
    }

    private fun decode(body: String, chunkDurationSec: Double): AudioChunkTranscript {
        val response = try {
            json.decodeFromString(VerboseTranscriptionResponse.serializer(), body)
        } catch (verboseError: SerializationException) {
            val plain = try {
                json.decodeFromString(SimpleTranscriptionResponse.serializer(), body)
            } catch (plainError: SerializationException) {
                plainError.addSuppressed(verboseError)
                throw AudioTranscriptionError.ProviderError(null, MALFORMED_RESPONSE_MESSAGE, plainError)
            }
            VerboseTranscriptionResponse(text = plain.text)
        }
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
            listOf(AudioTranscriptSegment(startSec = 0.0, endSec = chunkDurationSec.coerceAtLeast(0.0), text = text))
        } else {
            segments
        }
        if (resolvedSegments.isEmpty()) {
            throw AudioTranscriptionError.ProviderError(null, EMPTY_TRANSCRIPT_MESSAGE)
        }
        return AudioChunkTranscript(
            text = text.ifEmpty { resolvedSegments.joinToString(separator = " ") { it.text } },
            segments = resolvedSegments
        )
    }
}

/** Resolves the transcription endpoint from a configured base URL. */
internal fun resolveTranscriptionEndpoint(baseUrl: String): String {
    val trimmed = baseUrl.trim().trimEnd('/')
    if (trimmed.isEmpty()) {
        throw AudioTranscriptionError.ProviderError(null, "The transcription base URL is empty")
    }
    return if (trimmed.endsWith(TRANSCRIPTIONS_PATH)) trimmed else trimmed + TRANSCRIPTIONS_PATH
}

/** Whether [endpoint] points at OpenRouter, which wants its own request shape. */
internal fun isOpenRouterEndpoint(endpoint: String): Boolean {
    val host = endpoint.toHttpUrlOrNull()?.host ?: return false
    return host == OPENROUTER_HOST || host.endsWith(".$OPENROUTER_HOST")
}

private fun Request.Builder.withProviderHeaders(config: AudioTranscriptionConfig, endpoint: String): Request.Builder {
    val key = config.apiKey.trim()
    if (key.isNotEmpty()) {
        header(HEADER_AUTHORIZATION, "Bearer $key")
    }
    if (isOpenRouterEndpoint(endpoint)) {
        header(HEADER_TITLE, APP_TITLE)
    }
    return this
}

private fun MultipartBody.Builder.addLanguage(config: AudioTranscriptionConfig): MultipartBody.Builder {
    val language = config.language.trim()
    if (language.isNotEmpty() && !language.equals(AudioTranscriptionConfig.LANGUAGE_AUTO, ignoreCase = true)) {
        addFormDataPart(FIELD_LANGUAGE, language)
    }
    return this
}

/** Request shapes tried in order until one is accepted. */
private enum class RequestFormat { VERBOSE_MULTIPART, SIMPLE_MULTIPART, OPENROUTER_JSON }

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

private const val EMPTY_RESPONSE_MESSAGE = "The provider returned an empty response"
private const val MALFORMED_RESPONSE_MESSAGE = "The provider response could not be read"
private const val EMPTY_TRANSCRIPT_MESSAGE = "The provider returned an empty transcript"
private const val REJECTED_MESSAGE = "The provider rejected the transcription request"

private val retryDelaysMillis = longArrayOf(2_000L, 6_000L, 18_000L)
private val MP3_MEDIA_TYPE = "audio/mpeg".toMediaType()
private val WAV_MEDIA_TYPE = "audio/wav".toMediaType()
private val JSON_MEDIA_TYPE = "application/json".toMediaType()

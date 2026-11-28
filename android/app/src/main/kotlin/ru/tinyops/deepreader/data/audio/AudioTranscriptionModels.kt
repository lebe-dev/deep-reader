package ru.tinyops.deepreader.data.audio

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * One transcribed span in chunk-relative seconds.
 *
 * The caller shifts [startSec] and [endSec] by the chunk offset to place the
 * span on the video timeline.
 */
data class AudioTranscriptSegment(
    val startSec: Double,
    val endSec: Double,
    val text: String
)

/**
 * The transcript of one audio chunk.
 *
 * [segments] may be empty for a silent or music-only chunk. When a provider
 * returns only text, [segments] holds a single segment spanning the whole
 * chunk. [text] is the provider answer or the joined segments when the answer
 * had no text of its own.
 */
data class AudioChunkTranscript(
    val text: String,
    val segments: List<AudioTranscriptSegment>
)

/**
 * Failure of a transcription request or a connection test.
 *
 * Messages are built for display and never carry the API key, the endpoint URL,
 * or transcript text.
 */
sealed class AudioTranscriptionError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** The provider rejected the API key (HTTP 401 or 403). */
    class Unauthorized : AudioTranscriptionError("The transcription provider rejected the API key")

    /** The provider does not know the configured model (HTTP 404). */
    class ModelNotFound : AudioTranscriptionError("The transcription model was not found")

    /** The audio chunk exceeds the provider payload limit (HTTP 413). */
    class PayloadTooLarge : AudioTranscriptionError("The audio chunk exceeds the provider payload limit")

    /** The provider rate limit was reached (HTTP 429) and retries ran out. */
    class RateLimited(val retryAfterSeconds: Long? = null) :
        AudioTranscriptionError("The transcription provider rate limit was reached")

    /** The HTTP exchange failed before a status arrived, such as a timeout or no network. */
    class NetworkError(cause: Throwable?) :
        AudioTranscriptionError("The transcription provider could not be reached", cause)

    /**
     * Any other provider answer: a rejected request, a server error that
     * outlived the retries, or a body that could not be read.
     */
    class ProviderError(val httpStatus: Int?, message: String, cause: Throwable? = null) :
        AudioTranscriptionError(message, cause)
}

/** Outcome of a provider connectivity check from the settings screen. */
sealed interface TestConnectionResult {
    /** The provider accepted the credentials and the model. */
    data object Ok : TestConnectionResult

    /** The provider rejected the API key. */
    data object Unauthorized : TestConnectionResult

    /** The provider does not know the configured model. */
    data object ModelNotFound : TestConnectionResult

    /** The host could not be reached at all. */
    data object Unreachable : TestConnectionResult

    /** Any other failure; [message] is display-safe. */
    data class Error(val message: String) : TestConnectionResult
}

/** Answer of a `verbose_json` transcription request. */
@Serializable
data class VerboseTranscriptionResponse(
    val text: String = "",
    val segments: List<WhisperSegmentDto>? = null
)

/** One timed span of a `verbose_json` answer. */
@Serializable
data class WhisperSegmentDto(
    val start: Double = 0.0,
    val end: Double = 0.0,
    val text: String = ""
)

/** Answer of a plain `json` transcription request. */
@Serializable
data class SimpleTranscriptionResponse(
    val text: String = ""
)

/** OpenRouter body carrying the audio inline instead of as a multipart part. */
@Serializable
data class OpenRouterAudioRequest(
    val model: String,
    @SerialName("input_audio") val inputAudio: OpenRouterInputAudio
)

/** Base64 audio payload of an OpenRouter transcription request. */
@Serializable
data class OpenRouterInputAudio(
    val data: String,
    val format: String
)

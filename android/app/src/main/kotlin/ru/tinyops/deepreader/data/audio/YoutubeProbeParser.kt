package ru.tinyops.deepreader.data.audio

import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import ru.tinyops.deepreader.core.transcript.VideoChapter

/**
 * Metadata extracted from a yt-dlp JSON probe.
 *
 * [durationSeconds] is the full video duration and [chapters] is empty when the
 * creator did not publish chapters.
 */
data class VideoProbeMetadata(
    val videoId: String,
    val title: String,
    val author: String,
    val durationSeconds: Int,
    val isLive: Boolean,
    val chapters: List<VideoChapter>
)

/** One ordered audio chunk with its playback offset inside the video. */
data class AudioChunkSpec(
    val index: Int,
    val filePath: String,
    val offsetSeconds: Double,
    val durationSeconds: Double,
    val sizeBytes: Long
)

/** One measured audio file, used to build the chunk manifest. */
data class AudioChunkInput(
    val filePath: String,
    val durationSeconds: Double,
    val sizeBytes: Long
)

/** Typed extraction failures that the worker can report without leaking details. */
sealed class AudioExtractionException(message: String, cause: Throwable? = null) :
    Exception(message, cause) {
    /** The URL points to an active livestream, which has no finite audio track. */
    object LiveStreamNotSupported : AudioExtractionException("Active live streams are not supported")

    /** The video is longer than the safety cap. */
    object VideoTooLong : AudioExtractionException("Video is longer than four hours")

    /** The download would not fit into the working directory. */
    data class InsufficientStorage(val requiredBytes: Long) :
        AudioExtractionException("Not enough free space, $requiredBytes bytes required")

    /** yt-dlp finished without producing an audio file. */
    object DownloadFailed : AudioExtractionException("No audio file was downloaded")

    /** The probe output could not be parsed. */
    class ProbeFailed(reason: String, cause: Throwable? = null) :
        AudioExtractionException("Video probe failed: $reason", cause)

    /** The bundled FFmpeg binary exited with a non-zero code. */
    data class TranscodeFailed(val exitCode: Int, val output: String) :
        AudioExtractionException("FFmpeg failed with exit code $exitCode")

    /** The bundled binaries could not be initialized. */
    class ExtractorUnavailable(reason: String, cause: Throwable? = null) :
        AudioExtractionException("Audio extractor is unavailable: $reason", cause)
}

/**
 * Parses `yt-dlp --dump-single-json` output and applies the extraction guards.
 *
 * The parser is pure Kotlin so the worker logic can be tested on the JVM
 * without touching the native extractor.
 */
object YoutubeProbeParser {
    /** Safety cap for a single video, four hours in seconds. */
    const val MAX_DURATION_SECONDS = 14_400

    /** Minimum free space needed even for a very short video. */
    const val MIN_FREE_SPACE_BYTES = 50L * 1024 * 1024

    /** Rough download budget per second of video. */
    const val BYTES_PER_SECOND = 25L * 1024

    private val json = Json { ignoreUnknownKeys = true }

    /** Parses probe JSON into [VideoProbeMetadata]. */
    fun parse(rawJson: String): VideoProbeMetadata {
        val root = json.parseToJsonElement(rawJson.trim()) as? JsonObject
            ?: throw IllegalArgumentException("Probe output is not a JSON object")
        val videoId = root.string("id").ifEmpty {
            throw IllegalArgumentException("Probe output has no video id")
        }
        val title = root.string("title").ifEmpty { videoId }
        val author = root.string("uploader").ifEmpty { root.string("channel") }
        val durationSeconds = (root.double("duration") ?: 0.0).roundToInt()
        val isLive = root.boolean("is_live") || root.string("live_status") == "is_live"
        return VideoProbeMetadata(
            videoId = videoId,
            title = title,
            author = author,
            durationSeconds = max(durationSeconds, 0),
            isLive = isLive,
            chapters = chapters(root, durationSeconds)
        )
    }

    /** Rejects livestreams and videos above [MAX_DURATION_SECONDS]. */
    fun validate(metadata: VideoProbeMetadata) {
        if (metadata.isLive) throw AudioExtractionException.LiveStreamNotSupported
        requireDurationWithinLimit(metadata.durationSeconds)
    }

    /** Throws [AudioExtractionException.VideoTooLong] above the cap. */
    fun requireDurationWithinLimit(durationSeconds: Int) {
        if (durationSeconds > MAX_DURATION_SECONDS) throw AudioExtractionException.VideoTooLong
    }

    /** Free space required to download and transcode [durationSeconds] of audio. */
    fun requiredFreeSpaceBytes(durationSeconds: Int): Long =
        max(MIN_FREE_SPACE_BYTES, durationSeconds.toLong() * BYTES_PER_SECOND)

    /** Throws [AudioExtractionException.InsufficientStorage] below the requirement. */
    fun requireFreeSpace(durationSeconds: Int, availableBytes: Long) {
        val required = requiredFreeSpaceBytes(durationSeconds)
        if (availableBytes < required) throw AudioExtractionException.InsufficientStorage(required)
    }

    /**
     * Builds the chunk manifest in playback order.
     *
     * The first chunk starts at zero and every following offset is the sum of
     * the preceding chunk durations.
     */
    fun chunkSpecs(inputs: List<AudioChunkInput>): List<AudioChunkSpec> {
        var offset = 0.0
        return inputs.mapIndexed { index, input ->
            val spec = AudioChunkSpec(
                index = index,
                filePath = input.filePath,
                offsetSeconds = offset,
                durationSeconds = input.durationSeconds,
                sizeBytes = input.sizeBytes
            )
            offset += input.durationSeconds
            spec
        }
    }

    private fun chapters(root: JsonObject, durationSeconds: Int): List<VideoChapter> {
        val array = root["chapters"] as? JsonArray ?: return emptyList()
        val parsed = array.mapNotNull { element ->
            val chapter = element as? JsonObject ?: return@mapNotNull null
            val title = chapter.string("title").ifEmpty { return@mapNotNull null }
            val start = chapter.double("start_time") ?: return@mapNotNull null
            val end = chapter.double("end_time")
            Triple(start, end, title)
        }.sortedBy { it.first }
        return parsed.mapIndexed { index, (start, end, title) ->
            val fallbackEnd = parsed.getOrNull(index + 1)?.first ?: durationSeconds.toDouble()
            VideoChapter(
                startSec = start,
                endSec = end ?: fallbackEnd,
                title = title
            )
        }
    }

    private fun JsonObject.string(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    private fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject.boolean(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true
}

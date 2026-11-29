package ru.tinyops.deepreader.data.audio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.Reader
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

/** Result of a one-tap yt-dlp update. */
sealed interface YtDlpUpdateResult {
    /** yt-dlp was replaced with [version]. */
    data class Updated(val version: String) : YtDlpUpdateResult

    /** The installed yt-dlp is already the newest stable build. */
    data object AlreadyUpToDate : YtDlpUpdateResult

    /** The update failed with a user-safe [reason]. */
    data class Failed(val reason: String, val cause: Throwable? = null) : YtDlpUpdateResult
}

/**
 * Extracts speech-ready audio from a YouTube video on the device.
 *
 * The three stages are probe, download, and normalize/split. Implementations
 * own no playback state, so the transcription worker can retry a single stage
 * without repeating the others.
 */
interface YoutubeAudioExtractor {
    /** Reads video metadata and validates the extraction guards. */
    suspend fun probe(canonicalUrl: String, processId: String = ""): VideoProbeMetadata

    /** Downloads the smallest sufficient audio stream into [workDir]. */
    suspend fun downloadAudio(
        canonicalUrl: String,
        workDir: File,
        processId: String,
        onProgress: (percent: Int) -> Unit
    ): File

    /** Transcodes to 16 kHz mono 32 kbps MP3 and splits it into chunks. */
    suspend fun normalizeAndSplit(rawAudioFile: File, workDir: File, durationSeconds: Int): List<AudioChunkSpec>

    /** Stops a running yt-dlp or FFmpeg process. */
    fun cancelProcess(processId: String)

    /** Installed yt-dlp version, or null when it cannot be read. */
    suspend fun installedVersion(): String?

    /** Updates the bundled yt-dlp from the stable channel. */
    suspend fun updateYoutubeDl(): YtDlpUpdateResult
}

/**
 * [YoutubeAudioExtractor] backed by youtubedl-android and its bundled FFmpeg.
 *
 * Native binaries are initialized lazily on the IO dispatcher so reading users
 * do not pay the extraction cost during app startup.
 */
@Singleton
@Suppress("TooManyFunctions")
class AndroidYoutubeAudioExtractor @Inject constructor(
    @param:ApplicationContext private val context: Context
) : YoutubeAudioExtractor {
    private val initMutex = Mutex()

    @Volatile
    private var initialized = false

    @Suppress("SwallowedException")
    override suspend fun probe(canonicalUrl: String, processId: String): VideoProbeMetadata {
        ensureInitialized()
        val request = YoutubeDLRequest(canonicalUrl).apply {
            addOption("--dump-single-json")
            addOption("--no-playlist")
            addOption("--skip-download")
            addOption("--no-warnings")
            addOption("--socket-timeout", SOCKET_TIMEOUT_SECONDS)
        }
        val output = executeYoutubeDl(processId, request, onFailure = {
            AudioExtractionException.ProbeFailed("video information could not be read")
        })
        val metadata = try {
            YoutubeProbeParser.parse(output)
        } catch (error: IllegalArgumentException) {
            throw AudioExtractionException.ProbeFailed("invalid probe output")
        } catch (error: SerializationException) {
            throw AudioExtractionException.ProbeFailed("invalid probe output")
        }
        YoutubeProbeParser.validate(metadata)
        YoutubeProbeParser.requireFreeSpace(metadata.durationSeconds, context.cacheDir.usableSpace)
        return metadata
    }

    override suspend fun downloadAudio(
        canonicalUrl: String,
        workDir: File,
        processId: String,
        onProgress: (percent: Int) -> Unit
    ): File {
        ensureInitialized()
        return withContext(Dispatchers.IO) {
            workDir.mkdirs()
            workDir.listFiles { file ->
                file.name.startsWith(RAW_PREFIX) || file.name.startsWith(DOWNLOADING_PREFIX)
            }?.forEach { it.delete() }
            val request = YoutubeDLRequest(canonicalUrl).apply {
                addOption("-f", AUDIO_FORMAT)
                addOption("-o", File(workDir, "$DOWNLOADING_PREFIX.%(ext)s").absolutePath)
                addOption("--no-playlist")
                addOption("--no-part")
                addOption("--retries", PROBE_RETRIES)
                addOption("--socket-timeout", SOCKET_TIMEOUT_SECONDS)
            }
            var lastPercent = 0
            var lastUpdate = 0L
            executeYoutubeDl(
                processId = processId,
                request = request,
                onFailure = { AudioExtractionException.DownloadFailed }
            ) { progress, _, _ ->
                val percent = progress.roundToInt().coerceIn(0, 100)
                val now = SystemClock.elapsedRealtime()
                if (shouldReportDownloadProgress(percent, lastPercent, now - lastUpdate)) {
                    lastPercent = percent
                    lastUpdate = now
                    onProgress(percent)
                }
            }
            val downloaded = workDir.listFiles { file ->
                file.isFile && file.name.startsWith("$DOWNLOADING_PREFIX.") && !file.name.endsWith(".part")
            }?.maxByOrNull { it.length() }?.takeIf { it.length() > 0L }
                ?: throw AudioExtractionException.DownloadFailed
            val extension = downloaded.extension.ifBlank { "audio" }
            val raw = File(workDir, "$RAW_PREFIX.$extension")
            if (!downloaded.renameTo(raw)) {
                downloaded.copyTo(raw, overwrite = true)
                downloaded.delete()
            }
            raw.takeIf { it.isFile && it.length() > 0L } ?: throw AudioExtractionException.DownloadFailed
        }
    }

    override suspend fun normalizeAndSplit(
        rawAudioFile: File,
        workDir: File,
        durationSeconds: Int
    ): List<AudioChunkSpec> = withContext(Dispatchers.IO) {
        ensureInitialized()
        workDir.mkdirs()
        removeOldChunks(workDir)

        val single = File(workDir, SINGLE_CHUNK_NAME)
        if (durationSeconds in 1..SINGLE_CHUNK_MAX_SECONDS) {
            transcode(rawAudioFile, single, segmented = false)
            if (single.length() in 1L..MAX_SINGLE_CHUNK_BYTES) {
                rawAudioFile.delete()
                return@withContext listOf(chunkSpec(single, durationSeconds.toDouble()))
            }
            single.delete()
        }

        transcode(rawAudioFile, File(workDir, CHUNK_PATTERN_TEMPLATE), segmented = true)
        val chunks = workDir.listFiles { file -> file.isFile && file.length() > 0L && CHUNK_NAME.matches(file.name) }
            ?.sortedBy { it.name }
            .orEmpty()
        if (chunks.isEmpty()) throw AudioExtractionException.TranscodeFailed(-1, "FFmpeg produced no chunks")
        val specs = YoutubeProbeParser.chunkSpecs(
            chunks.map { file ->
                AudioChunkInput(
                    filePath = file.absolutePath,
                    durationSeconds = measuredDuration(file, CHUNK_SECONDS.toDouble()),
                    sizeBytes = file.length()
                )
            }
        )
        rawAudioFile.delete()
        specs
    }

    override fun cancelProcess(processId: String) {
        if (processId.isBlank()) return
        YoutubeDL.getInstance().destroyProcessById(processId)
    }

    // A missing or broken yt-dlp payload is reported as null to the settings UI.
    @Suppress("SwallowedException")
    override suspend fun installedVersion(): String? = try {
        ensureInitialized()
        withContext(Dispatchers.IO) { YoutubeDL.getInstance().version(context) }
    } catch (error: CancellationException) {
        throw error
    } catch (error: AudioExtractionException) {
        null
    } catch (error: YoutubeDLException) {
        null
    }

    // Any update failure is surfaced as a result, never as a crash.
    @Suppress("TooGenericExceptionCaught")
    override suspend fun updateYoutubeDl(): YtDlpUpdateResult = try {
        ensureInitialized()
        val status = withContext(Dispatchers.IO) {
            YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
        }
        when (status) {
            YoutubeDL.UpdateStatus.DONE ->
                YtDlpUpdateResult.Updated(installedVersion().orEmpty())
            YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> YtDlpUpdateResult.AlreadyUpToDate
            else -> YtDlpUpdateResult.Failed("Unexpected yt-dlp update status: $status")
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        YtDlpUpdateResult.Failed(error.message ?: "yt-dlp update failed", error)
    }

    @Suppress("SwallowedException")
    private suspend fun executeYoutubeDl(
        processId: String,
        request: YoutubeDLRequest,
        onFailure: () -> AudioExtractionException,
        callback: ((Float, Long, String) -> Unit)? = null
    ): String = withContext(Dispatchers.IO) {
        val completion = if (processId.isNotEmpty()) {
            currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) cancelProcess(processId)
            }
        } else {
            null
        }
        try {
            val response = when {
                processId.isEmpty() -> YoutubeDL.getInstance().execute(request)
                callback != null -> YoutubeDL.getInstance().execute(request, processId, callback)
                else -> YoutubeDL.getInstance().execute(request, processId)
            }
            currentCoroutineContext().ensureActive()
            response.out
        } catch (error: YoutubeDL.CanceledException) {
            throw CancellationException("yt-dlp process was cancelled", error)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException("yt-dlp process was interrupted", error)
        } catch (error: YoutubeDLException) {
            currentCoroutineContext().ensureActive()
            throw onFailure()
        } finally {
            completion?.dispose()
        }
    }

    private suspend fun ensureInitialized() {
        if (initialized) return
        withContext(Dispatchers.IO) {
            initMutex.withLock {
                if (initialized) return@withLock
                try {
                    YoutubeDL.getInstance().init(context)
                    FFmpeg.getInstance().init(context)
                    initialized = true
                } catch (error: YoutubeDLException) {
                    throw AudioExtractionException.ExtractorUnavailable(
                        error.message ?: "native binaries failed to load",
                        error
                    )
                }
            }
        }
    }

    private suspend fun transcode(input: File, output: File, segmented: Boolean) = withContext(Dispatchers.IO) {
        val ffmpeg = File(context.applicationInfo.nativeLibraryDir, FFMPEG_BINARY_NAME)
        if (!ffmpeg.isFile) {
            throw AudioExtractionException.ExtractorUnavailable("bundled FFmpeg is missing")
        }
        val command = mutableListOf(
            ffmpeg.absolutePath,
            "-hide_banner",
            "-y",
            "-i",
            input.absolutePath,
            "-vn",
            "-ac",
            "1",
            "-ar",
            AUDIO_SAMPLE_RATE,
            "-c:a",
            AUDIO_CODEC,
            "-b:a",
            AUDIO_BITRATE
        )
        if (segmented) {
            command += listOf(
                "-f",
                "segment",
                "-segment_time",
                CHUNK_SECONDS.toString(),
                "-reset_timestamps",
                "1"
            )
        }
        command += output.absolutePath

        val process = startFfmpeg(command)
        val job = currentCoroutineContext()[Job]
        val completion = job?.invokeOnCompletion { cause ->
            if (cause != null) process.destroy()
        }
        try {
            val tail = process.inputStream.bufferedReader().use { readTail(it, ERROR_TAIL_CHARS) }
            val exitCode = process.waitFor()
            currentCoroutineContext().ensureActive()
            if (exitCode != 0) {
                throw AudioExtractionException.TranscodeFailed(exitCode, tail)
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException("FFmpeg was interrupted", error)
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            throw AudioExtractionException.ExtractorUnavailable(
                error.message ?: "FFmpeg could not be started",
                error
            )
        } finally {
            completion?.dispose()
            process.destroy()
        }
    }

    private fun readTail(reader: Reader, maxChars: Int): String {
        val buffer = CharArray(STREAM_BUFFER_SIZE)
        val tail = StringBuilder(maxChars * 2)
        while (true) {
            val read = reader.read(buffer)
            if (read < 0) break
            tail.append(buffer, 0, read)
            if (tail.length > maxChars * 2) {
                tail.delete(0, tail.length - maxChars)
            }
        }
        return if (tail.length > maxChars) tail.substring(tail.length - maxChars) else tail.toString()
    }

    /**
     * FFmpeg runs as a separate executable, so its dependencies are resolved
     * through the linker path. Part of them, including the C++ runtime, is
     * shipped with the Python package rather than with FFmpeg itself.
     */
    private fun sharedLibraryPath(): String {
        val packages = File(context.noBackupFilesDir, EXTRACTOR_DIR)
        return PACKAGE_LIB_DIRS.joinToString(separator = ":") { dir ->
            File(packages, dir).absolutePath
        }
    }

    private fun startFfmpeg(command: List<String>): Process {
        val builder = ProcessBuilder(command)
            .redirectErrorStream(true)
            .directory(context.cacheDir)
        builder.environment()[ENV_LD_LIBRARY_PATH] = sharedLibraryPath()
        return try {
            builder.start()
        } catch (error: IOException) {
            throw AudioExtractionException.ExtractorUnavailable(
                error.message ?: "FFmpeg could not be started",
                error
            )
        }
    }

    private fun removeOldChunks(workDir: File) {
        workDir.listFiles { file -> CHUNK_NAME.matches(file.name) }?.forEach { it.delete() }
    }

    private fun chunkSpec(file: File, fallbackSeconds: Double): AudioChunkSpec = AudioChunkSpec(
        index = 0,
        filePath = file.absolutePath,
        offsetSeconds = 0.0,
        durationSeconds = measuredDuration(file, fallbackSeconds),
        sizeBytes = file.length()
    )

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun measuredDuration(file: File, fallbackSeconds: Double): Double {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val millis = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?: 0L
            if (millis > 0) millis / 1000.0 else fallbackSeconds
        } catch (error: RuntimeException) {
            if (file.length() <= 0L) {
                throw AudioExtractionException.TranscodeFailed(-1, "corrupt audio chunk")
            }
            fallbackSeconds
        } finally {
            retriever.release()
        }
    }

    private companion object {
        const val RAW_PREFIX = "raw"
        const val DOWNLOADING_PREFIX = "downloading"
        const val AUDIO_FORMAT = "bestaudio[abr<=64]/worstaudio/bestaudio"
        const val PROBE_RETRIES = 3L
        const val SOCKET_TIMEOUT_SECONDS = 30L
        const val SINGLE_CHUNK_MAX_SECONDS = 1_200
        const val MAX_SINGLE_CHUNK_BYTES = 18L * 1024 * 1024
        const val CHUNK_SECONDS = 1_200
        const val SINGLE_CHUNK_NAME = "chunk_000.mp3"
        const val CHUNK_PATTERN_TEMPLATE = "chunk_%03d.mp3"
        const val AUDIO_SAMPLE_RATE = "16000"
        const val AUDIO_CODEC = "libmp3lame"
        const val AUDIO_BITRATE = "32k"
        const val FFMPEG_BINARY_NAME = "libffmpeg.so"
        const val EXTRACTOR_DIR = "youtubedl-android"
        const val ENV_LD_LIBRARY_PATH = "LD_LIBRARY_PATH"
        val PACKAGE_LIB_DIRS = listOf("packages/python/usr/lib", "packages/ffmpeg/usr/lib")
        const val ERROR_TAIL_CHARS = 2_000
        const val STREAM_BUFFER_SIZE = 4_096
        val CHUNK_NAME = Regex("""chunk_\d{3}\.mp3""")
    }
}

/** Limits database and notification churn while keeping download progress useful. */
internal fun shouldReportDownloadProgress(percent: Int, lastPercent: Int, elapsedMillis: Long): Boolean =
    percent != lastPercent && (
        percent == 100 ||
            (percent >= lastPercent + DOWNLOAD_PROGRESS_STEP && elapsedMillis >= DOWNLOAD_PROGRESS_INTERVAL_MS)
        )

private const val DOWNLOAD_PROGRESS_STEP = 5
private const val DOWNLOAD_PROGRESS_INTERVAL_MS = 1_000L

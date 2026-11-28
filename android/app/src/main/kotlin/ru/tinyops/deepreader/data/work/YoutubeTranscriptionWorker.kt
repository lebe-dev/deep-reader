package ru.tinyops.deepreader.data.work

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.core.transcript.TranscriptFormatter
import ru.tinyops.deepreader.core.transcript.TranscriptSegment
import ru.tinyops.deepreader.core.transcript.VideoChapter
import ru.tinyops.deepreader.data.audio.AudioChunkSpec
import ru.tinyops.deepreader.data.audio.AudioExtractionException
import ru.tinyops.deepreader.data.audio.AudioTranscriptionClient
import ru.tinyops.deepreader.data.audio.AudioTranscriptionError
import ru.tinyops.deepreader.data.audio.YoutubeAudioExtractor
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.TranscriptionJobEntity
import ru.tinyops.deepreader.data.db.TranscriptionJobStatus
import ru.tinyops.deepreader.data.nowIsoTimestamp
import ru.tinyops.deepreader.data.prefs.AudioTranscriptionConfig
import ru.tinyops.deepreader.data.prefs.EncryptedAudioConfigStore
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.repo.OutboxWriter
import ru.tinyops.deepreader.data.repo.TranscriptionRepository
import ru.tinyops.deepreader.data.sync.NetworkMonitor
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.telemetry.TelemetryArea
import ru.tinyops.deepreader.telemetry.TelemetrySink

/**
 * Runs one YouTube transcription job from probe to library handoff.
 *
 * The work runs as a foreground data-sync service with a cancellable progress
 * notification. Every finished Whisper chunk is committed to Room, so a failure
 * or a retry resumes from the next unfinished chunk instead of paying for the
 * same audio again. The temporary audio directory is removed after a successful
 * handoff, a dismissal, or a cancellation.
 */
@Suppress("TooManyFunctions", "LargeClass", "LongParameterList")
@HiltWorker
class YoutubeTranscriptionWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val database: DeepReaderDatabase,
    private val extractor: YoutubeAudioExtractor,
    private val client: AudioTranscriptionClient,
    private val configStore: EncryptedAudioConfigStore,
    private val articleRepository: ArticleRepository,
    private val outboxWriter: OutboxWriter,
    private val syncEngine: SyncEngine,
    private val networkMonitor: NetworkMonitor,
    private val telemetry: TelemetrySink,
    private val notifications: TranscriptionNotifications
) : CoroutineWorker(appContext, params) {
    private val jobsDao get() = database.transcriptionJobDao()

    private var stage = Stage.PROBE
    private var chunkIndex: Int? = null
    private var chunkCount: Int? = null
    private var durationSeconds = 0

    @Suppress("TooGenericExceptionCaught")
    override suspend fun doWork(): ListenableWorker.Result {
        val jobId = inputData.getString(KEY_JOB_ID) ?: return ListenableWorker.Result.failure()
        return try {
            runPipeline(jobId)
            ListenableWorker.Result.success()
        } catch (cancellation: CancellationException) {
            handleCancellation(jobId)
            throw cancellation
        } catch (error: Exception) {
            fail(jobId, error)
            ListenableWorker.Result.failure()
        }
    }

    private suspend fun runPipeline(jobId: String) {
        val queued = jobsDao.getById(jobId) ?: return
        if (queued.status == TranscriptionJobStatus.CANCELLED) return
        durationSeconds = queued.durationSeconds
        promote(queued, TranscriptionStages.CHECKING)

        val probed = probeIfNeeded(queued)
        val chunks = ensureChunks(probed)
        val config = configStore.snapshot()
        val completed = transcribe(probed, chunks, config)
        val current = jobsDao.getById(jobId) ?: return
        val markdown = formatTranscript(current, chunks, completed, config)
        handoff(current, markdown)
    }

    // ---------------------------------------------------------------------
    // Stage 1: metadata probe
    // ---------------------------------------------------------------------

    private suspend fun probeIfNeeded(job: TranscriptionJobEntity): TranscriptionJobEntity {
        if (job.title.isNotBlank() && job.durationSeconds > 0) return job
        stage = Stage.PROBE
        val probing = updateJob(job.id) {
            it.copy(
                status = TranscriptionJobStatus.PROBING,
                progressStage = TranscriptionStages.CHECKING,
                progressPercent = null
            )
        } ?: return job
        promote(probing, TranscriptionStages.CHECKING)

        val metadata = extractor.probe(probing.sourceUrl)
        durationSeconds = metadata.durationSeconds
        val probed = updateJob(job.id) { current ->
            current.copy(
                videoId = current.videoId.ifBlank { metadata.videoId },
                title = metadata.title,
                author = metadata.author,
                durationSeconds = metadata.durationSeconds,
                chaptersJson = encodeChapters(metadata.chapters)
            )
        } ?: return probing
        promote(probed, TranscriptionStages.CHECKING)
        return probed
    }

    // ---------------------------------------------------------------------
    // Stages 2 and 3: download, transcode, and split
    // ---------------------------------------------------------------------

    private suspend fun ensureChunks(job: TranscriptionJobEntity): List<AudioChunkSpec> {
        val stored = decodeChunks(job.chunksJson)
        if (stored.isNotEmpty() && stored.all { File(it.filePath).isFile }) return stored

        val workDir = workDir(job.id)
        stage = Stage.DOWNLOAD
        var current = updateJob(job.id) {
            it.copy(
                status = TranscriptionJobStatus.DOWNLOADING,
                progressStage = TranscriptionStages.downloading(0),
                progressPercent = 0
            )
        } ?: return stored
        promote(current, TranscriptionStages.downloading(0), 0)
        val raw = downloadWithProgress(current, workDir)

        stage = Stage.FFMPEG
        current = updateJob(job.id) {
            it.copy(
                status = TranscriptionJobStatus.EXTRACTING,
                progressStage = TranscriptionStages.PREPARING,
                progressPercent = null
            )
        } ?: current
        promote(current, TranscriptionStages.PREPARING)

        val specs = extractor.normalizeAndSplit(raw, workDir, current.durationSeconds)
        updateJob(job.id) { it.copy(chunksJson = encodeChunks(specs)) }
        return specs
    }

    private suspend fun downloadWithProgress(job: TranscriptionJobEntity, workDir: File): File = coroutineScope {
        val progress = Channel<Int>(Channel.CONFLATED)
        val updater = launch {
            for (percent in progress) {
                updateJob(job.id) {
                    it.copy(
                        progressStage = TranscriptionStages.downloading(percent),
                        progressPercent = percent
                    )
                }
                promote(job, TranscriptionStages.downloading(percent), percent)
            }
        }
        try {
            extractor.downloadAudio(job.sourceUrl, workDir, job.id) { percent ->
                progress.trySend(percent)
            }
        } finally {
            progress.close()
            updater.join()
        }
    }

    // ---------------------------------------------------------------------
    // Stage 4: Whisper transcription
    // ---------------------------------------------------------------------

    private suspend fun transcribe(
        job: TranscriptionJobEntity,
        chunks: List<AudioChunkSpec>,
        config: AudioTranscriptionConfig
    ): Map<String, List<TranscriptSegment>> {
        var completed = decodeCompleted(job.completedChunksJson)
        val ordered = chunks.sortedBy { it.index }
        if (completed.keys.containsAll(ordered.map { it.index.toString() })) return completed

        stage = Stage.TRANSCRIBE
        chunkCount = ordered.size
        var done = completed.keys.count { key -> ordered.any { it.index.toString() == key } }
        var current = updateJob(job.id) {
            it.copy(
                status = TranscriptionJobStatus.TRANSCRIBING,
                progressStage = TranscriptionStages.transcribing(done, ordered.size),
                progressPercent = null
            )
        } ?: return completed
        promote(current, TranscriptionStages.transcribing(done, ordered.size))

        for (chunk in ordered) {
            val key = chunk.index.toString()
            if (completed.containsKey(key)) continue
            chunkIndex = chunk.index
            val prompt = promptBefore(chunk.index, completed)
            val transcript = client.transcribeChunk(
                config = config,
                audio = readChunk(chunk),
                chunkDurationSec = chunk.durationSeconds,
                prompt = prompt,
                fileName = File(chunk.filePath).name
            )
            val shifted = transcript.segments.map { segment ->
                TranscriptSegment(
                    startSec = segment.startSec + chunk.offsetSeconds,
                    endSec = segment.endSec + chunk.offsetSeconds,
                    text = segment.text
                )
            }
            completed = completed + (key to shifted)
            done++
            val stageText = TranscriptionStages.transcribing(done, ordered.size)
            current = updateJob(job.id) {
                it.copy(
                    completedChunksJson = encodeCompleted(completed),
                    progressStage = stageText
                )
            } ?: current
            promote(current, stageText)
        }
        return completed
    }

    private suspend fun readChunk(chunk: AudioChunkSpec): ByteArray = withContext(Dispatchers.IO) {
        File(chunk.filePath).readBytes()
    }

    /** The last part of the previous chunk, which keeps names and sentences continuous. */
    private fun promptBefore(index: Int, completed: Map<String, List<TranscriptSegment>>): String? {
        val previous = completed[(index - 1).toString()] ?: return null
        return previous.joinToString(separator = " ") { it.text }
            .takeLast(PROMPT_CHARACTERS)
            .trim()
            .ifEmpty { null }
    }

    // ---------------------------------------------------------------------
    // Stage 5: formatting
    // ---------------------------------------------------------------------

    private suspend fun formatTranscript(
        job: TranscriptionJobEntity,
        chunks: List<AudioChunkSpec>,
        completed: Map<String, List<TranscriptSegment>>,
        config: AudioTranscriptionConfig
    ): String {
        stage = Stage.HANDOFF
        val formatting = updateJob(job.id) {
            it.copy(progressStage = TranscriptionStages.FORMATTING, progressPercent = null)
        } ?: job
        promote(formatting, TranscriptionStages.FORMATTING)

        val segments = chunks.sortedBy { it.index }.flatMap { chunk ->
            completed[chunk.index.toString()].orEmpty()
        }
        val markdown = TranscriptFormatter.format(
            videoId = formatting.videoId,
            segments = segments,
            chapters = decodeChapters(formatting.chaptersJson),
            includeTimestamps = config.includeTimestamps
        )
        if (markdown.isBlank()) {
            throw IllegalStateException(applicationContext.getString(R.string.youtube_transcription_failed))
        }
        return markdown
    }

    // ---------------------------------------------------------------------
    // Stage 6: atomic handoff and cleanup
    // ---------------------------------------------------------------------

    private suspend fun handoff(job: TranscriptionJobEntity, markdown: String) {
        stage = Stage.HANDOFF
        val uploading = updateJob(job.id) {
            it.copy(
                status = TranscriptionJobStatus.UPLOADING,
                progressStage = TranscriptionStages.UPLOADING,
                progressPercent = null,
                error = ""
            )
        } ?: job
        promote(uploading, TranscriptionStages.UPLOADING)

        val title = uploading.title.ifBlank { uploading.videoId }
        database.withTransaction {
            articleRepository.handoffAudioTranscript(markdown, title, uploading.sourceUrl, uploading.author)
            jobsDao.deleteById(uploading.id)
        }
        outboxWriter.scheduleDrain()
        if (networkMonitor.isOnline.value) syncQuietly()
        deleteWorkDir(uploading.id)
    }

    // Any sync failure is retried by the outbox and must not fail a finished transcript.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun syncQuietly() {
        try {
            syncEngine.sync()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            // The transcript is already queued; the drain retries later.
        }
    }

    // ---------------------------------------------------------------------
    // Cancellation and failure
    // ---------------------------------------------------------------------

    private suspend fun handleCancellation(jobId: String) = withContext(NonCancellable) {
        runCatching { extractor.cancelProcess(jobId) }
        val job = runCatching { jobsDao.getById(jobId) }.getOrNull()
        if (job == null || job.status == TranscriptionJobStatus.CANCELLED) deleteWorkDir(jobId)
    }

    private suspend fun fail(jobId: String, error: Throwable) {
        reportFailure(error)
        val job = jobsDao.getById(jobId) ?: return
        jobsDao.upsert(
            job.copy(
                status = TranscriptionJobStatus.FAILED,
                error = userMessage(error),
                progressStage = "",
                progressPercent = null,
                updatedAt = nowIsoTimestamp()
            )
        )
    }

    private fun userMessage(error: Throwable): String = when (error) {
        is AudioExtractionException, is AudioTranscriptionError -> error.message.orEmpty()
        else -> applicationContext.getString(R.string.youtube_transcription_failed)
    }.ifBlank { applicationContext.getString(R.string.youtube_transcription_failed) }

    /** Reports shape only: never a URL, a title, a key, or a transcript fragment. */
    private fun reportFailure(error: Throwable) {
        val attributes = buildMap {
            put(KEY_STAGE, stage.tag)
            httpStatusOf(error)?.let { put(KEY_HTTP_STATUS, it) }
            chunkIndex?.let { put(KEY_CHUNK_INDEX, it) }
            chunkCount?.let { put(KEY_CHUNK_COUNT, it) }
            durationBucket()?.let { put(KEY_DURATION_BUCKET, it) }
            put(KEY_EXCEPTION_CLASS, error.javaClass.simpleName)
        }
        runCatching { telemetry.captureException(error, TelemetryArea.AUDIO, attributes) }
    }

    private fun httpStatusOf(error: Throwable): Int? = when (error) {
        is AudioTranscriptionError.ProviderError -> error.httpStatus
        is AudioTranscriptionError.Unauthorized -> HTTP_UNAUTHORIZED
        is AudioTranscriptionError.ModelNotFound -> HTTP_NOT_FOUND
        is AudioTranscriptionError.PayloadTooLarge -> HTTP_PAYLOAD_TOO_LARGE
        is AudioTranscriptionError.RateLimited -> HTTP_TOO_MANY_REQUESTS
        else -> null
    }

    private fun durationBucket(): String? = when {
        durationSeconds <= 0 -> null
        durationSeconds < TEN_MINUTES_SECONDS -> BUCKET_UNDER_TEN
        durationSeconds < THIRTY_MINUTES_SECONDS -> BUCKET_TEN_TO_THIRTY
        durationSeconds < SIXTY_MINUTES_SECONDS -> BUCKET_THIRTY_TO_SIXTY
        else -> BUCKET_OVER_SIXTY
    }

    // ---------------------------------------------------------------------
    // Shared helpers
    // ---------------------------------------------------------------------

    private suspend fun updateJob(
        jobId: String,
        transform: (TranscriptionJobEntity) -> TranscriptionJobEntity
    ): TranscriptionJobEntity? {
        val current = jobsDao.getById(jobId) ?: return null
        val updated = transform(current).copy(updatedAt = nowIsoTimestamp())
        jobsDao.upsert(updated)
        return updated
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun promote(job: TranscriptionJobEntity?, stageText: String, percent: Int? = null) {
        try {
            setForeground(notifications.foregroundInfo(id, job?.title.orEmpty(), stageText, percent))
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: ForegroundServiceStartNotAllowedException) {
            // The system refuses a foreground start from the background; the work continues.
        } catch (_: Exception) {
            // A notification that cannot be built must never fail the transcription.
        }
    }

    private suspend fun deleteWorkDir(jobId: String) = withContext(Dispatchers.IO) {
        workDir(jobId).deleteRecursively()
    }

    private fun workDir(jobId: String): File =
        File(applicationContext.cacheDir, "${TranscriptionRepository.CACHE_DIR_NAME}/$jobId")

    private fun encodeChunks(chunks: List<AudioChunkSpec>): String = DeepReaderJson.encodeToString(
        chunks.map { it.toStoredChunk() }
    )

    private fun decodeChunks(raw: String): List<AudioChunkSpec> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            DeepReaderJson.decodeFromString<List<StoredChunk>>(raw).map { it.toChunkSpec() }
        }.getOrDefault(emptyList())
    }

    private fun encodeCompleted(completed: Map<String, List<TranscriptSegment>>): String =
        DeepReaderJson.encodeToString(completed)

    private fun decodeCompleted(raw: String): Map<String, List<TranscriptSegment>> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            DeepReaderJson.decodeFromString<Map<String, List<TranscriptSegment>>>(raw)
        }.getOrDefault(emptyMap())
    }

    private fun encodeChapters(chapters: List<VideoChapter>): String = DeepReaderJson.encodeToString(chapters)

    private fun decodeChapters(raw: String): List<VideoChapter> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            DeepReaderJson.decodeFromString<List<VideoChapter>>(raw)
        }.getOrDefault(emptyList())
    }

    private fun AudioChunkSpec.toStoredChunk(): StoredChunk = StoredChunk(
        index = index,
        filePath = filePath,
        offsetSeconds = offsetSeconds,
        durationSeconds = durationSeconds,
        sizeBytes = sizeBytes
    )

    private fun StoredChunk.toChunkSpec(): AudioChunkSpec = AudioChunkSpec(
        index = index,
        filePath = filePath,
        offsetSeconds = offsetSeconds,
        durationSeconds = durationSeconds,
        sizeBytes = sizeBytes
    )

    /** Stage reported to telemetry, one of the sanitized tags. */
    private enum class Stage(val tag: String) {
        PROBE("probe"),
        DOWNLOAD("download"),
        FFMPEG("ffmpeg"),
        TRANSCRIBE("transcribe"),
        HANDOFF("handoff")
    }

    companion object {
        /** Key of the job id in the worker input data. */
        const val KEY_JOB_ID = "job_id"

        private const val PROMPT_CHARACTERS = 200
        private const val TEN_MINUTES_SECONDS = 600
        private const val THIRTY_MINUTES_SECONDS = 1_800
        private const val SIXTY_MINUTES_SECONDS = 3_600

        private const val BUCKET_UNDER_TEN = "<10m"
        private const val BUCKET_TEN_TO_THIRTY = "10-30m"
        private const val BUCKET_THIRTY_TO_SIXTY = "30-60m"
        private const val BUCKET_OVER_SIXTY = ">60m"

        private const val KEY_STAGE = "stage"
        private const val KEY_HTTP_STATUS = "http_status"
        private const val KEY_CHUNK_INDEX = "chunk_index"
        private const val KEY_CHUNK_COUNT = "chunk_count"
        private const val KEY_DURATION_BUCKET = "duration_bucket"
        private const val KEY_EXCEPTION_CLASS = "exception_class"

        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_PAYLOAD_TOO_LARGE = 413
        private const val HTTP_TOO_MANY_REQUESTS = 429
    }
}

/** User-facing stage labels shown on the library card and in the notification. */
internal object TranscriptionStages {
    const val QUEUED = "Queued"
    const val CHECKING = "Checking video..."
    const val PREPARING = "Preparing audio..."
    const val FORMATTING = "Writing transcript..."
    const val UPLOADING = "Uploading transcript..."

    fun downloading(percent: Int): String = "Downloading audio ($percent%)"

    fun transcribing(done: Int, total: Int): String = "Transcribing ($done/$total)"
}

/** One audio chunk as stored in the room manifest. */
@Serializable
internal data class StoredChunk(
    val index: Int,
    @SerialName("file_path") val filePath: String,
    @SerialName("offset_seconds") val offsetSeconds: Double,
    @SerialName("duration_seconds") val durationSeconds: Double,
    @SerialName("size_bytes") val sizeBytes: Long
)

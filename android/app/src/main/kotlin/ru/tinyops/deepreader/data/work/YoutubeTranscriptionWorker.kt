package ru.tinyops.deepreader.data.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
import ru.tinyops.deepreader.data.audio.TranscriptOutliner
import ru.tinyops.deepreader.data.audio.YoutubeAudioExtractor
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.TranscriptionJobEntity
import ru.tinyops.deepreader.data.db.TranscriptionJobStatus
import ru.tinyops.deepreader.data.log.AppLog
import ru.tinyops.deepreader.data.nowIsoTimestamp
import ru.tinyops.deepreader.data.prefs.AudioTranscriptionConfig
import ru.tinyops.deepreader.data.prefs.EncryptedAudioConfigStore
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.repo.PreparedAudioHandoff
import ru.tinyops.deepreader.data.repo.TranscriptionRepository
import ru.tinyops.deepreader.data.sync.NetworkMonitor
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.telemetry.TelemetryArea
import ru.tinyops.deepreader.telemetry.TelemetrySink
import ru.tinyops.deepreader.telemetry.sanitizedError

/**
 * Runs queued YouTube transcription jobs from probe to library handoff.
 *
 * The work runs as a foreground data-sync service with a cancellable progress
 * notification. Every finished Whisper chunk is committed to Room, so a failure
 * or a retry resumes from the next unfinished chunk instead of paying for the
 * same audio again. Failures are recorded on the individual job row while the
 * worker returns success, so one bad link never strands subsequent queued jobs.
 * Temporary audio is removed after a successful handoff, a dismissal, or a
 * user cancellation.
 */
@Suppress("TooManyFunctions", "LargeClass", "LongParameterList", "TooGenericExceptionCaught", "ThrowsCount")
@HiltWorker
class YoutubeTranscriptionWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val database: DeepReaderDatabase,
    private val extractor: YoutubeAudioExtractor,
    private val client: AudioTranscriptionClient,
    private val outliner: TranscriptOutliner,
    private val configStore: EncryptedAudioConfigStore,
    private val articleRepository: ArticleRepository,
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

    override suspend fun doWork(): ListenableWorker.Result {
        val explicitJobId = inputData.getString(KEY_JOB_ID)
        if (explicitJobId != null) {
            runJobGuarded(explicitJobId, scheduleRemainingOnCancel = false)
            return ListenableWorker.Result.success()
        }
        drainPendingJobs()
        return ListenableWorker.Result.success()
    }

    private suspend fun drainPendingJobs() {
        while (true) {
            currentCoroutineContext().ensureActive()
            val next = jobsDao.getFirstByStatus(TranscriptionRepository.PENDING_STATUSES) ?: return
            runJobGuarded(next.id, scheduleRemainingOnCancel = true)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun runJobGuarded(jobId: String, scheduleRemainingOnCancel: Boolean) {
        resetJobTelemetry()
        try {
            runPipeline(jobId)
        } catch (cancellation: CancellationException) {
            handleCancellation(jobId, scheduleRemainingOnCancel)
            throw cancellation
        } catch (error: Throwable) {
            if (error.isFatal()) throw error
            fail(jobId, error)
        }
    }

    private fun resetJobTelemetry() {
        stage = Stage.PROBE
        chunkIndex = null
        chunkCount = null
        durationSeconds = 0
    }

    private suspend fun runPipeline(jobId: String) {
        val queued = jobsDao.getById(jobId) ?: return
        if (queued.status == TranscriptionJobStatus.CANCELLED) return
        val claimed = updateJob(jobId) { it.copy(workId = id.toString()) }
        durationSeconds = claimed.durationSeconds
        promote(claimed, TranscriptionStages.CHECKING)

        val probed = probeIfNeeded(claimed)
        val chunks = ensureChunks(probed)
        val config = configStore.snapshot()
        val completed = transcribe(probed, chunks, config)
        val current = requireActiveJob(jobId)
        val markdown = formatTranscript(current, chunks, completed, config)
        handoff(current, markdown)
    }

    // ---------------------------------------------------------------------
    // Stage 1: metadata probe
    // ---------------------------------------------------------------------

    private suspend fun probeIfNeeded(job: TranscriptionJobEntity): TranscriptionJobEntity {
        if (job.title.isNotBlank() && (job.durationSeconds > 0 || job.chaptersJson.isNotBlank())) return job
        stage = Stage.PROBE
        val probing = updateJob(job.id) {
            it.copy(
                status = TranscriptionJobStatus.PROBING,
                progressStage = TranscriptionStages.CHECKING,
                progressPercent = null
            )
        }
        promote(probing, TranscriptionStages.CHECKING)

        val metadata = extractor.probe(probing.sourceUrl, probing.id)
        durationSeconds = metadata.durationSeconds
        val probed = updateJob(job.id) { current ->
            current.copy(
                videoId = current.videoId.ifBlank { metadata.videoId },
                title = metadata.title,
                author = metadata.author,
                durationSeconds = metadata.durationSeconds,
                chaptersJson = encodeChapters(metadata.chapters)
            )
        }
        promote(probed, TranscriptionStages.CHECKING)
        return probed
    }

    // ---------------------------------------------------------------------
    // Stages 2 and 3: download, transcode, and split
    // ---------------------------------------------------------------------

    private suspend fun ensureChunks(job: TranscriptionJobEntity): List<AudioChunkSpec> {
        val stored = decodeChunks(job.chunksJson)
        val completed = decodeCompleted(job.completedChunksJson)
        val unfinished = stored.filter { it.index.toString() !in completed.keys }
        if (stored.isNotEmpty() && unfinished.all { File(it.filePath).isFile }) return stored

        val workDir = workDir(job.id)
        val raw = existingDownloadedAudio(workDir) ?: downloadRawAudio(job, workDir)

        stage = Stage.FFMPEG
        val current = updateJob(job.id) {
            it.copy(
                status = TranscriptionJobStatus.EXTRACTING,
                progressStage = TranscriptionStages.PREPARING,
                progressPercent = null
            )
        }
        promote(current, TranscriptionStages.PREPARING)

        val specs = extractor.normalizeAndSplit(raw, workDir, current.durationSeconds)
        clearDownloadMarker(workDir)
        val retained = retainCompatibleCompleted(stored, specs, completed)
        updateJob(job.id) {
            it.copy(
                chunksJson = encodeChunks(specs),
                completedChunksJson = if (retained.isEmpty()) "" else encodeCompleted(retained)
            )
        }
        return specs
    }

    private suspend fun downloadRawAudio(job: TranscriptionJobEntity, workDir: File): File {
        clearDownloadMarker(workDir)
        stage = Stage.DOWNLOAD
        val current = updateJob(job.id) {
            it.copy(
                status = TranscriptionJobStatus.DOWNLOADING,
                progressStage = TranscriptionStages.downloading(0),
                progressPercent = 0
            )
        }
        promote(current, TranscriptionStages.downloading(0), 0)
        val raw = downloadWithProgress(current, workDir)
        recordDownloadMarker(workDir, raw)
        return raw
    }

    private suspend fun downloadWithProgress(job: TranscriptionJobEntity, workDir: File): File = coroutineScope {
        val progress = Channel<Int>(Channel.CONFLATED)
        val updater = launch {
            for (percent in progress) {
                val updated = updateJobOrNull(job.id) {
                    it.copy(
                        progressStage = TranscriptionStages.downloading(percent),
                        progressPercent = percent
                    )
                } ?: break
                promote(updated, TranscriptionStages.downloading(percent), percent)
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
        val latest = requireActiveJob(job.id)
        var completed = decodeCompleted(latest.completedChunksJson)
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
        }
        promote(current, TranscriptionStages.transcribing(done, ordered.size))

        for (chunk in ordered) {
            requireActiveJob(job.id)
            val key = chunk.index.toString()
            if (completed.containsKey(key)) continue
            chunkIndex = chunk.index
            val prompt = promptBefore(chunk.index, completed)
            val transcript = client.transcribeChunkFile(
                config = config,
                audioFile = File(chunk.filePath),
                chunkDurationSec = chunk.durationSeconds,
                prompt = prompt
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
            }
            promote(current, stageText)
        }
        return completed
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
        val segments = chunks.sortedBy { it.index }.flatMap { chunk ->
            completed[chunk.index.toString()].orEmpty()
        }
        val chapters = resolveChapters(job, segments, config)

        stage = Stage.HANDOFF
        val formatting = updateJob(job.id) {
            it.copy(progressStage = TranscriptionStages.FORMATTING, progressPercent = null)
        }
        promote(formatting, TranscriptionStages.FORMATTING)

        val markdown = TranscriptFormatter.format(
            videoId = formatting.videoId,
            segments = segments,
            chapters = chapters,
            includeTimestamps = config.includeTimestamps
        )
        if (markdown.isBlank()) {
            throw IllegalStateException(applicationContext.getString(R.string.youtube_transcription_failed))
        }
        return markdown
    }

    /**
     * Creator chapters win when the video has more than one. Otherwise the
     * outline model splits the transcript, and a failed outline keeps the
     * creator's single chapter instead of failing the transcription.
     */
    private suspend fun resolveChapters(
        job: TranscriptionJobEntity,
        segments: List<TranscriptSegment>,
        config: AudioTranscriptionConfig
    ): List<VideoChapter> {
        val creator = decodeChapters(job.chaptersJson)
        if (creator.size >= MIN_CHAPTERS) return creator
        if (config.outlineModel.isBlank() || segments.isEmpty()) return creator

        stage = Stage.OUTLINE
        val outlining = updateJob(job.id) {
            it.copy(progressStage = TranscriptionStages.OUTLINING, progressPercent = null)
        }
        promote(outlining, TranscriptionStages.OUTLINING)
        val generated = outliner.outline(config, outlining.title, segments, outlining.durationSeconds)
        if (generated.size < MIN_CHAPTERS) return creator
        updateJob(job.id) {
            it.copy(chaptersJson = encodeChapters(generated))
        }
        return generated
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
        }
        promote(uploading, TranscriptionStages.UPLOADING)

        val title = uploading.title.ifBlank { uploading.videoId }
        val prepared = articleRepository.prepareAudioHandoff(
            text = markdown,
            title = title,
            url = uploading.sourceUrl,
            author = uploading.author
        )
        val committed = database.withTransaction {
            val active = jobsDao.getById(uploading.id)
            if (active == null || active.status == TranscriptionJobStatus.CANCELLED) {
                return@withTransaction false
            }
            articleRepository.insertAudioHandoff(prepared)
            jobsDao.deleteById(uploading.id)
            true
        }
        if (!committed) throw CancellationException("Job was cancelled before handoff")

        // The transcript is committed, so its audio is finished work no matter
        // what the follow-up scheduling or sync does.
        reportedSuspendResult(OP_DELETE_HANDED_OFF_AUDIO) { deleteWorkDir(uploading.id) }
        reportedResult(OP_SCHEDULE_AFTER_HANDOFF) { articleRepository.afterAudioHandoff(prepared) }
        if (prepared is PreparedAudioHandoff.Server && networkMonitor.isOnline.value) {
            syncQuietly()
        }
    }

    // Any sync failure is retried by the outbox and must not fail a finished transcript.
    private suspend fun syncQuietly() {
        reportedSuspendResult(OP_SYNC_AFTER_HANDOFF) { syncEngine.sync() }
    }

    // ---------------------------------------------------------------------
    // Cancellation and failure
    // ---------------------------------------------------------------------

    private suspend fun handleCancellation(jobId: String, scheduleRemaining: Boolean) = withContext(NonCancellable) {
        reportedResult(OP_CANCEL_PROCESS) { extractor.cancelProcess(jobId) }
        val cancelledByUser = stopReason == WorkInfo.STOP_REASON_CANCELLED_BY_APP
        val job = reportedSuspendResult(OP_READ_CANCELLED_JOB) { jobsDao.getById(jobId) }.getOrNull()
        val isUserStopped = cancelledByUser || job == null || job.status == TranscriptionJobStatus.CANCELLED
        if (cancelledByUser && job != null && job.status != TranscriptionJobStatus.CANCELLED) {
            reportedSuspendResult(OP_PERSIST_CANCELLATION) {
                if (job.status == TranscriptionJobStatus.QUEUED) {
                    jobsDao.deleteById(jobId)
                } else {
                    jobsDao.upsert(
                        job.copy(
                            status = TranscriptionJobStatus.CANCELLED,
                            progressStage = "",
                            progressPercent = null,
                            updatedAt = nowIsoTimestamp()
                        )
                    )
                }
            }
        }
        if (isUserStopped) {
            reportedSuspendResult(OP_DELETE_CANCELLED_AUDIO) { deleteWorkDir(jobId) }
            if (scheduleRemaining) scheduleRemainingPendingJobs()
        }
    }

    private suspend fun scheduleRemainingPendingJobs() {
        val remaining = reportedSuspendResult(OP_CHECK_REMAINING_JOBS) {
            jobsDao.hasAnyWithStatus(TranscriptionRepository.PENDING_STATUSES)
        }.getOrDefault(false)
        if (!remaining) return
        val wifiOnly = reportedSuspendResult(OP_READ_QUEUE_CONFIG) {
            configStore.snapshot().wifiOnly
        }.getOrDefault(false)
        reportedResult(OP_SCHEDULE_REMAINING_JOBS) {
            WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                TranscriptionRepository.QUEUE_NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                TranscriptionRepository.drainWorkRequest(wifiOnly)
            )
        }
    }

    private suspend fun fail(jobId: String, error: Throwable) {
        reportFailure(error)
        val job = try {
            jobsDao.getById(jobId)
        } catch (persistenceError: Throwable) {
            if (persistenceError.isFatal()) throw persistenceError
            reportNonFatal(persistenceError, OP_READ_FAILED_JOB)
            throw persistenceError
        } ?: return
        if (job.status == TranscriptionJobStatus.CANCELLED) {
            reportedSuspendResult(OP_DELETE_CANCELLED_AUDIO) { deleteWorkDir(jobId) }
            return
        }
        try {
            jobsDao.upsert(
                job.copy(
                    status = TranscriptionJobStatus.FAILED,
                    error = userMessage(error),
                    progressStage = "",
                    progressPercent = null,
                    updatedAt = nowIsoTimestamp()
                )
            )
        } catch (persistenceError: Throwable) {
            if (persistenceError.isFatal()) throw persistenceError
            reportNonFatal(persistenceError, OP_PERSIST_FAILURE)
            throw persistenceError
        }
    }

    private fun userMessage(error: Throwable): String {
        val fallback = reportedResult(OP_READ_FAILURE_MESSAGE) {
            applicationContext.getString(R.string.youtube_transcription_failed)
        }.getOrDefault(DEFAULT_FAILURE_MESSAGE)
        return when (error) {
            is AudioExtractionException, is AudioTranscriptionError -> error.message.orEmpty()
            else -> fallback
        }.ifBlank { fallback }
    }

    /** Reports shape only: never a URL, a title, a key, or a transcript fragment. */
    private fun reportFailure(error: Throwable) {
        val attributes = buildMap {
            httpStatusOf(error)?.let { put(KEY_HTTP_STATUS, it) }
            chunkIndex?.let { put(KEY_CHUNK_INDEX, it) }
            chunkCount?.let { put(KEY_CHUNK_COUNT, it) }
            durationBucket()?.let { put(KEY_DURATION_BUCKET, it) }
        }
        reportError(error, OP_PIPELINE_FAILURE, attributes)
    }

    private fun reportNonFatal(error: Throwable, operation: String) {
        reportError(error, operation, emptyMap())
    }

    private fun reportError(error: Throwable, operation: String, attributes: Map<String, Any>) {
        val details = buildMap {
            put(KEY_STAGE, stage.tag)
            put(KEY_OPERATION, operation)
            put(KEY_EXCEPTION_CLASS, error.javaClass.simpleName)
            putAll(attributes)
        }
        val safeError = sanitizedError(error, operation)
        AppLog.error(TAG, "$operation failed (${error.javaClass.simpleName})", safeError)
        try {
            telemetry.captureException(safeError, TelemetryArea.AUDIO, details)
        } catch (captureError: Exception) {
            AppLog.error(
                TAG,
                "Sentry capture failed (${captureError.javaClass.simpleName})",
                sanitizedError(captureError, OP_SENTRY_CAPTURE)
            )
        } catch (captureError: LinkageError) {
            AppLog.error(
                TAG,
                "Sentry capture failed (${captureError.javaClass.simpleName})",
                sanitizedError(captureError, OP_SENTRY_CAPTURE)
            )
        }
    }

    private fun Throwable.isFatal(): Boolean = this is VirtualMachineError || this is ThreadDeath

    private fun <T> reportedResult(operation: String, block: () -> T): kotlin.Result<T> = try {
        kotlin.Result.success(block())
    } catch (error: Throwable) {
        if (error.isFatal()) throw error
        reportNonFatal(error, operation)
        kotlin.Result.failure(error)
    }

    private suspend fun <T> reportedSuspendResult(operation: String, block: suspend () -> T): kotlin.Result<T> = try {
        kotlin.Result.success(block())
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        if (error.isFatal()) throw error
        reportNonFatal(error, operation)
        kotlin.Result.failure(error)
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

    private suspend fun requireActiveJob(jobId: String): TranscriptionJobEntity {
        currentCoroutineContext().ensureActive()
        val current = jobsDao.getById(jobId) ?: throw CancellationException("Job was removed")
        if (current.status == TranscriptionJobStatus.CANCELLED) {
            throw CancellationException("Job was cancelled")
        }
        return current
    }

    private suspend fun updateJob(
        jobId: String,
        transform: (TranscriptionJobEntity) -> TranscriptionJobEntity
    ): TranscriptionJobEntity {
        val current = requireActiveJob(jobId)
        val updated = transform(current).copy(updatedAt = nowIsoTimestamp())
        jobsDao.upsert(updated)
        return updated
    }

    private suspend fun updateJobOrNull(
        jobId: String,
        transform: (TranscriptionJobEntity) -> TranscriptionJobEntity
    ): TranscriptionJobEntity? {
        val current = jobsDao.getById(jobId) ?: return null
        if (current.status == TranscriptionJobStatus.CANCELLED) return null
        val updated = transform(current).copy(updatedAt = nowIsoTimestamp())
        jobsDao.upsert(updated)
        return updated
    }

    private suspend fun promote(job: TranscriptionJobEntity?, stageText: String, percent: Int? = null) {
        reportedSuspendResult(OP_FOREGROUND_PROMOTION) {
            setForeground(notifications.foregroundInfo(id, job?.title.orEmpty(), stageText, percent))
        }
    }

    private suspend fun deleteWorkDir(jobId: String) = withContext(Dispatchers.IO) {
        workDir(jobId).deleteRecursively()
    }

    private fun workDir(jobId: String): File =
        File(applicationContext.cacheDir, "${TranscriptionRepository.CACHE_DIR_NAME}/$jobId")

    private suspend fun existingDownloadedAudio(workDir: File): File? = withContext(Dispatchers.IO) {
        val marker = downloadMarkerFile(workDir)
        if (!marker.isFile) return@withContext null
        val fileName = reportedResult(OP_READ_DOWNLOAD_MARKER) { marker.readText().trim() }.getOrDefault("")
        if (fileName.isEmpty() || fileName.contains('/') || fileName.contains('\\')) return@withContext null
        File(workDir, fileName).takeIf { it.parentFile == workDir && it.isFile && it.length() > 0L }
    }

    private suspend fun recordDownloadMarker(workDir: File, rawAudioFile: File) = withContext(Dispatchers.IO) {
        if (rawAudioFile.parentFile == workDir) {
            workDir.mkdirs()
            downloadMarkerFile(workDir).writeText(rawAudioFile.name)
        }
    }

    private suspend fun clearDownloadMarker(workDir: File) = withContext(Dispatchers.IO) {
        downloadMarkerFile(workDir).delete()
    }

    private fun downloadMarkerFile(workDir: File): File = File(workDir, DOWNLOAD_COMPLETE_MARKER)

    private fun retainCompatibleCompleted(
        previous: List<AudioChunkSpec>,
        regenerated: List<AudioChunkSpec>,
        completed: Map<String, List<TranscriptSegment>>
    ): Map<String, List<TranscriptSegment>> {
        if (previous.isEmpty() || completed.isEmpty() || previous.size != regenerated.size) return emptyMap()
        val compatible = previous.sortedBy { it.index }.zip(regenerated.sortedBy { it.index }).all { (old, fresh) ->
            old.index == fresh.index &&
                abs(old.offsetSeconds - fresh.offsetSeconds) <= CHUNK_OFFSET_TOLERANCE_SECONDS &&
                abs(old.durationSeconds - fresh.durationSeconds) <= CHUNK_OFFSET_TOLERANCE_SECONDS
        }
        return if (compatible) completed else emptyMap()
    }

    private fun encodeChunks(chunks: List<AudioChunkSpec>): String = DeepReaderJson.encodeToString(
        chunks.map { it.toStoredChunk() }
    )

    private fun decodeChunks(raw: String): List<AudioChunkSpec> {
        if (raw.isBlank()) return emptyList()
        return reportedResult(OP_DECODE_CHUNKS) {
            DeepReaderJson.decodeFromString<List<StoredChunk>>(raw).map { it.toChunkSpec() }
        }.getOrDefault(emptyList())
    }

    private fun encodeCompleted(completed: Map<String, List<TranscriptSegment>>): String =
        DeepReaderJson.encodeToString(completed)

    private fun decodeCompleted(raw: String): Map<String, List<TranscriptSegment>> {
        if (raw.isBlank()) return emptyMap()
        return reportedResult(OP_DECODE_COMPLETED) {
            DeepReaderJson.decodeFromString<Map<String, List<TranscriptSegment>>>(raw)
        }.getOrDefault(emptyMap())
    }

    private fun encodeChapters(chapters: List<VideoChapter>): String = DeepReaderJson.encodeToString(chapters)

    private fun decodeChapters(raw: String): List<VideoChapter> {
        if (raw.isBlank()) return emptyList()
        return reportedResult(OP_DECODE_CHAPTERS) {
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
        OUTLINE("outline"),
        HANDOFF("handoff")
    }

    companion object {
        /** Key of the job id in the worker input data. */
        const val KEY_JOB_ID = "job_id"

        private const val TAG = "Transcription"
        private const val DEFAULT_FAILURE_MESSAGE = "Transcription failed"
        private const val PROMPT_CHARACTERS = 200

        private const val OP_PIPELINE_FAILURE = "pipeline"
        private const val OP_DELETE_HANDED_OFF_AUDIO = "delete_handed_off_audio"
        private const val OP_SCHEDULE_AFTER_HANDOFF = "schedule_after_handoff"
        private const val OP_SYNC_AFTER_HANDOFF = "sync_after_handoff"
        private const val OP_CANCEL_PROCESS = "cancel_process"
        private const val OP_READ_CANCELLED_JOB = "read_cancelled_job"
        private const val OP_PERSIST_CANCELLATION = "persist_cancellation"
        private const val OP_DELETE_CANCELLED_AUDIO = "delete_cancelled_audio"
        private const val OP_CHECK_REMAINING_JOBS = "check_remaining_jobs"
        private const val OP_READ_QUEUE_CONFIG = "read_queue_config"
        private const val OP_SCHEDULE_REMAINING_JOBS = "schedule_remaining_jobs"
        private const val OP_READ_FAILED_JOB = "read_failed_job"
        private const val OP_PERSIST_FAILURE = "persist_failure"
        private const val OP_READ_FAILURE_MESSAGE = "read_failure_message"
        private const val OP_SENTRY_CAPTURE = "sentry_capture"
        private const val OP_FOREGROUND_PROMOTION = "foreground_promotion"
        private const val OP_READ_DOWNLOAD_MARKER = "read_download_marker"
        private const val OP_DECODE_CHUNKS = "decode_chunks"
        private const val OP_DECODE_COMPLETED = "decode_completed"
        private const val OP_DECODE_CHAPTERS = "decode_chapters"
        private const val MIN_CHAPTERS = 2
        private const val DOWNLOAD_COMPLETE_MARKER = ".downloaded"
        private const val CHUNK_OFFSET_TOLERANCE_SECONDS = 0.5
        private const val TEN_MINUTES_SECONDS = 600
        private const val THIRTY_MINUTES_SECONDS = 1_800
        private const val SIXTY_MINUTES_SECONDS = 3_600

        private const val BUCKET_UNDER_TEN = "<10m"
        private const val BUCKET_TEN_TO_THIRTY = "10-30m"
        private const val BUCKET_THIRTY_TO_SIXTY = "30-60m"
        private const val BUCKET_OVER_SIXTY = ">60m"

        private const val KEY_STAGE = "stage"
        private const val KEY_OPERATION = "operation"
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
    const val OUTLINING = "Outlining transcript..."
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

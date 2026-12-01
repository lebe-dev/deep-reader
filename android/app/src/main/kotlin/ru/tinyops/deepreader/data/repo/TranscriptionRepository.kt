package ru.tinyops.deepreader.data.repo

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.ingest.UlidGenerator
import ru.tinyops.deepreader.core.transcript.YouTubeUrl
import ru.tinyops.deepreader.core.transcript.YouTubeUrlResult
import ru.tinyops.deepreader.data.audio.YoutubeAudioExtractor
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.TranscriptionJobEntity
import ru.tinyops.deepreader.data.db.TranscriptionJobStatus
import ru.tinyops.deepreader.data.nowIsoTimestamp
import ru.tinyops.deepreader.data.prefs.EncryptedAudioConfigStore
import ru.tinyops.deepreader.data.work.TranscriptionStages
import ru.tinyops.deepreader.data.work.YoutubeTranscriptionWorker

/** Cancels queued transcriptions and wipes their temporary audio on destructive resets. */
fun interface TranscriptionQueueCleaner {
    suspend fun cancelAllAndClear()
}

/**
 * Queues, observes, and cancels YouTube transcriptions.
 *
 * The job row is written before the serial drain worker is scheduled, so the
 * library always has a record of a queued video and a failed schedule can be
 * rolled back. A single unique drain worker processes queued rows one by one,
 * so a failure or cancellation on one video never strands subsequent videos.
 * Audio files live under `cacheDir/youtube_audio/<jobId>` and are removed with
 * the job, on startup for stale ids, and on demand from the storage settings.
 */
@Suppress("TooManyFunctions")
@Singleton
class TranscriptionRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val database: DeepReaderDatabase,
    private val extractor: YoutubeAudioExtractor,
    private val audioConfigStore: EncryptedAudioConfigStore
) : TranscriptionQueueCleaner {
    private val jobsDao get() = database.transcriptionJobDao()

    /** Every queued, running, failed, and cancelled job, newest first. */
    val jobs: Flow<List<TranscriptionJobEntity>> = jobsDao.observeAll()

    /**
     * Validates [rawUrl], stores a queued job, and schedules the serial queue.
     *
     * The queue runs one video at a time, so concurrent downloads never compete
     * for memory and thermals.
     */
    suspend fun enqueue(rawUrl: String, initialTitle: String = ""): Result<String> {
        val parsed = when (val result = YouTubeUrl.validate(rawUrl)) {
            is YouTubeUrlResult.Valid -> result.url
            is YouTubeUrlResult.Invalid -> return Result.failure(
                IllegalArgumentException(context.getString(R.string.youtube_transcription_invalid_url))
            )
        }
        val config = audioConfigStore.snapshot()
        val jobId = UlidGenerator.next()
        val now = nowIsoTimestamp()
        jobsDao.upsert(
            TranscriptionJobEntity(
                id = jobId,
                videoId = parsed.videoId,
                sourceUrl = parsed.canonicalUrl,
                title = initialTitle.trim(),
                author = "",
                durationSeconds = 0,
                status = TranscriptionJobStatus.QUEUED,
                progressStage = TranscriptionStages.QUEUED,
                progressPercent = null,
                error = "",
                chaptersJson = "",
                chunksJson = "",
                completedChunksJson = "",
                workId = "",
                createdAt = now,
                updatedAt = now
            )
        )
        return try {
            scheduleQueue(wifiOnly = config.wifiOnly)
            Result.success(jobId)
        } catch (error: IllegalStateException) {
            jobsDao.deleteById(jobId)
            Result.failure(error)
        }
    }

    /**
     * Stops a running job and drops its audio.
     *
     * A job that never started is removed outright without interrupting an
     * active run; a running one becomes [TranscriptionJobStatus.CANCELLED] so
     * the card can explain what happened, and any remaining queued videos keep
     * running on a fresh worker.
     */
    suspend fun cancel(jobId: String) {
        val job = jobsDao.getById(jobId) ?: return
        if (job.status == TranscriptionJobStatus.QUEUED) {
            jobsDao.deleteById(jobId)
            deleteWorkDir(jobId)
            return
        }
        if (job.status !in RUNNING_STATUSES) return
        jobsDao.upsert(
            job.copy(
                status = TranscriptionJobStatus.CANCELLED,
                progressStage = "",
                progressPercent = null,
                updatedAt = nowIsoTimestamp()
            )
        )
        cancelWork(job.workId)
        extractor.cancelProcess(jobId)
        deleteWorkDir(jobId)
        scheduleIfPending()
    }

    /**
     * Requeues a failed or cancelled job, keeping the chunks that already
     * transcribed.
     *
     * The chunk manifest and the completed checkpoint stay in Room, so the
     * worker skips the download, FFmpeg, and every finished Whisper request.
     */
    suspend fun retry(jobId: String) {
        val job = jobsDao.getById(jobId) ?: return
        if (job.status != TranscriptionJobStatus.FAILED && job.status != TranscriptionJobStatus.CANCELLED) return
        val config = audioConfigStore.snapshot()
        jobsDao.upsert(
            job.copy(
                status = TranscriptionJobStatus.QUEUED,
                progressStage = TranscriptionStages.QUEUED,
                progressPercent = null,
                error = "",
                workId = "",
                updatedAt = nowIsoTimestamp()
            )
        )
        try {
            scheduleQueue(wifiOnly = config.wifiOnly)
        } catch (error: IllegalStateException) {
            jobsDao.upsert(job)
            throw error
        }
    }

    /** Stops a job if it still runs, removes its audio, and deletes the row. */
    suspend fun dismiss(jobId: String) {
        val job = jobsDao.getById(jobId) ?: return
        val wasRunning = job.status in RUNNING_STATUSES
        jobsDao.deleteById(jobId)
        if (wasRunning) {
            cancelWork(job.workId)
            extractor.cancelProcess(jobId)
        }
        deleteWorkDir(jobId)
        if (wasRunning) {
            scheduleIfPending()
        }
    }

    /** Cancels the whole queue and removes every job and cached audio dir. */
    override suspend fun cancelAllAndClear() {
        val jobs = jobsDao.getAll()
        jobsDao.clear()
        workManager().cancelUniqueWork(QUEUE_NAME)
        jobs.forEach { extractor.cancelProcess(it.id) }
        withContext(Dispatchers.IO) { cacheRoot().deleteRecursively() }
    }

    /** Deletes audio directories whose job row no longer exists. */
    suspend fun cleanupOrphanedCacheDirs() = withContext(Dispatchers.IO) {
        val root = cacheRoot()
        val known = jobsDao.getAllIds().toSet()
        root.listFiles { file -> file.isDirectory }
            ?.filter { it.name !in known }
            ?.forEach { it.deleteRecursively() }
    }

    /** Total bytes held by downloaded audio and chunk files. */
    suspend fun audioCacheBytes(): Long = withContext(Dispatchers.IO) {
        cacheRoot().walkBottomUp().filter { it.isFile }.sumOf { it.length() }
    }

    /**
     * Deletes audio of every job that is neither queued nor running right now.
     *
     * Inactive rows whose files are dropped also have their chunk manifest and
     * checkpoint cleared so a later retry rebuilds cleanly from scratch.
     */
    suspend fun clearInactiveAudioCache() = withContext(Dispatchers.IO) {
        val all = jobsDao.getAll()
        val protectedIds = all
            .filter { it.status in PROTECTED_CACHE_STATUSES }
            .map { it.id }
            .toSet()
        cacheRoot().listFiles { file -> file.isDirectory }
            ?.filter { it.name !in protectedIds }
            ?.forEach { it.deleteRecursively() }
        val cleared = all.filter {
            it.id !in protectedIds && (it.chunksJson.isNotBlank() || it.completedChunksJson.isNotBlank())
        }
        if (cleared.isNotEmpty()) {
            val now = nowIsoTimestamp()
            cleared.forEach { job ->
                jobsDao.upsert(job.copy(chunksJson = "", completedChunksJson = "", updatedAt = now))
            }
        }
    }

    /** Directory holding the downloaded audio and chunks of [jobId]. */
    fun workDir(jobId: String): File = File(cacheRoot(), jobId)

    private suspend fun scheduleIfPending() {
        if (jobsDao.hasAnyWithStatus(PENDING_STATUSES)) {
            val config = audioConfigStore.snapshot()
            runCatching { scheduleQueue(wifiOnly = config.wifiOnly) }
        }
    }

    private fun scheduleQueue(wifiOnly: Boolean) {
        workManager().enqueueUniqueWork(
            QUEUE_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            drainWorkRequest(wifiOnly)
        )
    }

    private fun cancelWork(workId: String) {
        val id = runCatching { UUID.fromString(workId) }.getOrNull() ?: return
        workManager().cancelWorkById(id)
    }

    private suspend fun deleteWorkDir(jobId: String) = withContext(Dispatchers.IO) {
        workDir(jobId).deleteRecursively()
    }

    private fun cacheRoot(): File = File(context.cacheDir, CACHE_DIR_NAME)

    private fun workManager(): WorkManager = WorkManager.getInstance(context)

    companion object {
        /** Serial queue shared by every transcription job. */
        const val QUEUE_NAME = "youtube_transcription_queue"

        /** Cache directory below `cacheDir` holding per-job audio. */
        const val CACHE_DIR_NAME = "youtube_audio"

        /** Statuses that represent an actively running pipeline step. */
        internal val RUNNING_STATUSES = setOf(
            TranscriptionJobStatus.PROBING,
            TranscriptionJobStatus.DOWNLOADING,
            TranscriptionJobStatus.EXTRACTING,
            TranscriptionJobStatus.TRANSCRIBING,
            TranscriptionJobStatus.UPLOADING
        )

        /** Statuses that the drain worker should pick up or resume. */
        internal val PENDING_STATUSES = RUNNING_STATUSES + TranscriptionJobStatus.QUEUED

        /** Statuses whose cached audio must stay untouched during cache cleanup. */
        private val PROTECTED_CACHE_STATUSES = PENDING_STATUSES

        /** Builds a drain request with the configured network constraint. */
        internal fun drainWorkRequest(wifiOnly: Boolean): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<YoutubeTranscriptionWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                        .build()
                )
                .build()
    }
}

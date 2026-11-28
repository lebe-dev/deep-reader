package ru.tinyops.deepreader.data.repo

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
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

/**
 * Queues, observes, and cancels YouTube transcriptions.
 *
 * The job row is written before the worker is enqueued, so the library always
 * has a record of a queued video and a failed enqueue can be rolled back. Audio
 * files live under `cacheDir/youtube_audio/<jobId>` and are removed with the
 * job, on startup for stale ids, and on demand from the storage settings.
 */
@Suppress("TooManyFunctions")
@Singleton
class TranscriptionRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val database: DeepReaderDatabase,
    private val extractor: YoutubeAudioExtractor,
    private val audioConfigStore: EncryptedAudioConfigStore
) {
    private val jobsDao get() = database.transcriptionJobDao()

    /** Every queued, running, failed, and cancelled job, newest first. */
    val jobs: Flow<List<TranscriptionJobEntity>> = jobsDao.observeAll()

    /**
     * Validates [rawUrl], stores a queued job, and puts it on the serial queue.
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
        val request = workRequest(jobId, wifiOnly = config.wifiOnly)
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
                workId = request.id.toString(),
                createdAt = now,
                updatedAt = now
            )
        )
        return try {
            enqueue(request)
            Result.success(jobId)
        } catch (error: IllegalStateException) {
            jobsDao.deleteById(jobId)
            Result.failure(error)
        }
    }

    /**
     * Stops a running job and drops its audio.
     *
     * A job that never started is removed outright; a running one becomes
     * [TranscriptionJobStatus.CANCELLED] so the card can explain what happened.
     */
    suspend fun cancel(jobId: String) {
        val job = jobsDao.getById(jobId) ?: return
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
        cancelWork(job.workId)
        extractor.cancelProcess(jobId)
        deleteWorkDir(jobId)
    }

    /**
     * Requeues a failed job, keeping the chunks that already transcribed.
     *
     * The chunk manifest and the completed checkpoint stay in Room, so the
     * worker skips the download, FFmpeg, and every finished Whisper request.
     */
    suspend fun retry(jobId: String) {
        val job = jobsDao.getById(jobId) ?: return
        cancelWork(job.workId)
        val config = audioConfigStore.snapshot()
        val request = workRequest(jobId, wifiOnly = config.wifiOnly)
        jobsDao.upsert(
            job.copy(
                status = TranscriptionJobStatus.QUEUED,
                progressStage = TranscriptionStages.QUEUED,
                progressPercent = null,
                error = "",
                workId = request.id.toString(),
                updatedAt = nowIsoTimestamp()
            )
        )
        enqueue(request)
    }

    /** Stops a job if it still runs, removes its audio, and deletes the row. */
    suspend fun dismiss(jobId: String) {
        val job = jobsDao.getById(jobId) ?: return
        cancelWork(job.workId)
        extractor.cancelProcess(jobId)
        deleteWorkDir(jobId)
        jobsDao.deleteById(jobId)
    }

    /** Cancels the whole queue and removes every job and cached audio dir. */
    suspend fun cancelAllAndClear() {
        workManager().cancelUniqueWork(QUEUE_NAME)
        val jobs = jobsDao.getAll()
        jobs.forEach { extractor.cancelProcess(it.id) }
        jobsDao.clear()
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

    /** Deletes audio of every job that is not running right now. */
    suspend fun clearInactiveAudioCache() = withContext(Dispatchers.IO) {
        val active = jobsDao.getAll()
            .filter { it.status in ACTIVE_STATUSES }
            .map { it.id }
            .toSet()
        cacheRoot().listFiles { file -> file.isDirectory }
            ?.filter { it.name !in active }
            ?.forEach { it.deleteRecursively() }
    }

    /** Directory holding the downloaded audio and chunks of [jobId]. */
    fun workDir(jobId: String): File = File(cacheRoot(), jobId)

    private fun workRequest(jobId: String, wifiOnly: Boolean): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<YoutubeTranscriptionWorker>()
            .setConstraints(networkConstraints(wifiOnly))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .setInputData(workDataOf(YoutubeTranscriptionWorker.KEY_JOB_ID to jobId))
            .build()

    private fun networkConstraints(wifiOnly: Boolean): Constraints = Constraints.Builder()
        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .build()

    private fun enqueue(request: OneTimeWorkRequest) {
        workManager().enqueueUniqueWork(QUEUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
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

        private const val INITIAL_BACKOFF_SECONDS = 30L

        private val ACTIVE_STATUSES = setOf(
            TranscriptionJobStatus.PROBING,
            TranscriptionJobStatus.DOWNLOADING,
            TranscriptionJobStatus.EXTRACTING,
            TranscriptionJobStatus.TRANSCRIBING,
            TranscriptionJobStatus.UPLOADING
        )
    }
}

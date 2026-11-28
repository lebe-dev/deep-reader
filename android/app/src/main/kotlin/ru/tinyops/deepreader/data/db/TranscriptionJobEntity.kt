package ru.tinyops.deepreader.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** Pipeline stage of an in-flight YouTube transcription. */
object TranscriptionJobStatus {
    const val QUEUED = "queued"
    const val PROBING = "probing"
    const val DOWNLOADING = "downloading"
    const val EXTRACTING = "extracting"
    const val TRANSCRIBING = "transcribing"
    const val UPLOADING = "uploading"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"
}

/**
 * One queued or running YouTube transcription.
 *
 * Jobs live outside `articles_meta` so a full server sync cannot remove a row
 * while its audio is still being processed. The JSON columns hold the video
 * chapters, the audio chunk manifest, and the chunk indexes already transcribed,
 * so a retry resumes from the first unfinished chunk.
 */
@Entity(tableName = "transcription_jobs")
data class TranscriptionJobEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "video_id") val videoId: String,
    @ColumnInfo(name = "source_url") val sourceUrl: String,
    val title: String,
    val author: String,
    @ColumnInfo(name = "duration_seconds") val durationSeconds: Int,
    val status: String,
    @ColumnInfo(name = "progress_stage") val progressStage: String,
    @ColumnInfo(name = "progress_percent") val progressPercent: Int?,
    val error: String,
    @ColumnInfo(name = "chapters_json") val chaptersJson: String,
    @ColumnInfo(name = "chunks_json") val chunksJson: String,
    @ColumnInfo(name = "completed_chunks_json") val completedChunksJson: String,
    @ColumnInfo(name = "work_id") val workId: String,
    @ColumnInfo(name = "created_at") val createdAt: String,
    @ColumnInfo(name = "updated_at") val updatedAt: String
)

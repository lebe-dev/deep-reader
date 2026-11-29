package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Queued and running YouTube transcriptions. */
@Dao
abstract class TranscriptionJobDao {
    @Query("SELECT * FROM transcription_jobs ORDER BY created_at DESC")
    abstract fun observeAll(): Flow<List<TranscriptionJobEntity>>

    @Query("SELECT * FROM transcription_jobs WHERE id = :id")
    abstract suspend fun getById(id: String): TranscriptionJobEntity?

    @Query("SELECT * FROM transcription_jobs ORDER BY created_at ASC")
    abstract suspend fun getAll(): List<TranscriptionJobEntity>

    @Query(
        "SELECT * FROM transcription_jobs WHERE status IN (:statuses) " +
            "ORDER BY created_at ASC LIMIT 1"
    )
    abstract suspend fun getFirstByStatus(statuses: Set<String>): TranscriptionJobEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM transcription_jobs WHERE status IN (:statuses))")
    abstract suspend fun hasAnyWithStatus(statuses: Set<String>): Boolean

    @Query("SELECT id FROM transcription_jobs")
    abstract suspend fun getAllIds(): List<String>

    @Upsert
    abstract suspend fun upsert(job: TranscriptionJobEntity)

    @Query("DELETE FROM transcription_jobs WHERE id = :id")
    abstract suspend fun deleteById(id: String)

    @Query("DELETE FROM transcription_jobs")
    abstract suspend fun clear()
}

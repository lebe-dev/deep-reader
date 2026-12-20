package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.serialization.TimestampUtils

/** Reading progress, merged last-writer-wins on the update timestamp. */
@Dao
abstract class ProgressDao {
    @Query("SELECT * FROM progress ORDER BY updated_at DESC")
    abstract fun observeAll(): Flow<List<ProgressEntity>>

    @Query("SELECT * FROM progress WHERE article_id = :articleId")
    abstract fun observeById(articleId: String): Flow<ProgressEntity?>

    @Query("SELECT * FROM progress WHERE article_id = :articleId")
    abstract suspend fun getById(articleId: String): ProgressEntity?

    @Query("SELECT * FROM progress")
    abstract suspend fun getAll(): List<ProgressEntity>

    /** Idempotent, so a row re-sent at the inclusive cursor boundary is a no-op. */
    @Upsert
    abstract suspend fun upsert(progress: ProgressEntity)

    /** Writes only when [progress] is newer than the stored row. */
    @Transaction
    open suspend fun upsertIfNewer(progress: ProgressEntity) {
        val current = getById(progress.articleId)
        if (current == null || TimestampUtils.isNewer(progress.updatedAt, current.updatedAt)) {
            val boundary = progress.readBoundary ?: current?.readBoundary?.let {
                if (progress.position == 0) Progress.CLEARED_BOUNDARY else it
            }
            upsert(progress.copy(readBoundary = boundary))
        }
    }

    @Query("DELETE FROM progress WHERE article_id = :articleId")
    abstract suspend fun deleteById(articleId: String)
}

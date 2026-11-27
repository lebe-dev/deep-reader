package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import ru.tinyops.deepreader.core.serialization.TimestampUtils

/** Folded comment branches, merged last-writer-wins on the update timestamp. */
@Dao
abstract class ThreadCollapseDao {
    @Query("SELECT * FROM thread_collapse WHERE article_id = :articleId")
    abstract fun observeById(articleId: String): Flow<ThreadCollapseEntity?>

    @Query("SELECT * FROM thread_collapse WHERE article_id = :articleId")
    abstract suspend fun getById(articleId: String): ThreadCollapseEntity?

    @Query("SELECT * FROM thread_collapse")
    abstract suspend fun getAll(): List<ThreadCollapseEntity>

    /** Idempotent, so the whole set can be replayed without duplicating folds. */
    @Upsert
    abstract suspend fun upsert(collapse: ThreadCollapseEntity)

    /** Writes only when [collapse] is newer than the stored row. */
    @Transaction
    open suspend fun upsertIfNewer(collapse: ThreadCollapseEntity) {
        val current = getById(collapse.articleId)
        if (current == null || TimestampUtils.isNewer(collapse.updatedAt, current.updatedAt)) {
            upsert(collapse)
        }
    }
}

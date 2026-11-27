package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Library metadata cache. */
@Dao
abstract class ArticleMetaDao {
    @Query("SELECT * FROM articles_meta ORDER BY created_at DESC")
    abstract fun observeAll(): Flow<List<ArticleMetaEntity>>

    @Query("SELECT * FROM articles_meta WHERE id = :id")
    abstract fun observeById(id: String): Flow<ArticleMetaEntity?>

    @Query("SELECT * FROM articles_meta WHERE id = :id")
    abstract suspend fun getById(id: String): ArticleMetaEntity?

    @Query("SELECT * FROM articles_meta")
    abstract suspend fun getAll(): List<ArticleMetaEntity>

    @Query("SELECT COUNT(*) FROM articles_meta")
    abstract suspend fun count(): Int

    /** Idempotent, so a row re-sent at the inclusive cursor boundary is a no-op. */
    @Upsert
    abstract suspend fun upsert(article: ArticleMetaEntity)

    /** Idempotent batch variant of [upsert]. */
    @Upsert
    abstract suspend fun upsertAll(articles: List<ArticleMetaEntity>)

    @Query("UPDATE articles_meta SET pinned = :pinned WHERE id = :id")
    abstract suspend fun setPinned(id: String, pinned: Boolean)

    @Query("DELETE FROM articles_meta")
    abstract suspend fun clear()
}

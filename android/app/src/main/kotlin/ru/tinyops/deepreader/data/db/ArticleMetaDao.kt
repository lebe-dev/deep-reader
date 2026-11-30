package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Library metadata cache. */
@Suppress("TooManyFunctions")
@Dao
abstract class ArticleMetaDao {
    @Query("SELECT * FROM articles_meta ORDER BY created_at DESC")
    abstract fun observeAll(): Flow<List<ArticleMetaEntity>>

    @Query("SELECT * FROM articles_meta WHERE id = :id")
    abstract fun observeById(id: String): Flow<ArticleMetaEntity?>

    @Query("SELECT * FROM articles_meta WHERE id = :id")
    abstract suspend fun getById(id: String): ArticleMetaEntity?

    @Query("SELECT * FROM articles_meta WHERE url_hash = :urlHash LIMIT 1")
    abstract suspend fun getByUrlHash(urlHash: String): ArticleMetaEntity?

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

    /** Stores the failure detail together with the truncated provider output. */
    @Query("UPDATE articles_meta SET error = :error, raw_response = :rawResponse WHERE id = :id")
    abstract suspend fun updateRawResponse(id: String, error: String, rawResponse: String)

    @Query(
        "SELECT * FROM articles_meta WHERE status IN " +
            "('queued', 'fetching', 'fetched', 'enriching', 'topup_queued') ORDER BY created_at ASC"
    )
    abstract fun observePendingWork(): Flow<List<ArticleMetaEntity>>

    @Query(
        "SELECT COUNT(*) FROM articles_meta WHERE status IN " +
            "('queued', 'fetching', 'fetched', 'enriching', 'topup_queued')"
    )
    abstract fun observePendingWorkCount(): Flow<Int>

    @Query(
        "SELECT * FROM articles_meta WHERE status IN " +
            "('queued', 'fetching', 'fetched', 'enriching', 'topup_queued') ORDER BY created_at ASC"
    )
    abstract suspend fun getPendingWork(): List<ArticleMetaEntity>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM articles_meta WHERE status IN " +
            "('queued', 'fetching', 'fetched', 'enriching', 'topup_queued'))"
    )
    abstract suspend fun hasPendingWork(): Boolean

    /**
     * Server-mode articles whose pipeline partly runs on this device.
     *
     * Enriched rows are included so a crash between local enrichment and the
     * upload enqueue is recovered on the next run.
     */
    @Query(
        "SELECT * FROM articles_meta WHERE local_pipeline != '' AND status IN " +
            "('queued', 'fetching', 'fetched', 'enriching', 'topup_queued', 'enriched') " +
            "ORDER BY created_at ASC"
    )
    abstract suspend fun getLocalPipelineWork(): List<ArticleMetaEntity>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM articles_meta WHERE local_pipeline != '' AND status IN " +
            "('queued', 'fetching', 'fetched', 'enriching', 'topup_queued', 'enriched'))"
    )
    abstract suspend fun hasLocalPipelineWork(): Boolean

    @Query("DELETE FROM articles_meta")
    abstract suspend fun clear()
}

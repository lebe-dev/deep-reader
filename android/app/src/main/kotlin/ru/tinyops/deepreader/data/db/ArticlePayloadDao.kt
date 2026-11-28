package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import ru.tinyops.deepreader.core.model.ArticleStatus

/** Cached article bodies. */
@Dao
abstract class ArticlePayloadDao {
    @Query("SELECT * FROM articles_payload WHERE id = :id")
    abstract fun observeById(id: String): Flow<ArticlePayloadEntity?>

    @Query("SELECT * FROM articles_payload WHERE id = :id")
    abstract suspend fun getById(id: String): ArticlePayloadEntity?

    /** Ids with a cached body, used to mark library rows that are readable offline. */
    @Query("SELECT id FROM articles_payload")
    abstract fun observeCachedIds(): Flow<List<String>>

    @Query("SELECT COUNT(*) FROM articles_payload")
    abstract suspend fun count(): Int

    /** Idempotent, so a payload re-fetched at the inclusive cursor boundary is a no-op. */
    @Upsert
    abstract suspend fun upsert(payload: ArticlePayloadEntity)

    /**
     * Ids of articles whose cached payload must be fetched again.
     *
     * A payload is stale when it is absent, was built for a different enrichment
     * version, or was synced for a different article timestamp. The article
     * timestamp stands in for the missing metadata column and is compared
     * against [ArticlePayloadEntity.syncedUpdatedAt].
     */
    @Query(
        "SELECT m.id FROM articles_meta AS m LEFT JOIN articles_payload AS p ON p.id = m.id " +
            "WHERE m.status = :status AND (p.id IS NULL " +
            "OR p.enrichment_version != m.enrichment_version " +
            "OR IFNULL(p.synced_updated_at, '') != IFNULL(m.enriched_at, ''))"
    )
    abstract suspend fun stalePayloadIds(status: String = ArticleStatus.ENRICHED): List<String>
}

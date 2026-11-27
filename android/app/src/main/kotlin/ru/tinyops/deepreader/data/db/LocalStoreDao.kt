package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/** Article cache counters used by the storage settings section. */
data class LocalCacheStats(
    val articles: Int,
    val payloads: Int,
    val outboxEntries: Int,
    val vocabEntries: Int
)

/**
 * Cross-table maintenance of the local cache.
 *
 * Article removal spans four tables, and the storage settings need to drop
 * cached bodies without touching queued writes, the cursor, or credentials.
 */
@Dao
abstract class LocalStoreDao {
    /** Removes an article together with its body and reading state. */
    @Transaction
    open suspend fun deleteCascade(ids: List<String>) {
        if (ids.isEmpty()) return
        deletePayloads(ids)
        deleteProgress(ids)
        deleteCollapse(ids)
        deleteArticles(ids)
    }

    /**
     * Removes every article absent from [keepIds], cascading to dependent rows.
     *
     * Only valid for a full sync, where absence from the response means the
     * article is gone server-side. Callers add locally queued deletions to
     * [keepIds] so an in-flight pull does not fight an optimistic delete.
     */
    @Transaction
    open suspend fun deleteMissingArticles(keepIds: List<String>) {
        val stale = if (keepIds.isEmpty()) allArticleIds() else articleIdsNotIn(keepIds)
        deleteCascade(stale)
    }

    /** Drops cached article bodies and keeps metadata, outbox, and the cursor. */
    @Query("DELETE FROM articles_payload")
    abstract suspend fun clearCachedPayloads()

    @Query(
        "SELECT (SELECT COUNT(*) FROM articles_meta) AS articles, " +
            "(SELECT COUNT(*) FROM articles_payload) AS payloads, " +
            "(SELECT COUNT(*) FROM outbox) AS outboxEntries, " +
            "(SELECT COUNT(*) FROM vocab_entries) AS vocabEntries"
    )
    abstract suspend fun cacheStats(): LocalCacheStats

    @Query("SELECT id FROM articles_meta WHERE id NOT IN (:keepIds)")
    abstract suspend fun articleIdsNotIn(keepIds: List<String>): List<String>

    @Query("SELECT id FROM articles_meta")
    abstract suspend fun allArticleIds(): List<String>

    @Query("DELETE FROM articles_payload WHERE id IN (:ids)")
    abstract suspend fun deletePayloads(ids: List<String>)

    @Query("DELETE FROM progress WHERE article_id IN (:ids)")
    abstract suspend fun deleteProgress(ids: List<String>)

    @Query("DELETE FROM thread_collapse WHERE article_id IN (:ids)")
    abstract suspend fun deleteCollapse(ids: List<String>)

    @Query("DELETE FROM articles_meta WHERE id IN (:ids)")
    abstract suspend fun deleteArticles(ids: List<String>)
}

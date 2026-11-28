package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/** Guards standalone vocabulary counting against repeated lookups. */
@Dao
abstract class LocalLookupDedupeDao {
    /** Returns a synthetic row id, or -1 when the span was already counted. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insert(entry: LocalLookupDedupeEntity): Long

    @Query(
        "SELECT EXISTS(SELECT 1 FROM local_lookup_dedupe " +
            "WHERE article_id = :articleId AND kind = :kind AND span_start = :spanStart)"
    )
    abstract suspend fun contains(articleId: String, kind: String, spanStart: Int): Boolean

    @Query("SELECT * FROM local_lookup_dedupe")
    abstract suspend fun getAll(): List<LocalLookupDedupeEntity>

    /** Restores counted spans, ignoring the ones that are already stored. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertAll(entries: List<LocalLookupDedupeEntity>)

    @Query("DELETE FROM local_lookup_dedupe WHERE article_id = :articleId")
    abstract suspend fun deleteByArticle(articleId: String)

    @Query("DELETE FROM local_lookup_dedupe")
    abstract suspend fun clear()
}

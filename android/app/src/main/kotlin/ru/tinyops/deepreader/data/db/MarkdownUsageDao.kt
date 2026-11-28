package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** Daily Markdown extraction budget shared by every article fetch. */
@Dao
abstract class MarkdownUsageDao {
    @Query("SELECT * FROM markdown_usage WHERE day_utc = :dayUtc")
    abstract suspend fun get(dayUtc: String): MarkdownUsageEntity?

    @Query("SELECT * FROM markdown_usage WHERE day_utc = :dayUtc")
    abstract fun observe(dayUtc: String): Flow<MarkdownUsageEntity?>

    @Query("INSERT OR IGNORE INTO markdown_usage (day_utc, units_used) VALUES (:dayUtc, 0)")
    abstract suspend fun ensureDay(dayUtc: String)

    @Query("UPDATE markdown_usage SET units_used = units_used + 1 WHERE day_utc = :dayUtc AND units_used < :limit")
    abstract suspend fun tryIncrement(dayUtc: String, limit: Int): Int

    /** Returns the number of refunded units, which is 0 when the day is already at zero. */
    @Query("UPDATE markdown_usage SET units_used = units_used - 1 WHERE day_utc = :dayUtc AND units_used > 0")
    abstract suspend fun refund(dayUtc: String): Int

    /**
     * Takes one unit for [dayUtc] when [limit] still allows it.
     *
     * The row is created on demand and the conditional update makes concurrent
     * reservations impossible to overspend.
     */
    @Transaction
    open suspend fun reserve(dayUtc: String, limit: Int): Boolean {
        if (limit <= 0) return false
        ensureDay(dayUtc)
        return tryIncrement(dayUtc, limit) > 0
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(usage: MarkdownUsageEntity)

    @Query("DELETE FROM markdown_usage")
    abstract suspend fun clear()
}

package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Queue of saved words and phrases awaiting an on-device translation. */
@Dao
@Suppress("TooManyFunctions")
abstract class PendingTranslationDao {
    @Query("SELECT * FROM pending_translations ORDER BY created_at ASC, id ASC")
    abstract fun observeAll(): Flow<List<PendingTranslationEntity>>

    @Query("SELECT COUNT(*) FROM pending_translations")
    abstract fun observeCount(): Flow<Int>

    @Query("SELECT * FROM pending_translations ORDER BY created_at ASC, id ASC LIMIT :limit")
    abstract suspend fun nextBatch(limit: Int): List<PendingTranslationEntity>

    /** Keyset page used by the drain loop, so rejected rows cannot hide the tail. */
    @Query("SELECT * FROM pending_translations WHERE id > :afterId ORDER BY id ASC LIMIT :limit")
    abstract suspend fun nextBatchAfter(afterId: Long, limit: Int): List<PendingTranslationEntity>

    @Query("SELECT * FROM pending_translations WHERE entry_key = :entryKey")
    abstract suspend fun getByEntryKey(entryKey: String): PendingTranslationEntity?

    @Query("SELECT COUNT(*) FROM pending_translations")
    abstract suspend fun count(): Int

    /** Returns the generated id, or -1 when [entryKey] is already queued. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insert(entry: PendingTranslationEntity): Long

    @Query("UPDATE pending_translations SET attempts = attempts + 1 WHERE id = :id")
    abstract suspend fun incrementAttempts(id: Long)

    @Query("DELETE FROM pending_translations WHERE id = :id")
    abstract suspend fun deleteById(id: Long)

    @Query("DELETE FROM pending_translations WHERE entry_key = :entryKey")
    abstract suspend fun deleteByEntryKey(entryKey: String)

    @Query("DELETE FROM pending_translations")
    abstract suspend fun clear()
}

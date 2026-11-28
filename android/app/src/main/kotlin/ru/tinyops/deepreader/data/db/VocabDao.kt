package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Vocabulary aggregate cache. */
@Dao
abstract class VocabDao {
    @Query("SELECT * FROM vocab_entries ORDER BY last_seen DESC")
    abstract fun observeAll(): Flow<List<VocabEntryEntity>>

    @Query("SELECT * FROM vocab_entries")
    abstract suspend fun getAll(): List<VocabEntryEntity>

    @Query("SELECT * FROM vocab_entries WHERE entry_key = :entryKey")
    abstract suspend fun getByKey(entryKey: String): VocabEntryEntity?

    @Query("SELECT COUNT(*) FROM vocab_entries")
    abstract suspend fun count(): Int

    /** Idempotent, so an entry re-sent at the inclusive cursor boundary is a no-op. */
    @Upsert
    abstract suspend fun upsert(entry: VocabEntryEntity)

    /** Idempotent batch variant of [upsert]. */
    @Upsert
    abstract suspend fun upsertAll(entries: List<VocabEntryEntity>)

    /** Removes the entries carried by tombstones on the wire. */
    @Transaction
    open suspend fun deleteByKeys(entryKeys: List<String>) {
        for (chunk in entryKeys.chunked(SQLITE_BIND_CHUNK_SIZE)) {
            deleteByKeysBatch(chunk)
        }
    }

    @Query("DELETE FROM vocab_entries WHERE entry_key IN (:entryKeys)")
    abstract suspend fun deleteByKeysBatch(entryKeys: List<String>)

    private companion object {
        const val SQLITE_BIND_CHUNK_SIZE = 500
    }
}

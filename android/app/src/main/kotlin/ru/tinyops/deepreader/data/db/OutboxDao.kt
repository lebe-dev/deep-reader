package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Queued offline writes, drained in insertion order. */
@Dao
abstract class OutboxDao {
    @Query("SELECT * FROM outbox ORDER BY id ASC")
    abstract fun observeAll(): Flow<List<OutboxEntity>>

    @Query("SELECT COUNT(*) FROM outbox")
    abstract fun observeCount(): Flow<Int>

    @Query("SELECT * FROM outbox ORDER BY id ASC")
    abstract suspend fun getAll(): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE kind = :kind ORDER BY id ASC")
    abstract suspend fun getByKind(kind: OutboxKind): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE kind = :kind ORDER BY id ASC LIMIT :limit")
    abstract suspend fun getByKindLimited(kind: OutboxKind, limit: Int): List<OutboxEntity>

    @Query("SELECT COUNT(*) FROM outbox")
    abstract suspend fun count(): Int

    /** Returns the generated id, which keeps the drain ordering stable. */
    @Insert
    abstract suspend fun insert(entry: OutboxEntity): Long

    @Query("DELETE FROM outbox WHERE id = :id")
    abstract suspend fun deleteById(id: Long)

    @Query("DELETE FROM outbox WHERE id IN (:ids)")
    abstract suspend fun deleteByIds(ids: List<Long>)
}

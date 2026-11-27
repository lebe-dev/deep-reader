package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** The sync cursor and the last server snapshot. */
@Dao
abstract class SyncStateDao {
    @Query("SELECT * FROM sync_state WHERE id = 'singleton'")
    abstract fun observe(): Flow<SyncStateEntity?>

    @Query("SELECT * FROM sync_state WHERE id = 'singleton'")
    abstract suspend fun get(): SyncStateEntity?

    @Upsert
    abstract suspend fun upsert(state: SyncStateEntity)

    @Query("UPDATE sync_state SET cursor = :cursor WHERE id = 'singleton'")
    abstract suspend fun setCursor(cursor: String?)

    @Query("UPDATE sync_state SET last_synced_at = :syncedAt WHERE id = 'singleton'")
    abstract suspend fun setLastSyncedAt(syncedAt: String?)

    /** Drops the cursor so the next pull is a full snapshot. */
    @Query("UPDATE sync_state SET cursor = NULL WHERE id = 'singleton'")
    abstract suspend fun clearCursor()
}

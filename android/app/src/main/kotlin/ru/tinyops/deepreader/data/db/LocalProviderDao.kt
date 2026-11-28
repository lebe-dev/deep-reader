package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Model provider profiles available in standalone mode. */
@Suppress("TooManyFunctions")
@Dao
abstract class LocalProviderDao {
    @Query("SELECT * FROM local_providers ORDER BY created_at ASC")
    abstract fun observeAll(): Flow<List<LocalProviderEntity>>

    @Query("SELECT * FROM local_providers ORDER BY created_at ASC")
    abstract suspend fun list(): List<LocalProviderEntity>

    @Query("SELECT * FROM local_providers WHERE id = :id")
    abstract suspend fun getById(id: String): LocalProviderEntity?

    @Query("SELECT * FROM local_providers WHERE is_active = 1 LIMIT 1")
    abstract suspend fun getActive(): LocalProviderEntity?

    @Query("SELECT COUNT(*) FROM local_providers")
    abstract suspend fun count(): Int

    @Upsert
    abstract suspend fun upsert(provider: LocalProviderEntity)

    @Query("DELETE FROM local_providers WHERE id = :id")
    abstract suspend fun deleteById(id: String)

    @Query(
        "UPDATE local_providers SET is_active = 1 " +
            "WHERE id = (SELECT id FROM local_providers ORDER BY created_at DESC, id DESC LIMIT 1)"
    )
    abstract suspend fun promoteNewest()

    /**
     * Removes [id] and promotes the newest remaining provider when the deleted
     * one was active, so a usable provider always stays active while any
     * provider remains.
     */
    @Transaction
    open suspend fun deleteAndPromote(id: String) {
        val wasActive = getById(id)?.isActive ?: return
        deleteById(id)
        if (wasActive) promoteNewest()
    }

    @Query("UPDATE local_providers SET is_active = 0 WHERE is_active = 1")
    abstract suspend fun deactivateAll()

    @Query("UPDATE local_providers SET is_active = 1 WHERE id = :id")
    abstract suspend fun activate(id: String)

    /** Makes [id] the only active provider, so pipeline runs have one target. */
    @Transaction
    open suspend fun setActive(id: String) {
        deactivateAll()
        activate(id)
    }

    @Query("DELETE FROM local_providers")
    abstract suspend fun clear()
}

package ru.tinyops.deepreader.data.sync

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import ru.tinyops.deepreader.data.db.OutboxDao
import ru.tinyops.deepreader.di.ApplicationScope

/**
 * Combines connectivity, the running sync, and the outbox size into one state
 * the UI can collect.
 */
@Singleton
class SyncStatusMonitor @Inject constructor(
    networkMonitor: NetworkMonitor,
    syncEngine: SyncEngine,
    outboxDao: OutboxDao,
    @param:ApplicationScope scope: CoroutineScope
) {
    val status: StateFlow<SyncStatus> =
        combine(
            networkMonitor.isOnline,
            syncEngine.isSyncing,
            outboxDao.observeCount()
        ) { online, syncing, pending ->
            when {
                !online -> SyncStatus.Offline
                syncing -> SyncStatus.Syncing
                pending > 0 -> SyncStatus.Pending(pending)
                else -> SyncStatus.Synced
            }
        }.stateIn(scope, SharingStarted.Eagerly, SyncStatus.Offline)
}

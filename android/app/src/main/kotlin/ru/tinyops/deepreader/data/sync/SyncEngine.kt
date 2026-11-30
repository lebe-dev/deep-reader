package ru.tinyops.deepreader.data.sync

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.images.ArticleImagePrefetcher
import ru.tinyops.deepreader.data.log.AppLog
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.work.SyncWorkScheduler

/**
 * The single entry point for server synchronisation.
 *
 * Every run is serialised through a mutex so a foreground pull never commits a
 * stale snapshot over a newer one. A run drains the outbox first and pulls the
 * server delta second, which keeps the optimistic local writes confirmed by
 * the pull that follows them.
 */
@Singleton
class SyncEngine @Inject constructor(
    api: DeepReaderApi,
    private val database: DeepReaderDatabase,
    private val authStore: EncryptedAuthStore,
    private val imagePrefetcher: ArticleImagePrefetcher,
    errorReporter: SyncErrorReporter,
    private val syncWorkScheduler: SyncWorkScheduler
) {
    private val flusher = OutboxFlusher(api, database, authStore, errorReporter)
    private val puller = PullRunner(api, database, authStore, imagePrefetcher, errorReporter)
    private val mutex = Mutex()
    private val active = MutableStateFlow(false)

    /** True while a run holds the mutex. */
    val isSyncing: StateFlow<Boolean> = active.asStateFlow()

    /** Drains queued writes and applies the server delta. */
    suspend fun sync(): SyncResult = mutex.withLock {
        val state = authStore.snapshot()
        if (state.serverUrl.isNullOrBlank() || !state.isAuthenticated) {
            AppLog.warn(TAG, "Sync skipped: the session is not signed in")
            return SyncResult.UNAUTHORIZED
        }
        active.value = true
        AppLog.debug(TAG, "Sync started")
        try {
            val stop = flusher.flush()
            val result = if (stop != FlushStop.DRAINED) stop.toSyncResult() else puller.pull()
            if (result == SyncResult.UNAUTHORIZED) {
                syncWorkScheduler.cancelPeriodicSync()
            } else if (result == SyncResult.SYNCED && database.outboxDao().count() > 0) {
                // Re-drain writes queued during pull so coalesced WorkManager runs never miss them.
                syncWorkScheduler.scheduleOutboxDrain()
            }
            AppLog.info(TAG, "Sync finished: $result")
            result
        } finally {
            active.value = false
        }
    }

    /** Runs [block] while holding the sync mutex so destructive maintenance never races a sync. */
    suspend fun runExclusive(block: suspend () -> Unit) = mutex.withLock { block() }

    /** Drains only the outbox. */
    internal suspend fun flushOutbox(): FlushStop = mutex.withLock { flusher.flush() }

    /** Applies only the server delta. */
    internal suspend fun pull(): SyncResult = mutex.withLock { puller.pull() }

    /**
     * True while a reenrich request for [articleId] is still queued.
     *
     * The reader poll must not treat `enriched` as final until this is false,
     * because the server has not applied the re-enrichment yet.
     */
    suspend fun isReEnrichPending(articleId: String): Boolean =
        database.outboxDao().getByKind(OutboxKind.REENRICH).any { entry ->
            val payload = runCatching { OutboxPayloads.decode(entry.payloadJson) }.getOrNull()
            (payload as? OutboxPayload.ReEnrich)?.id == articleId
        }

    private companion object {
        const val TAG = "Sync"
    }
}

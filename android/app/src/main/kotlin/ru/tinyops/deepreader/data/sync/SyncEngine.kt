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
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore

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
    authStore: EncryptedAuthStore,
    errorReporter: SyncErrorReporter
) {
    private val flusher = OutboxFlusher(api, database, authStore, errorReporter)
    private val puller = PullRunner(api, database, authStore, errorReporter)
    private val mutex = Mutex()
    private val active = MutableStateFlow(false)

    /** True while a run holds the mutex. */
    val isSyncing: StateFlow<Boolean> = active.asStateFlow()

    /** Drains queued writes and applies the server delta. */
    suspend fun sync(): SyncResult = mutex.withLock {
        active.value = true
        try {
            val stop = flusher.flush()
            if (stop != FlushStop.DRAINED) stop.toSyncResult() else puller.pull()
        } finally {
            active.value = false
        }
    }

    /** Drains only the outbox. */
    internal suspend fun flushOutbox(): FlushStop = flusher.flush()

    /** Applies only the server delta. */
    internal suspend fun pull(): SyncResult = puller.pull()

    /**
     * True while a reenrich request for [articleId] is still queued.
     *
     * The reader poll must not treat `enriched` as final until this is false,
     * because the server has not applied the re-enrichment yet.
     */
    suspend fun isReEnrichPending(articleId: String): Boolean =
        database.outboxDao().getByKind(OutboxKind.REENRICH).any { entry ->
            val payload = OutboxPayloads.decode(entry.payloadJson)
            (payload as? OutboxPayload.ReEnrich)?.id == articleId
        }
}

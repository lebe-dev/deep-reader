package ru.tinyops.deepreader.data.sync

import ru.tinyops.deepreader.core.model.LookupBatchRequest
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.safeApiCall
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore

/**
 * Drains the outbox in wire order.
 *
 * Lookup events are batched ahead of the rest because they are an append-only,
 * order-independent stream that a reading session fills by the dozen. The
 * remaining entries go out one by one in insertion order.
 */
internal class OutboxFlusher(
    private val api: DeepReaderApi,
    private val database: DeepReaderDatabase,
    private val authStore: EncryptedAuthStore,
    errorReporter: SyncErrorReporter
) {
    private val dispatcher = OutboxDispatcher(api, database, errorReporter)
    private val telemetry = SyncTelemetry(errorReporter)

    suspend fun flush(): FlushStop {
        val entries = database.outboxDao().getAll()
        val lookups = entries.filter { it.kind == OutboxKind.LOOKUP }
        if (lookups.isNotEmpty()) {
            val stop = flushLookups(lookups)
            if (stop != FlushStop.DRAINED) return stop
        }
        for (entry in entries.filterNot { it.kind == OutboxKind.LOOKUP }) {
            val stop = sendOrDrop(entry)
            if (stop != null) return stop
        }
        return FlushStop.DRAINED
    }

    private suspend fun flushLookups(entries: List<OutboxEntity>): FlushStop {
        for (batch in entries.chunked(LOOKUP_BATCH_SIZE)) {
            val stop = sendLookupBatch(batch)
            if (stop != null) return stop
        }
        return FlushStop.DRAINED
    }

    private suspend fun sendLookupBatch(batch: List<OutboxEntity>): FlushStop? = try {
        val events = batch.map { it.decodePayload<OutboxPayload.Lookup>().event }
        safeApiCall { api.saveLookups(LookupBatchRequest(events = events)) }
        database.outboxDao().deleteByIds(batch.map { it.id })
        null
    } catch (error: ApiError) {
        onLookupFailure(batch, error)
    } catch (error: IllegalArgumentException) {
        telemetry.reportLookups(EVENT_LOOKUPS_DROPPED, batch.size, error)
        database.outboxDao().deleteByIds(batch.map { it.id })
        null
    }

    private suspend fun onLookupFailure(batch: List<OutboxEntity>, error: ApiError): FlushStop? = when (error) {
        is ApiError.OfflineError -> FlushStop.OFFLINE
        is ApiError.UnauthorizedError -> {
            authStore.clearSession()
            FlushStop.UNAUTHORIZED
        }
        is ApiError.RateLimitedError -> FlushStop.RATE_LIMITED
        is ApiError.ClientError -> {
            // Losing lookups is cheap; wedging progress and article writes is not.
            telemetry.reportLookups(EVENT_LOOKUPS_DROPPED, batch.size, error)
            database.outboxDao().deleteByIds(batch.map { it.id })
            null
        }
        is ApiError.ServerError -> {
            telemetry.reportLookups(EVENT_LOOKUPS_RETAINED, batch.size, error)
            FlushStop.SERVER_ERROR
        }
    }

    private suspend fun sendOrDrop(entry: OutboxEntity): FlushStop? = try {
        dispatcher.dispatch(entry)
        database.outboxDao().deleteById(entry.id)
        null
    } catch (error: ApiError) {
        onEntryFailure(entry, error)
    } catch (error: IllegalArgumentException) {
        // A payload this build cannot decode will never become sendable.
        telemetry.reportEntry(EVENT_OUTBOX_DROPPED, entry, error)
        database.outboxDao().deleteById(entry.id)
        null
    }

    private suspend fun onEntryFailure(entry: OutboxEntity, error: ApiError): FlushStop? = when (error) {
        is ApiError.OfflineError -> FlushStop.OFFLINE
        is ApiError.UnauthorizedError -> {
            authStore.clearSession()
            FlushStop.UNAUTHORIZED
        }
        is ApiError.RateLimitedError -> FlushStop.RATE_LIMITED
        is ApiError.ClientError -> {
            telemetry.reportEntry(EVENT_OUTBOX_DROPPED, entry, error)
            database.outboxDao().deleteById(entry.id)
            null
        }
        is ApiError.ServerError -> {
            telemetry.reportEntry(EVENT_OUTBOX_RETAINED, entry, error)
            FlushStop.SERVER_ERROR
        }
    }

    private companion object {
        /** Matches the server maximum per request. */
        const val LOOKUP_BATCH_SIZE = 200
        const val EVENT_LOOKUPS_DROPPED = "lookups_dropped"
        const val EVENT_LOOKUPS_RETAINED = "lookups_retained"
        const val EVENT_OUTBOX_DROPPED = "outbox_dropped"
        const val EVENT_OUTBOX_RETAINED = "outbox_retained"
    }
}

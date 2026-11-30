package ru.tinyops.deepreader.data.sync

import ru.tinyops.deepreader.core.model.LookupBatchRequest
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.safeApiCall
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.log.AppLog
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore

/**
 * Drains the outbox in wire order.
 *
 * Within each segment bounded by a vocabulary deletion barrier, lookup events
 * are batched ahead of other writes while preserving causal order across
 * deletions. The drain loops for bounded passes so writes queued mid-drain
 * flush before the following pull.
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
        repeat(MAX_DRAIN_PASSES) {
            val entries = database.outboxDao().getAll()
            if (entries.isEmpty()) return FlushStop.DRAINED
            val stop = flushSnapshot(entries)
            if (stop != FlushStop.DRAINED) return stop
        }
        return FlushStop.DRAINED
    }

    private suspend fun flushSnapshot(entries: List<OutboxEntity>): FlushStop {
        val segment = mutableListOf<OutboxEntity>()
        for (entry in entries) {
            if (entry.kind == OutboxKind.VOCAB_DELETE) {
                val segmentStop = flushSegment(segment)
                if (segmentStop != FlushStop.DRAINED) return segmentStop
                segment.clear()
                val deleteStop = sendOrDrop(entry)
                if (deleteStop != null) return deleteStop
            } else {
                segment += entry
            }
        }
        return flushSegment(segment)
    }

    private suspend fun flushSegment(entries: List<OutboxEntity>): FlushStop {
        if (entries.isEmpty()) return FlushStop.DRAINED
        val lookups = entries.filter { it.kind == OutboxKind.LOOKUP }
        if (lookups.isNotEmpty()) {
            for (batch in lookups.chunked(LOOKUP_BATCH_SIZE)) {
                val stop = sendLookupBatch(batch)
                if (stop != null) return stop
            }
        }
        for (entry in entries.filterNot { it.kind == OutboxKind.LOOKUP }) {
            val stop = sendOrDrop(entry)
            if (stop != null) return stop
        }
        return FlushStop.DRAINED
    }

    private suspend fun sendLookupBatch(batch: List<OutboxEntity>): FlushStop? {
        val decoded = decodeLookupBatch(batch)
        if (decoded.isEmpty()) return null
        return sendDecodedLookups(decoded)
    }

    private suspend fun decodeLookupBatch(batch: List<OutboxEntity>): List<Pair<OutboxEntity, LookupEvent>> {
        val decoded = ArrayList<Pair<OutboxEntity, LookupEvent>>(batch.size)
        for (entry in batch) {
            try {
                decoded += entry to entry.decodePayload<OutboxPayload.Lookup>().event
            } catch (error: CorruptOutboxPayloadException) {
                telemetry.reportEntry(EVENT_OUTBOX_DROPPED, entry, error)
                database.outboxDao().deleteById(entry.id)
            }
        }
        return decoded
    }

    private suspend fun sendDecodedLookups(decoded: List<Pair<OutboxEntity, LookupEvent>>): FlushStop? = try {
        safeApiCall { api.saveLookups(LookupBatchRequest(events = decoded.map { it.second })) }
        database.outboxDao().deleteByIds(decoded.map { it.first.id })
        null
    } catch (error: ApiError) {
        onLookupFailure(decoded, error)
    }

    private suspend fun onLookupFailure(decoded: List<Pair<OutboxEntity, LookupEvent>>, error: ApiError): FlushStop? =
        when (error) {
            is ApiError.OfflineError -> FlushStop.OFFLINE
            is ApiError.UnauthorizedError -> {
                AppLog.warn(TAG, "Vocabulary sync unauthorized")
                authStore.clearSession()
                FlushStop.UNAUTHORIZED
            }
            is ApiError.RateLimitedError -> {
                AppLog.warn(TAG, "Vocabulary sync rate limited")
                FlushStop.RATE_LIMITED
            }
            is ApiError.ClientError -> {
                if (decoded.size > 1) {
                    retryLookupsIndividually(decoded)
                } else {
                    // Losing one invalid lookup is cheap; wedging progress and article writes is not.
                    AppLog.warn(TAG, "Dropping ${decoded.size} rejected vocabulary event(s)")
                    telemetry.reportLookups(EVENT_LOOKUPS_DROPPED, decoded.size, error)
                    database.outboxDao().deleteByIds(decoded.map { it.first.id })
                    null
                }
            }
            is ApiError.ServerError -> {
                AppLog.warn(TAG, "Server rejected ${decoded.size} vocabulary event(s); keeping them", error)
                telemetry.reportLookups(EVENT_LOOKUPS_RETAINED, decoded.size, error)
                FlushStop.SERVER_ERROR
            }
        }

    private suspend fun retryLookupsIndividually(decoded: List<Pair<OutboxEntity, LookupEvent>>): FlushStop? {
        for (item in decoded) {
            val stop = sendDecodedLookups(listOf(item))
            if (stop != null) return stop
        }
        return null
    }

    private suspend fun sendOrDrop(entry: OutboxEntity): FlushStop? = try {
        dispatcher.dispatch(entry)
        database.outboxDao().deleteById(entry.id)
        null
    } catch (error: ApiError) {
        onEntryFailure(entry, error)
    } catch (error: CorruptOutboxPayloadException) {
        // A payload this build cannot decode will never become sendable.
        telemetry.reportEntry(EVENT_OUTBOX_DROPPED, entry, error)
        database.outboxDao().deleteById(entry.id)
        null
    }

    private suspend fun onEntryFailure(entry: OutboxEntity, error: ApiError): FlushStop? = when (error) {
        is ApiError.OfflineError -> FlushStop.OFFLINE
        is ApiError.UnauthorizedError -> {
            AppLog.warn(TAG, "Outbox sync unauthorized")
            authStore.clearSession()
            FlushStop.UNAUTHORIZED
        }
        is ApiError.RateLimitedError -> {
            AppLog.warn(TAG, "Outbox sync rate limited")
            FlushStop.RATE_LIMITED
        }
        is ApiError.ClientError -> {
            AppLog.warn(TAG, "Dropping rejected ${entry.kind} write")
            telemetry.reportEntry(EVENT_OUTBOX_DROPPED, entry, error)
            database.outboxDao().deleteById(entry.id)
            null
        }
        is ApiError.ServerError -> {
            AppLog.warn(TAG, "Server rejected ${entry.kind} write; keeping it", error)
            telemetry.reportEntry(EVENT_OUTBOX_RETAINED, entry, error)
            FlushStop.SERVER_ERROR
        }
    }

    private companion object {
        const val TAG = "Outbox"

        /** Matches the server maximum per request. */
        const val LOOKUP_BATCH_SIZE = 200
        const val MAX_DRAIN_PASSES = 5
        const val EVENT_LOOKUPS_DROPPED = "lookups_dropped"
        const val EVENT_LOOKUPS_RETAINED = "lookups_retained"
        const val EVENT_OUTBOX_DROPPED = "outbox_dropped"
        const val EVENT_OUTBOX_RETAINED = "outbox_retained"
    }
}

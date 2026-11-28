package ru.tinyops.deepreader.data.repo

import javax.inject.Inject
import javax.inject.Singleton
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.nowIsoTimestamp
import ru.tinyops.deepreader.data.work.SyncWorkScheduler

/**
 * Appends one entry to the outbox and asks for a drain.
 *
 * Every repository mutation goes through here, so the queue keeps its insertion
 * order and background delivery is requested the same way everywhere.
 */
@Singleton
class OutboxWriter @Inject constructor(
    private val database: DeepReaderDatabase,
    private val scheduler: SyncWorkScheduler
) {
    suspend fun enqueue(kind: OutboxKind, payload: OutboxPayload) {
        insertOnly(kind, payload)
        scheduleDrain()
    }

    /** Appends an outbox entry without scheduling; pair with [scheduleDrain] after committing a transaction. */
    suspend fun insertOnly(kind: OutboxKind, payload: OutboxPayload) {
        database.outboxDao().insert(
            OutboxEntity(
                kind = kind,
                payloadJson = OutboxPayloads.encode(payload),
                createdAt = nowIsoTimestamp()
            )
        )
    }

    fun scheduleDrain() {
        scheduler.scheduleOutboxDrain()
    }
}

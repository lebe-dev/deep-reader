package ru.tinyops.deepreader.data.repo

import androidx.room.withTransaction
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.TranslateRequest
import ru.tinyops.deepreader.core.model.TranslateResponse
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.vocab.mergeLookupEntry
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.safeApiCall
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.toEntity
import ru.tinyops.deepreader.data.db.toModel

/** The local vocabulary aggregate plus the writes that change it. */
@Singleton
class VocabRepository @Inject constructor(
    private val database: DeepReaderDatabase,
    private val api: DeepReaderApi,
    private val outboxWriter: OutboxWriter
) {
    val entries: Flow<List<VocabEntry>> =
        database.vocabDao().observeAll().map { rows -> rows.map { it.toModel() } }

    fun observeEntry(entryKey: String): Flow<VocabEntry?> =
        entries.map { rows -> rows.firstOrNull { it.entryKey == entryKey } }

    suspend fun entry(entryKey: String): VocabEntry? = database.vocabDao().getByKey(entryKey)?.toModel()

    /**
     * Records a lookup the reader observed while the user was reading.
     *
     * The entry is merged locally in the same transaction as the outbox row, so
     * a tap offline immediately shows up in My Words and lights up the other
     * occurrences of the same lemma. The stored count stays as it is; the
     * pending outbox row supplies the extra occurrence until the drain returns
     * the authoritative count.
     */
    suspend fun recordLookup(event: LookupEvent) {
        database.withTransaction {
            val existing = database.vocabDao().getByKey(event.entryKey)?.toModel()
            database.vocabDao().upsert(mergeLookupEntry(existing, event).toEntity())
            outboxWriter.insertOnly(OutboxKind.LOOKUP, OutboxPayload.Lookup(event))
        }
        outboxWriter.scheduleDrain()
    }

    /**
     * Queues a term the user saved by hand and writes it locally at once.
     *
     * A term without a translation goes out as `manual_lookup`, which the drain
     * translates first, so the word is saved even when the device is offline.
     */
    suspend fun saveManualTerm(event: LookupEvent) {
        val kind = if (event.translation.isEmpty()) OutboxKind.MANUAL_LOOKUP else OutboxKind.LOOKUP
        database.withTransaction {
            val existing = database.vocabDao().getByKey(event.entryKey)?.toModel()
            database.vocabDao().upsert(mergeLookupEntry(existing, event).toEntity())
            outboxWriter.insertOnly(kind, OutboxPayload.Lookup(event))
        }
        outboxWriter.scheduleDrain()
    }

    /** Removes an entry locally and queues the server deletion. */
    suspend fun delete(entryKey: String) {
        database.withTransaction {
            database.vocabDao().deleteByKeys(listOf(entryKey))
            outboxWriter.insertOnly(OutboxKind.VOCAB_DELETE, OutboxPayload.VocabDelete(entryKey = entryKey))
        }
        outboxWriter.scheduleDrain()
    }

    /** Translates a term the reader has no annotation for. */
    suspend fun translate(request: TranslateRequest): TranslateResponse = safeApiCall { api.translate(request) }
}

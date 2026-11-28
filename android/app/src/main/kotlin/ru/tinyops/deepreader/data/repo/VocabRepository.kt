package ru.tinyops.deepreader.data.repo

import androidx.room.withTransaction
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.TranslateRequest
import ru.tinyops.deepreader.core.model.TranslateResponse
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.vocab.mergeLookupEntry
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.safeApiCall
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.LocalLookupDedupeEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.PendingTranslationEntity
import ru.tinyops.deepreader.data.db.toEntity
import ru.tinyops.deepreader.data.db.toModel
import ru.tinyops.deepreader.data.local.ChatCompletionsClient
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.isLocalMode
import ru.tinyops.deepreader.data.work.LocalPipelineScheduler

/** The local vocabulary aggregate plus the writes that change it. */
@Singleton
class VocabRepository @Inject constructor(
    private val database: DeepReaderDatabase,
    private val api: DeepReaderApi,
    private val outboxWriter: OutboxWriter,
    private val authStore: EncryptedAuthStore,
    private val settingsRepository: SettingsRepository,
    private val chat: ChatCompletionsClient,
    private val localPipelineScheduler: LocalPipelineScheduler
) {
    val entries: Flow<List<VocabEntry>> =
        database.vocabDao().observeAll().map { rows -> rows.map { it.toModel() } }

    fun observeEntry(entryKey: String): Flow<VocabEntry?> =
        entries.map { rows -> rows.firstOrNull { it.entryKey == entryKey } }

    suspend fun entry(entryKey: String): VocabEntry? = database.vocabDao().getByKey(entryKey)?.toModel()

    /**
     * Records a lookup the reader observed while the user was reading.
     *
     * In server mode the entry is merged locally in the same transaction as the
     * outbox row, so a tap offline immediately shows up in My Words and lights up
     * the other occurrences of the same lemma. The stored count stays as it is;
     * the pending outbox row supplies the extra occurrence until the drain
     * returns the authoritative count. In local mode the count lands in Room
     * directly and no outbox row is written.
     */
    suspend fun recordLookup(event: LookupEvent) {
        if (authStore.isLocalMode()) {
            recordLocalLookup(event)
            return
        }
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
        if (authStore.isLocalMode()) {
            recordLocalLookup(event)
            return
        }
        val kind = if (event.translation.isEmpty()) OutboxKind.MANUAL_LOOKUP else OutboxKind.LOOKUP
        database.withTransaction {
            val existing = database.vocabDao().getByKey(event.entryKey)?.toModel()
            database.vocabDao().upsert(mergeLookupEntry(existing, event).toEntity())
            outboxWriter.insertOnly(kind, OutboxPayload.Lookup(event))
        }
        outboxWriter.scheduleDrain()
    }

    /**
     * Counts and stores a lookup in the local aggregate.
     *
     * The dedupe row makes a repeated capture of the same span idempotent across
     * sessions, so the stored count follows the server's unique lookup rule
     * without an outbox. A term without a translation joins the local
     * translation queue.
     */
    private suspend fun recordLocalLookup(event: LookupEvent) {
        val needsTranslation = event.translation.isEmpty()
        val claimed = database.withTransaction {
            val inserted = database.localLookupDedupeDao().insert(dedupeRow(event)) != DUPLICATE_ROW_ID
            if (!inserted) return@withTransaction false

            val existing = database.vocabDao().getByKey(event.entryKey)?.toModel()
            database.vocabDao().upsert(mergeLookupEntry(existing, event, incrementCount = true).toEntity())
            if (needsTranslation) {
                database.pendingTranslationDao().insert(pendingTranslation(event))
            }
            true
        }
        if (claimed && needsTranslation) localPipelineScheduler.scheduleTranslation()
    }

    /** Removes an entry locally and, in server mode, queues the server deletion. */
    suspend fun delete(entryKey: String) {
        if (authStore.isLocalMode()) {
            deleteLocal(entryKey)
            return
        }
        database.withTransaction {
            database.vocabDao().deleteByKeys(listOf(entryKey))
            outboxWriter.insertOnly(OutboxKind.VOCAB_DELETE, OutboxPayload.VocabDelete(entryKey = entryKey))
        }
        outboxWriter.scheduleDrain()
    }

    private suspend fun deleteLocal(entryKey: String) {
        database.withTransaction {
            database.vocabDao().deleteByKeys(listOf(entryKey))
            database.pendingTranslationDao().deleteByEntryKey(entryKey)
        }
    }

    /** Translates a term the reader has no annotation for. */
    suspend fun translate(request: TranslateRequest): TranslateResponse {
        if (authStore.isLocalMode()) {
            val settings = settingsRepository.current() ?: SettingsDefaults.defaultSettings()
            return chat.translate(request, settings).value
        }
        return safeApiCall { api.translate(request) }
    }

    private fun dedupeRow(event: LookupEvent): LocalLookupDedupeEntity = LocalLookupDedupeEntity(
        articleId = event.articleId,
        kind = event.kind,
        spanStart = event.spanStart
    )

    private fun pendingTranslation(event: LookupEvent): PendingTranslationEntity = PendingTranslationEntity(
        entryKey = event.entryKey,
        kind = event.kind,
        surface = event.surface,
        lemma = event.lemma,
        context = event.context,
        createdAt = event.occurredAt
    )

    private companion object {
        const val DUPLICATE_ROW_ID = -1L
    }
}

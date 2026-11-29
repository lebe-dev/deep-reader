package ru.tinyops.deepreader.data.sync

import androidx.room.withTransaction
import ru.tinyops.deepreader.core.model.AddArticleRequest
import ru.tinyops.deepreader.core.model.AddTextRequest
import ru.tinyops.deepreader.core.model.LookupBatchRequest
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.PinRequest
import ru.tinyops.deepreader.core.model.PutChatRequest
import ru.tinyops.deepreader.core.model.ReEnrichRequest
import ru.tinyops.deepreader.core.model.TranslateRequest
import ru.tinyops.deepreader.core.model.VocabDeleteRequest
import ru.tinyops.deepreader.core.serialization.TimestampUtils
import ru.tinyops.deepreader.core.vocab.applyTranslationToEntry
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.ProgressUpdate
import ru.tinyops.deepreader.data.api.ThreadCollapseUpdate
import ru.tinyops.deepreader.data.api.safeApiCall
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.db.toEntity
import ru.tinyops.deepreader.data.db.toModel

/** Sends one queued mutation to the server. */
internal class OutboxDispatcher(
    private val api: DeepReaderApi,
    private val database: DeepReaderDatabase,
    errorReporter: SyncErrorReporter
) {
    private val telemetry = SyncTelemetry(errorReporter)

    @Suppress("CyclomaticComplexMethod")
    suspend fun dispatch(entry: OutboxEntity) {
        when (entry.kind) {
            OutboxKind.LOOKUP -> Unit
            OutboxKind.PROGRESS -> sendProgress(entry.decodePayload())
            OutboxKind.COLLAPSE -> sendCollapse(entry.decodePayload())
            OutboxKind.CHAT -> sendChat(entry.decodePayload())
            OutboxKind.SETTINGS -> sendSettings(entry.decodePayload())
            OutboxKind.ADD_ARTICLE -> {
                val payload = entry.decodePayload<OutboxPayload.AddArticle>()
                safeApiCall { api.addArticle(AddArticleRequest(url = payload.url)) }
            }
            OutboxKind.ADD_TEXT -> {
                val payload = entry.decodePayload<OutboxPayload.AddText>()
                safeApiCall {
                    api.addArticleText(
                        AddTextRequest(
                            text = payload.text,
                            title = payload.title,
                            url = payload.url,
                            author = payload.author,
                            sourceType = payload.sourceType
                        )
                    )
                }
            }
            OutboxKind.DELETE_ARTICLE ->
                safeApiCall { api.deleteArticle(entry.decodePayload<OutboxPayload.DeleteArticle>().id) }
            OutboxKind.RETRY -> safeApiCall { api.retryArticle(entry.decodePayload<OutboxPayload.Retry>().id) }
            OutboxKind.REENRICH -> {
                val payload = entry.decodePayload<OutboxPayload.ReEnrich>()
                safeApiCall { api.reEnrichArticle(payload.id, ReEnrichRequest(mode = payload.mode)) }
            }
            OutboxKind.PIN -> {
                val payload = entry.decodePayload<OutboxPayload.Pin>()
                safeApiCall { api.setPinned(payload.id, PinRequest(pinned = payload.pinned)) }
            }
            OutboxKind.MANUAL_LOOKUP -> sendManualLookup(entry.decodePayload())
            OutboxKind.VOCAB_DELETE -> {
                val payload = entry.decodePayload<OutboxPayload.VocabDelete>()
                safeApiCall { api.deleteVocabEntry(VocabDeleteRequest(entryKey = payload.entryKey)) }
            }
            OutboxKind.UNKNOWN -> throw CorruptOutboxPayloadException(
                IllegalArgumentException("Unknown outbox kind")
            )
        }
    }

    private suspend fun sendProgress(payload: OutboxPayload.ProgressState) {
        val local = database.progressDao().getById(payload.articleId)
        // LWW: a newer local row already carries this write and more.
        if (local != null && TimestampUtils.isNewer(local.updatedAt, payload.updatedAt)) return
        val update = ProgressUpdate(
            position = payload.position,
            isRead = payload.isRead,
            updatedAt = payload.updatedAt
        )
        safeApiCall { api.putProgress(payload.articleId, update) }
    }

    private suspend fun sendCollapse(payload: OutboxPayload.CollapseState) {
        val local = database.threadCollapseDao().getById(payload.articleId)
        if (local != null && TimestampUtils.isNewer(local.updatedAt, payload.updatedAt)) return
        val update = ThreadCollapseUpdate(collapsed = payload.collapsed, updatedAt = payload.updatedAt)
        safeApiCall { api.putCollapse(payload.articleId, update) }
    }

    private suspend fun sendChat(payload: OutboxPayload.ChatState) {
        val local = database.articleChatDao().getById(payload.articleId)
        if (local != null && TimestampUtils.isNewer(local.updatedAt, payload.updatedAt)) return
        val update = PutChatRequest(messages = payload.messages, updatedAt = payload.updatedAt)
        safeApiCall { api.putChat(payload.articleId, update) }
    }

    private suspend fun sendSettings(payload: OutboxPayload.Settings) {
        val updated = safeApiCall { api.patchSettings(payload.patch) }
        database.withTransaction {
            val current = database.syncStateDao().get() ?: SyncStateEntity()
            database.syncStateDao().upsert(current.copy(settings = updated))
        }
    }

    private suspend fun sendManualLookup(payload: OutboxPayload.Lookup) {
        val event = resolveManualTranslation(payload.event)
        safeApiCall { api.saveLookups(LookupBatchRequest(events = listOf(event))) }
        if (event.translation.isNotEmpty()) {
            applyTranslationLocally(event)
        }
    }

    /**
     * Fills in the translation of a manually saved term.
     *
     * Offline, 401, 429, and 5xx rethrow so the queued save survives. Any other
     * 4xx means the term itself is unacceptable, so the save proceeds without a
     * translation instead of looping forever.
     */
    private suspend fun resolveManualTranslation(event: LookupEvent): LookupEvent {
        if (event.translation.isNotEmpty()) return event
        val request = TranslateRequest(
            kind = event.kind,
            text = event.surface,
            lemma = event.lemma,
            context = event.context
        )
        return try {
            val result = safeApiCall { api.translate(request) }
            event.copy(
                translation = result.translation,
                cefrLevel = result.cefrLevel ?: event.cefrLevel,
                phraseType = result.phraseType ?: event.phraseType
            )
        } catch (error: ApiError.ClientError) {
            telemetry.reportTranslation(event, error)
            event
        }
    }

    /** Writes the late translation onto the local aggregate the reader reads. */
    private suspend fun applyTranslationLocally(event: LookupEvent) {
        val existing = database.vocabDao().getByKey(event.entryKey)?.toModel() ?: return
        database.vocabDao().upsert(applyTranslationToEntry(existing, event).toEntity())
    }
}

/** Marks a local outbox payload that cannot be decoded and must be dropped. */
internal class CorruptOutboxPayloadException(cause: Throwable) : Exception(cause.message, cause)

/** Decodes the kind-specific body of [this] entry. */
internal inline fun <reified T : OutboxPayload> OutboxEntity.decodePayload(): T {
    val payload = try {
        OutboxPayloads.decode(payloadJson)
    } catch (error: IllegalArgumentException) {
        throw CorruptOutboxPayloadException(error)
    }
    if (payload !is T) {
        throw CorruptOutboxPayloadException(
            IllegalArgumentException("Outbox entry ${kind.wireName} carries ${payload::class.simpleName}")
        )
    }
    return payload
}

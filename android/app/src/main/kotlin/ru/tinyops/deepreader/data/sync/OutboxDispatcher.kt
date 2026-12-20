package ru.tinyops.deepreader.data.sync

import androidx.room.withTransaction
import ru.tinyops.deepreader.core.model.AddArticleRequest
import ru.tinyops.deepreader.core.model.AddTextRequest
import ru.tinyops.deepreader.core.model.ArticleStatus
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
import ru.tinyops.deepreader.data.api.toApiError
import ru.tinyops.deepreader.data.db.ArticleMetaEntity
import ru.tinyops.deepreader.data.db.ArticlePayloadEntity
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.LocalPipelineMode
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.db.toEntity
import ru.tinyops.deepreader.data.db.toModel
import ru.tinyops.deepreader.data.local.importRequest
import ru.tinyops.deepreader.data.nowIsoTimestamp

/** Sends one queued mutation to the server. */
@Suppress("TooManyFunctions")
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
            OutboxKind.IMPORT_ARTICLE ->
                sendImport(entry.decodePayload<OutboxPayload.ImportArticle>())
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

    /**
     * Uploads an article this device fetched or enriched.
     *
     * The body is rebuilt from Room so the outbox stays small. A server without
     * the import endpoint, or one that rejects an oversized body, falls back to
     * the regular ingestion path and the local row is replaced by the server's
     * own copy on the next pull.
     */
    @Suppress("ThrowsCount", "CyclomaticComplexMethod")
    private suspend fun sendImport(payload: OutboxPayload.ImportArticle) {
        val meta = database.articleMetaDao().getById(payload.articleId) ?: return
        if (!LocalPipelineMode.isSet(meta.localPipeline)) return
        val articlePayload = database.articlePayloadDao().getById(payload.articleId) ?: run {
            markImportFailure(payload)
            return
        }
        val request = importRequest(
            meta = meta,
            payload = articlePayload,
            id = meta.id,
            includeEnrichment = payload.enriched
        ) ?: run {
            markImportFailure(payload)
            return
        }
        val response = try {
            api.importArticle(request)
        } catch (error: java.io.IOException) {
            throw ApiError.OfflineError(error)
        }
        if (!response.isSuccessful) {
            when (val error = response.toApiError()) {
                is ApiError.ClientError -> {
                    if (error.status in FALLBACK_IMPORT_STATUSES) {
                        fallbackToServerIngest(meta, articlePayload, payload.enriched)
                    } else {
                        markImportFailure(payload, error.body)
                    }
                }
                else -> throw error
            }
            return
        }
        val stored = try {
            response.body()
        } catch (error: IllegalArgumentException) {
            throw ApiError.ServerError(response.code(), "unreadable import response", error)
        } ?: throw ApiError.ServerError(response.code(), "empty import response")
        if (stored.id == meta.id) {
            commitImported(meta, stored, articlePayload)
        } else {
            // The server already had this URL under another id (deduplication).
            mergeIntoExisting(stored, meta, articlePayload)
        }
    }

    /** Stores the server answer on the local row and drops its local-pipeline marker. */
    private suspend fun commitImported(
        local: ArticleMetaEntity,
        stored: ru.tinyops.deepreader.core.model.ArticleMeta,
        payload: ArticlePayloadEntity
    ) {
        database.withTransaction {
            val current = database.articleMetaDao().getById(local.id) ?: return@withTransaction
            val pinned = current.pinned
            val enriched = stored.status == ArticleStatus.ENRICHED
            database.articleMetaDao().upsert(
                stored.toEntity(
                    urlHash = current.urlHash,
                    updatedAt = nowIsoTimestamp(),
                    localPipeline = LocalPipelineMode.NONE
                ).copy(pinned = pinned)
            )
            database.articlePayloadDao().upsert(
                payload.copy(
                    status = stored.status,
                    summary = stored.summary,
                    enrichmentCoverage = stored.enrichmentCoverage,
                    llmModel = stored.llmModel,
                    progressStage = stored.progressStage,
                    syncedUpdatedAt = if (enriched && payload.enrichment != null) nowIsoTimestamp() else ""
                )
            )
            replayLocalState(local.id, stored.id, pinned)
        }
    }

    /**
     * Replays local state against the server's canonical id when import deduped
     * the article, then removes the local duplicate row.
     */
    private suspend fun mergeIntoExisting(
        stored: ru.tinyops.deepreader.core.model.ArticleMeta,
        local: ArticleMetaEntity,
        payload: ArticlePayloadEntity
    ) {
        database.withTransaction {
            replayLocalState(local.id, stored.id)
            database.localStoreDao().deleteCascade(listOf(local.id))
            database.localLookupDedupeDao().deleteByArticle(local.id)
        }
        // Keep the server payload available even if the pull is delayed.
        database.articlePayloadDao().upsert(payload.copy(id = stored.id, syncedUpdatedAt = ""))
    }

    /** Resends an article through the legacy ingestion endpoints. */
    private suspend fun fallbackToServerIngest(
        meta: ArticleMetaEntity,
        payload: ArticlePayloadEntity,
        enriched: Boolean
    ) {
        val serverId = try {
            if (meta.sourceUrl.isNotBlank() && !enriched) {
                safeApiCall { api.addArticle(AddArticleRequest(url = meta.sourceUrl)) }.id
            } else if (payload.originalText.isNotBlank()) {
                safeApiCall {
                    api.addArticleText(
                        AddTextRequest(
                            text = payload.originalText,
                            title = payload.title.ifBlank { meta.title },
                            url = meta.sourceUrl,
                            author = payload.author.ifBlank { meta.author },
                            sourceType = payload.sourceType
                        )
                    )
                }.id
            } else {
                markImportFailure(OutboxPayload.ImportArticle(meta.id, enriched))
                return
            }
        } catch (error: ApiError.ClientError) {
            markImportFailure(OutboxPayload.ImportArticle(meta.id, enriched), error.body)
            return
        }
        database.withTransaction {
            replayLocalState(meta.id, serverId)
            database.localStoreDao().deleteCascade(listOf(meta.id))
            database.localLookupDedupeDao().deleteByArticle(meta.id)
        }
    }

    /** Marks a rejected upload so the reader can show the failure and retry. */
    private suspend fun markImportFailure(payload: OutboxPayload.ImportArticle, detail: String = "") {
        val message = detail.ifBlank { "Server rejected the uploaded article" }
        val failedStatus = if (payload.enriched) ArticleStatus.ENRICH_FAILED else ArticleStatus.FETCH_FAILED
        database.withTransaction {
            val meta = database.articleMetaDao().getById(payload.articleId) ?: return@withTransaction
            database.articleMetaDao().upsert(
                meta.copy(
                    status = failedStatus,
                    error = message,
                    progressStage = "",
                    updatedAt = nowIsoTimestamp()
                )
            )
            database.articlePayloadDao().getById(payload.articleId)?.let { articlePayload ->
                database.articlePayloadDao().upsert(articlePayload.copy(status = failedStatus))
            }
        }
    }

    /** Replays pin, reading position, folded branches, and chat for a new server row. */
    private suspend fun replayLocalState(localId: String, serverId: String, pinned: Boolean? = null) {
        val meta = database.articleMetaDao().getById(localId)
        insertOutbox(OutboxKind.PIN, OutboxPayload.Pin(id = serverId, pinned = pinned ?: (meta?.pinned == true)))
        database.progressDao().getById(localId)?.let { progress ->
            insertOutbox(
                OutboxKind.PROGRESS,
                OutboxPayload.ProgressState(
                    articleId = serverId,
                    position = progress.position,
                    isRead = progress.isRead,
                    updatedAt = progress.updatedAt,
                    readBoundary = progress.readBoundary
                )
            )
        }
        database.threadCollapseDao().getById(localId)?.takeIf { it.collapsed.isNotEmpty() }?.let { collapse ->
            insertOutbox(
                OutboxKind.COLLAPSE,
                OutboxPayload.CollapseState(
                    articleId = serverId,
                    collapsed = collapse.collapsed,
                    updatedAt = collapse.updatedAt
                )
            )
        }
        database.articleChatDao().getById(localId)?.takeIf { it.messages.isNotEmpty() }?.let { chat ->
            insertOutbox(
                OutboxKind.CHAT,
                OutboxPayload.ChatState(
                    articleId = serverId,
                    messages = chat.messages,
                    updatedAt = chat.updatedAt
                )
            )
        }
    }

    private suspend fun insertOutbox(kind: OutboxKind, payload: OutboxPayload) {
        database.outboxDao().insert(
            OutboxEntity(
                kind = kind,
                payloadJson = OutboxPayloads.encode(payload),
                createdAt = nowIsoTimestamp()
            )
        )
    }

    private suspend fun sendProgress(payload: OutboxPayload.ProgressState) {
        val local = database.progressDao().getById(payload.articleId)
        // LWW: a newer local row already carries this write and more.
        if (local != null && TimestampUtils.isNewer(local.updatedAt, payload.updatedAt)) return
        val update = ProgressUpdate(
            position = payload.position,
            isRead = payload.isRead,
            updatedAt = payload.updatedAt,
            readBoundary = payload.readBoundary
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

    private companion object {
        /** Server answers that mean the import fast path is unavailable. */
        val FALLBACK_IMPORT_STATUSES = setOf(HTTP_NOT_FOUND, HTTP_METHOD_NOT_ALLOWED, HTTP_TOO_LARGE)
    }
}

internal const val HTTP_NOT_FOUND = 404
internal const val HTTP_METHOD_NOT_ALLOWED = 405
internal const val HTTP_TOO_LARGE = 413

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

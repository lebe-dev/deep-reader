package ru.tinyops.deepreader.data.sync

import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.ConfigResponse
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.serialization.TimestampUtils
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.ArticleFetchResult
import ru.tinyops.deepreader.data.api.ConfigResult
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.fetchArticle
import ru.tinyops.deepreader.data.api.fetchConfig
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.LocalPipelineMode
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.db.decodeImportPayload
import ru.tinyops.deepreader.data.db.toEntity
import ru.tinyops.deepreader.data.images.ArticleImagePrefetcher
import ru.tinyops.deepreader.data.log.AppLog
import ru.tinyops.deepreader.data.nowIsoTimestamp
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore

/**
 * Applies the server snapshot to the local cache.
 *
 * Absence of an article means deletion only on a full sync, where the response
 * is the complete library. A delta response carries only changed records, so
 * absence there means unchanged.
 */
internal class PullRunner(
    private val api: DeepReaderApi,
    private val database: DeepReaderDatabase,
    private val authStore: EncryptedAuthStore,
    private val imagePrefetcher: ArticleImagePrefetcher,
    errorReporter: SyncErrorReporter
) {
    private val telemetry = SyncTelemetry(errorReporter)

    suspend fun pull(): SyncResult {
        val cursor = database.syncStateDao().get()?.cursor
        val isFullSync = cursor.isNullOrBlank()
        val result = try {
            api.fetchConfig(cursor)
        } catch (error: ApiError) {
            return onPullFailure(error)
        }
        val config = when (result) {
            is ConfigResult.Unauthenticated -> {
                authStore.clearSession()
                return SyncResult.UNAUTHORIZED
            }
            is ConfigResult.Authenticated -> result.config
        }
        if (authStore.snapshot().passkeyEnabled != config.auth.passkeyEnabled) {
            authStore.setPasskeyEnabled(config.auth.passkeyEnabled)
        }
        database.withTransaction { applySnapshot(config, isFullSync) }
        return prefetchPayloads() ?: SyncResult.SYNCED
    }

    private suspend fun onPullFailure(error: ApiError): SyncResult {
        AppLog.warn(TAG, "Pull failed: ${error.javaClass.simpleName}", error)
        if (error is ApiError.UnauthorizedError) authStore.clearSession()
        if (error is ApiError.ServerError || error is ApiError.ClientError) {
            telemetry.reportPull(error)
        }
        return error.toSyncResult()
    }

    private suspend fun applySnapshot(config: ConfigResponse, isFullSync: Boolean) {
        val pendingDeleteIds = pendingDeleteIds()
        val pendingUploadIds = pendingUploadIds()
        val localById = database.articleMetaDao().getAll().associateBy { it.id }
        database.articleMetaDao().upsertAll(
            config.articles
                .filterNot { it.id in pendingDeleteIds }
                .map { article ->
                    val local = localById[article.id]
                    article.toEntity(
                        error = local?.error.orEmpty(),
                        urlHash = local?.urlHash.orEmpty(),
                        updatedAt = local?.updatedAt.orEmpty(),
                        rawResponse = local?.rawResponse.orEmpty(),
                        retryStage = if (article.status == ArticleStatus.ENRICHED) "" else local?.retryStage.orEmpty(),
                        // A server row for the id means the upload landed; only a
                        // still-pending upload keeps its local routing marker.
                        localPipeline = if (article.id in pendingUploadIds) {
                            local?.localPipeline.orEmpty()
                        } else {
                            LocalPipelineMode.NONE
                        }
                    )
                }
        )
        if (isFullSync) {
            val protectedIds = pendingUploadIds +
                localById.values.filter { LocalPipelineMode.isSet(it.localPipeline) }.map { it.id }
            val keepIds = config.articles.map { it.id } + pendingDeleteIds + protectedIds
            database.localStoreDao().deleteMissingArticles(keepIds)
        }
        config.progress.forEach { database.progressDao().upsertIfNewer(it.toEntity()) }
        config.collapsed.forEach { database.threadCollapseDao().upsertIfNewer(it.toEntity()) }
        config.chats
            .filterNot { it.articleId in pendingDeleteIds }
            .forEach { database.articleChatDao().upsertIfNewer(it.toEntity()) }
        applyVocab(config.vocab)
        saveSyncState(config)
    }

    /** Queued deletions are never re-inserted by a pull that raced them. */
    private suspend fun pendingDeleteIds(): Set<String> =
        database.outboxDao().getByKind(OutboxKind.DELETE_ARTICLE).mapNotNull { entry ->
            runCatching { entry.decodePayload<OutboxPayload.DeleteArticle>().id }.getOrNull()
        }.toSet()

    /** Locally owned rows that still have an upload waiting in the outbox. */
    private suspend fun pendingUploadIds(): Set<String> =
        database.outboxDao().getByKind(OutboxKind.IMPORT_ARTICLE).mapNotNull { entry ->
            runCatching { entry.decodeImportPayload().articleId }.getOrNull()
        }.toSet()

    private suspend fun applyVocab(entries: List<VocabEntry>) {
        // Vocabulary removals travel as explicit tombstones, never as absence.
        val alive = entries.filter { it.deletedAt == null }
        val tombstoned = entries.filter { it.deletedAt != null }
        if (alive.isNotEmpty()) database.vocabDao().upsertAll(alive.map { it.toEntity() })
        if (tombstoned.isNotEmpty()) database.vocabDao().deleteByKeys(tombstoned.map { it.entryKey })
    }

    private suspend fun saveSyncState(config: ConfigResponse) {
        database.syncStateDao().upsert(
            SyncStateEntity(
                cursor = TimestampUtils.resolveSyncCursor(config.cursor, config.serverTime),
                settings = config.settings,
                markdownBudget = config.markdownBudget,
                serverInfo = config.serverInfo,
                sentryConfig = config.sentry,
                lastSyncedAt = nowIsoTimestamp()
            )
        )
    }

    /**
     * Caches full bodies for enriched articles whose cached payload is absent
     * or stale. Runs outside the transaction so it holds no write lock during
     * network I/O, and stops on offline, unauthorized, or rate-limit failures.
     */
    private suspend fun prefetchPayloads(): SyncResult? {
        val staleIds = database.articlePayloadDao().stalePayloadIds()
        if (staleIds.isEmpty()) return null
        val enrichedAt = database.articleMetaDao().getAll().associate { it.id to it.enrichedAt }
        for (id in staleIds) {
            val version = enrichedAt[id].orEmpty()
            val fetched = runCatching { api.fetchArticle(id, version = version.ifBlank { null }) }
            val failure = fetched.exceptionOrNull()
            if (failure is CancellationException) throw failure
            if (failure is ApiError.OfflineError) return null
            if (failure is ApiError.UnauthorizedError) {
                authStore.clearSession()
                return SyncResult.UNAUTHORIZED
            }
            if (failure is ApiError.RateLimitedError) return SyncResult.RATE_LIMITED
            if (failure != null) {
                telemetry.reportPayloadPrefetch(id, failure)
                continue
            }
            val result = fetched.getOrNull()
            if (result is ArticleFetchResult.Ready) {
                commitPrefetchedPayload(id, version, result)
            }
        }
        return null
    }

    /** Writes a prefetched payload only if the article was not deleted or re-enriched mid-fetch. */
    private suspend fun commitPrefetchedPayload(id: String, version: String, result: ArticleFetchResult.Ready) {
        var committed = false
        database.withTransaction {
            val meta = database.articleMetaDao().getById(id) ?: return@withTransaction
            if (meta.status != ArticleStatus.ENRICHED || meta.enrichedAt.orEmpty() != version) return@withTransaction
            if (id in pendingDeleteIds() || id in pendingReEnrichIds()) return@withTransaction
            database.articlePayloadDao().upsert(result.payload.toEntity(syncedUpdatedAt = version))
            committed = true
        }
        if (committed) {
            imagePrefetcher.prefetchForArticle(result.payload.originalText, result.payload.contentFormat)
        }
    }

    private suspend fun pendingReEnrichIds(): Set<String> =
        database.outboxDao().getByKind(OutboxKind.REENRICH).mapNotNull { entry ->
            runCatching { entry.decodePayload<OutboxPayload.ReEnrich>().id }.getOrNull()
        }.toSet()

    private companion object {
        const val TAG = "Sync"
    }
}

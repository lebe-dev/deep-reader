package ru.tinyops.deepreader.data.local

import androidx.room.withTransaction
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import ru.tinyops.deepreader.core.ingest.UrlNormalizer
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.ArticleFetchResult
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.safeApiCall
import ru.tinyops.deepreader.data.db.ArticleMetaEntity
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.db.PendingTranslationEntity
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.images.ArticleImagePrefetcher
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.sync.NetworkMonitor
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.data.work.SyncWorkScheduler

/**
 * Turns a server install into a standalone one without dropping the library.
 *
 * The downloaded bodies, reading progress, folded comment branches, vocabulary,
 * and cached images stay untouched. Server-only state is dropped once the user
 * confirms, and the credential switch happens only after the local preparation
 * has committed, so a cancelled run leaves the install connected.
 */
@Suppress("TooManyFunctions")
@Singleton
class ServerToLocalMigrator @Inject constructor(
    private val api: DeepReaderApi,
    private val database: DeepReaderDatabase,
    private val authStore: EncryptedAuthStore,
    private val syncEngine: SyncEngine,
    private val syncWorkScheduler: SyncWorkScheduler,
    private val networkMonitor: NetworkMonitor,
    private val articles: ArticleRepository,
    private val imagePrefetcher: ArticleImagePrefetcher
) {
    /** What the pre-flight dialog reports before the switch. */
    data class Preflight(
        val cachedArticlesCount: Int,
        val totalArticlesCount: Int,
        val missingPayloadsCount: Int,
        val pendingOutboxCount: Int,
        val online: Boolean
    )

    /** What the switch left on the device. */
    data class Report(
        val totalArticlesCount: Int,
        val stillMissingPayloads: Int,
        val convertedLookups: Int
    )

    /** Reads the counts and the network state the confirmation dialog needs. */
    suspend fun preflight(): Preflight = Preflight(
        cachedArticlesCount = database.articlePayloadDao().count(),
        totalArticlesCount = database.articleMetaDao().count(),
        missingPayloadsCount = database.articlePayloadDao().stalePayloadIds().size,
        pendingOutboxCount = database.outboxDao().count(),
        online = networkMonitor.isOnline.value
    )

    /**
     * Disconnects from the server and keeps everything already on the device.
     *
     * [syncPendingFirst] drains the outbox while the session is still valid, and
     * [downloadMissingFirst] caches the bodies of enriched articles that would
     * otherwise be unreadable in standalone mode.
     */
    suspend fun disconnectToLocal(
        syncPendingFirst: Boolean,
        downloadMissingFirst: Boolean,
        onProgress: (String) -> Unit
    ): Report {
        val online = networkMonitor.isOnline.value
        if (syncPendingFirst && online) {
            onProgress(SYNC_MESSAGE)
            syncEngine.sync()
        }
        var convertedLookups = 0
        var stillMissing = 0
        syncEngine.runExclusive {
            if (downloadMissingFirst && online) {
                downloadMissingPayloads(onProgress)
            }
            onProgress(SWITCH_MESSAGE)
            syncWorkScheduler.cancelAllSyncWork()
            logoutBestEffort()
            convertedLookups = commitLocalSwitch()
            stillMissing = database.articlePayloadDao().stalePayloadIds().size
        }
        return Report(
            totalArticlesCount = database.articleMetaDao().count(),
            stillMissingPayloads = stillMissing,
            convertedLookups = convertedLookups
        )
    }

    /** Caches the missing or stale bodies of enriched articles, best effort. */
    private suspend fun downloadMissingPayloads(onProgress: (String) -> Unit) {
        val missing = database.articlePayloadDao().stalePayloadIds()
        for ((index, id) in missing.withIndex()) {
            onProgress("Downloading articles (${index + 1}/${missing.size})...")
            if (fetchPayload(id) == DownloadOutcome.OFFLINE) return
        }
    }

    private suspend fun fetchPayload(id: String): DownloadOutcome {
        val fetched = try {
            articles.refreshPayload(id)
        } catch (error: CancellationException) {
            throw error
        } catch (_: ApiError.OfflineError) {
            return DownloadOutcome.OFFLINE
        } catch (_: ApiError) {
            return DownloadOutcome.FAILED
        }
        val payload = (fetched as? ArticleFetchResult.Ready)?.payload ?: return DownloadOutcome.FAILED
        imagePrefetcher.prefetchForArticle(payload.originalText, payload.contentFormat)
        return DownloadOutcome.DOWNLOADED
    }

    /**
     * Applies the local-only state in one transaction, then switches the mode.
     *
     * The mode write runs non-cancellably after the transaction commits, so a
     * cancellation cannot leave a half-prepared install connected to a server.
     */
    private suspend fun commitLocalSwitch(): Int {
        var convertedLookups = 0
        database.withTransaction {
            convertedLookups = convertManualLookups()
            clearOutbox()
            clearServerState()
            rebuildArticleHashes()
        }
        withContext(NonCancellable) { authStore.enterLocalMode() }
        return convertedLookups
    }

    /** Moves queued manual lookups without a translation into the local queue. */
    private suspend fun convertManualLookups(): Int {
        val events = database.outboxDao().getByKind(OutboxKind.MANUAL_LOOKUP).mapNotNull { entry ->
            val payload = runCatching { OutboxPayloads.decode(entry.payloadJson) }.getOrNull()
            val event = (payload as? OutboxPayload.Lookup)?.event ?: return@mapNotNull null
            event.takeIf { it.translation.isEmpty() }
        }
        for (event in events) {
            database.pendingTranslationDao().insert(
                PendingTranslationEntity(
                    entryKey = event.entryKey,
                    kind = event.kind,
                    surface = event.surface,
                    lemma = event.lemma,
                    context = event.context,
                    createdAt = event.occurredAt
                )
            )
        }
        return events.size
    }

    private suspend fun clearOutbox() {
        val ids = database.outboxDao().getAll().map { it.id }
        if (ids.isNotEmpty()) database.outboxDao().deleteByIds(ids)
    }

    /** Drops the cursor, the server snapshot, and any public link. */
    private suspend fun clearServerState() {
        val state = database.syncStateDao().get() ?: SyncStateEntity()
        database.syncStateDao().upsert(
            state.copy(
                cursor = null,
                settings = state.settings ?: SettingsDefaults.defaultSettings(),
                serverInfo = null,
                sentryConfig = null
            )
        )
    }

    /** Makes retained articles deduplicable by the local pipeline right away. */
    private suspend fun rebuildArticleHashes() {
        val changed = database.articleMetaDao().getAll().mapNotNull { meta ->
            val updated = meta.copy(
                publicUrl = "",
                urlHash = localUrlHash(meta) ?: meta.urlHash
            )
            updated.takeIf { it != meta }
        }
        if (changed.isNotEmpty()) database.articleMetaDao().upsertAll(changed)
    }

    private suspend fun localUrlHash(meta: ArticleMetaEntity): String? {
        if (meta.sourceType != SourceType.AUDIO && meta.sourceUrl.isNotBlank()) {
            return runCatching { UrlNormalizer.urlHash(UrlNormalizer.normalizeUrl(meta.sourceUrl)) }.getOrNull()
        }
        val text = database.articlePayloadDao().getById(meta.id)?.originalText
        if (text.isNullOrBlank()) return null
        val content = if (meta.sourceType == SourceType.AUDIO) text.trim() else text
        return runCatching { UrlNormalizer.urlHash(TEXT_HASH_PREFIX + content) }.getOrNull()
    }

    /** Ends the server session when reachable, ignoring every failure. */
    private suspend fun logoutBestEffort() {
        try {
            withTimeoutOrNull(LOGOUT_TIMEOUT_MS) { safeApiCall { api.logout() } }
        } catch (error: CancellationException) {
            throw error
        } catch (_: ApiError) {
            // The switch proceeds; a stale session is harmless because the token is dropped locally.
        } catch (_: IOException) {
            // The switch proceeds; the server never heard about the logout.
        }
    }

    private enum class DownloadOutcome { DOWNLOADED, FAILED, OFFLINE }

    private companion object {
        const val LOGOUT_TIMEOUT_MS = 2_000L
        const val TEXT_HASH_PREFIX = "text:"
        const val SYNC_MESSAGE = "Syncing pending changes..."
        const val SWITCH_MESSAGE = "Switching to standalone mode..."
    }
}

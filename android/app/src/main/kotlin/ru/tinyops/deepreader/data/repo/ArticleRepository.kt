package ru.tinyops.deepreader.data.repo

import androidx.room.withTransaction
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.ReEnrichMode
import ru.tinyops.deepreader.core.model.ThreadCollapse
import ru.tinyops.deepreader.core.serialization.TimestampUtils
import ru.tinyops.deepreader.data.api.ArticleFetchResult
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.fetchArticle
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.toEntity
import ru.tinyops.deepreader.data.db.toModel
import ru.tinyops.deepreader.data.nowIsoTimestamp

/**
 * Library and reader state.
 *
 * Every write lands in Room first and is queued in the outbox, so the UI shows
 * the user's action immediately and the server catches up through the drain.
 */
@Suppress("TooManyFunctions")
@Singleton
class ArticleRepository @Inject constructor(
    private val database: DeepReaderDatabase,
    private val api: DeepReaderApi,
    private val outboxWriter: OutboxWriter
) {
    val articles: Flow<List<ArticleMeta>> =
        database.articleMetaDao().observeAll().map { rows -> rows.map { it.toModel() } }

    fun observeArticle(id: String): Flow<ArticleMeta?> = database.articleMetaDao().observeById(id).map { it?.toModel() }

    fun observePayload(id: String): Flow<ArticlePayload?> =
        database.articlePayloadDao().observeById(id).map { it?.toModel() }

    /** Ids of articles whose body is cached and can be read without a connection. */
    fun observeCachedArticleIds(): Flow<Set<String>> =
        database.articlePayloadDao().observeCachedIds().map { ids -> ids.toSet() }

    fun observeProgress(articleId: String): Flow<Progress?> =
        database.progressDao().observeById(articleId).map { it?.toModel() }

    fun observeCollapsed(articleId: String): Flow<ThreadCollapse?> =
        database.threadCollapseDao().observeById(articleId).map { it?.toModel() }

    suspend fun article(id: String): ArticleMeta? = database.articleMetaDao().getById(id)?.toModel()

    suspend fun cachedPayload(id: String): ArticlePayload? = database.articlePayloadDao().getById(id)?.toModel()

    suspend fun cachedProgress(articleId: String): Progress? = database.progressDao().getById(articleId)?.toModel()

    suspend fun cachedCollapsedBranches(articleId: String): List<Int> =
        database.threadCollapseDao().getById(articleId)?.collapsed.orEmpty()

    /**
     * Fetches the payload for [id] and caches it when complete.
     *
     * [noStore] bypasses every HTTP cache, which polling during processing and
     * re-enrichment needs.
     */
    suspend fun refreshPayload(id: String, noStore: Boolean = false): ArticleFetchResult {
        val existingMeta = database.articleMetaDao().getById(id)
        val version = existingMeta?.enrichedAt
        val result = api.fetchArticle(id, version = version?.ifBlank { null }, noStore = noStore)
        if (result is ArticleFetchResult.Ready) {
            database.withTransaction {
                val deletedMidFetch = existingMeta != null && database.articleMetaDao().getById(id) == null
                if (!deletedMidFetch) {
                    database.articlePayloadDao().upsert(result.payload.toEntity(syncedUpdatedAt = version.orEmpty()))
                }
            }
        }
        return result
    }

    suspend fun addByUrl(url: String) {
        outboxWriter.enqueue(OutboxKind.ADD_ARTICLE, OutboxPayload.AddArticle(url = url))
    }

    suspend fun addText(text: String, title: String, url: String = "") {
        outboxWriter.enqueue(OutboxKind.ADD_TEXT, OutboxPayload.AddText(text = text, title = title, url = url))
    }

    /**
     * Drops a queued add that has not reached the server yet.
     *
     * Only add entries are cancellable; other outbox rows belong to actions on
     * articles that already exist.
     */
    suspend fun cancelPendingAdd(outboxId: Long) {
        val entry = database.outboxDao().getAll().firstOrNull { it.id == outboxId } ?: return
        if (entry.kind == OutboxKind.ADD_ARTICLE || entry.kind == OutboxKind.ADD_TEXT) {
            database.outboxDao().deleteById(outboxId)
        }
    }

    suspend fun setPinned(id: String, pinned: Boolean) {
        database.withTransaction {
            database.articleMetaDao().setPinned(id, pinned)
            outboxWriter.insertOnly(OutboxKind.PIN, OutboxPayload.Pin(id = id, pinned = pinned))
        }
        outboxWriter.scheduleDrain()
    }

    suspend fun delete(id: String) {
        database.withTransaction {
            database.localStoreDao().deleteCascade(listOf(id))
            outboxWriter.insertOnly(OutboxKind.DELETE_ARTICLE, OutboxPayload.DeleteArticle(id = id))
        }
        outboxWriter.scheduleDrain()
    }

    /**
     * Queues a stage-aware retry.
     *
     * An enrichment failure keeps the fetched content, so it restarts from
     * `fetched`; anything else restarts from `queued`.
     */
    suspend fun retry(id: String) {
        database.withTransaction {
            val meta = database.articleMetaDao().getById(id)
            if (meta != null) {
                val status =
                    if (meta.status == ArticleStatus.ENRICH_FAILED) ArticleStatus.FETCHED else ArticleStatus.QUEUED
                database.articleMetaDao().upsert(meta.copy(status = status))
            }
            outboxWriter.insertOnly(OutboxKind.RETRY, OutboxPayload.Retry(id = id))
        }
        outboxWriter.scheduleDrain()
    }

    /**
     * Queues a re-enrichment and keeps the cached body readable.
     *
     * The previous payload stays until the refreshed one arrives, so the reader
     * keeps showing the current translation while the server works. A top-up
     * reports its queued state through [ArticleStatus.TOPUP_QUEUED]; a full run
     * restarts from [ArticleStatus.FETCHED].
     */
    suspend fun reEnrich(id: String, mode: String) {
        database.withTransaction {
            val meta = database.articleMetaDao().getById(id)
            if (meta != null) {
                val status = if (mode == ReEnrichMode.TOPUP) {
                    ArticleStatus.TOPUP_QUEUED
                } else {
                    ArticleStatus.FETCHED
                }
                database.articleMetaDao().upsert(meta.copy(status = status))
            }
            outboxWriter.insertOnly(OutboxKind.REENRICH, OutboxPayload.ReEnrich(id = id, mode = mode))
        }
        outboxWriter.scheduleDrain()
    }

    /** Stores a reading position, then queues it for the server. */
    suspend fun saveProgress(articleId: String, position: Int, isRead: Boolean) {
        enqueueProgress(
            Progress(
                articleId = articleId,
                position = position,
                isRead = isRead,
                updatedAt = nowIsoTimestamp()
            )
        )
    }

    /** Marks an article read or unread and rewinds the position to the start. */
    suspend fun setRead(articleId: String, isRead: Boolean) = saveProgress(articleId, position = 0, isRead = isRead)

    suspend fun resetProgress(articleId: String) = saveProgress(articleId, position = 0, isRead = false)

    /** Stores the folded comment branches, replacing the whole set. */
    suspend fun setCollapsed(articleId: String, collapsed: List<Int>) {
        val record = ThreadCollapse(
            articleId = articleId,
            collapsed = collapsed,
            updatedAt = nowIsoTimestamp()
        )
        database.withTransaction {
            val local = database.threadCollapseDao().getById(articleId)
            if (local == null || !TimestampUtils.isNewer(local.updatedAt, record.updatedAt)) {
                database.threadCollapseDao().upsert(record.toEntity())
            }
            outboxWriter.insertOnly(OutboxKind.COLLAPSE, OutboxPayload.CollapseState.from(record))
        }
        outboxWriter.scheduleDrain()
    }

    private suspend fun enqueueProgress(progress: Progress) {
        database.withTransaction {
            val local = database.progressDao().getById(progress.articleId)
            if (local == null || !TimestampUtils.isNewer(local.updatedAt, progress.updatedAt)) {
                database.progressDao().upsert(progress.toEntity())
            }
            outboxWriter.insertOnly(OutboxKind.PROGRESS, OutboxPayload.ProgressState.from(progress))
        }
        outboxWriter.scheduleDrain()
    }
}

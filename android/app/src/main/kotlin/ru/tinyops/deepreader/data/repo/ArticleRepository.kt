package ru.tinyops.deepreader.data.repo

import androidx.room.withTransaction
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import ru.tinyops.deepreader.core.ingest.UlidGenerator
import ru.tinyops.deepreader.core.ingest.UrlNormalizer
import ru.tinyops.deepreader.core.lemma.EnglishLemmatizer
import ru.tinyops.deepreader.core.markdown.detectFormat
import ru.tinyops.deepreader.core.markdown.parseFrontmatter
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.ReEnrichMode
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.model.ThreadCollapse
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.pipeline.PipelineDefaults
import ru.tinyops.deepreader.core.serialization.TimestampUtils
import ru.tinyops.deepreader.core.tokenize.Tokenizer
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.ArticleFetchResult
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.fetchArticle
import ru.tinyops.deepreader.data.db.ArticleMetaEntity
import ru.tinyops.deepreader.data.db.ArticlePayloadEntity
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.LocalPipelineMode
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.decodeImportPayload
import ru.tinyops.deepreader.data.db.toEntity
import ru.tinyops.deepreader.data.db.toModel
import ru.tinyops.deepreader.data.nowIsoTimestamp
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.StageTarget
import ru.tinyops.deepreader.data.prefs.isLocalMode
import ru.tinyops.deepreader.data.work.LocalPipelineScheduler

/**
 * Library and reader state.
 *
 * In server mode every write lands in Room first and is queued in the outbox, so
 * the UI shows the user's action immediately and the server catches up through
 * the drain. In local mode Room is the only copy: writes stay in the database
 * and the on-device pipeline picks the queued rows up.
 */
@Suppress("TooManyFunctions")
@Singleton
class ArticleRepository @Inject constructor(
    private val database: DeepReaderDatabase,
    private val api: DeepReaderApi,
    private val outboxWriter: OutboxWriter,
    private val authStore: EncryptedAuthStore,
    private val devicePrefs: DevicePrefsStore,
    private val localPipelineScheduler: LocalPipelineScheduler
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
     * re-enrichment needs. Local mode never calls the network: the cached body
     * is the only source.
     */
    suspend fun refreshPayload(id: String, noStore: Boolean = false): ArticleFetchResult {
        if (authStore.isLocalMode()) return localPayload(id)
        val existingMeta = database.articleMetaDao().getById(id)
        if (existingMeta != null && LocalPipelineMode.isSet(existingMeta.localPipeline)) return localPayload(id)
        val version = existingMeta?.enrichedAt
        val result = api.fetchArticle(id, version = version?.ifBlank { null }, noStore = noStore)
        if (result is ArticleFetchResult.Ready) {
            database.withTransaction {
                val current = database.articleMetaDao().getById(id)
                // A row deleted mid-fetch must not come back as an orphan payload.
                if (existingMeta != null && current == null) return@withTransaction
                if (current != null) {
                    // A local pipeline owns the body, and a re-enrichment that finished
                    // mid-fetch makes this response older than the stored article.
                    if (LocalPipelineMode.isSet(current.localPipeline)) return@withTransaction
                    if (current.status == ArticleStatus.ENRICHED &&
                        current.enrichedAt.orEmpty() != version.orEmpty()
                    ) {
                        return@withTransaction
                    }
                }
                database.articlePayloadDao().upsert(
                    result.payload.toEntity(syncedUpdatedAt = current?.enrichedAt.orEmpty())
                )
            }
        }
        return result
    }

    /**
     * Reports the locally stored body, or the live status while the pipeline has
     * not produced one yet.
     */
    private suspend fun localPayload(id: String): ArticleFetchResult {
        val payload = database.articlePayloadDao().getById(id)?.toModel()
        if (payload != null) return ArticleFetchResult.Ready(payload)
        val meta = database.articleMetaDao().getById(id)
            ?: throw ApiError.ClientError(status = HTTP_NOT_FOUND)
        return ArticleFetchResult.Processing(meta.toLocalPayload())
    }

    suspend fun addByUrl(url: String) {
        if (authStore.isLocalMode()) {
            addLocalByUrl(url)
            return
        }
        val mode = localPipelineModeForLink()
        if (mode == LocalPipelineMode.NONE) {
            outboxWriter.enqueue(OutboxKind.ADD_ARTICLE, OutboxPayload.AddArticle(url = url))
            return
        }
        addServerLocalByUrl(url, mode)
    }

    /**
     * Inserts a queued library row for [url] and starts the pipeline.
     *
     * A repeated add of the same canonical URL keeps the existing row, matching
     * the server-side deduplication by content hash. The check and the insert
     * share one transaction so a double tap cannot create two rows.
     */
    private suspend fun addLocalByUrl(url: String) {
        val normalized = runCatching { UrlNormalizer.normalizeUrl(url.trim()) }.getOrNull() ?: return
        if (insertUniqueLocalArticle(normalized, LocalPipelineMode.NONE)) {
            localPipelineScheduler.schedulePipeline()
        }
    }

    /**
     * Starts a server-mode article whose download or processing runs here.
     *
     * The row is local until the import succeeds, so the user sees it and can
     * read the fetched text while the upload waits for a connection.
     */
    private suspend fun addServerLocalByUrl(url: String, mode: String) {
        val normalized = runCatching { UrlNormalizer.normalizeUrl(url.trim()) }.getOrNull() ?: return
        if (insertUniqueLocalArticle(normalized, mode)) {
            localPipelineScheduler.schedulePipeline()
        }
    }

    /** Inserts the row unless the canonical URL is already in the library. */
    private suspend fun insertUniqueLocalArticle(normalizedUrl: String, mode: String): Boolean {
        val urlHash = UrlNormalizer.urlHash(normalizedUrl)
        return database.withTransaction {
            if (database.articleMetaDao().getByUrlHash(urlHash) != null) {
                false
            } else {
                database.articleMetaDao().upsert(queuedLocalArticle(normalizedUrl, urlHash, mode))
                true
            }
        }
    }

    /** Routing chosen for a new link in server mode. */
    private suspend fun localPipelineModeForLink(): String {
        val prefs = devicePrefs.current()
        return when {
            prefs.downloadTarget == StageTarget.DEVICE && prefs.processTarget == StageTarget.DEVICE ->
                LocalPipelineMode.ALL
            prefs.downloadTarget == StageTarget.DEVICE -> LocalPipelineMode.FETCH
            prefs.processTarget == StageTarget.DEVICE -> LocalPipelineMode.ENRICH
            else -> LocalPipelineMode.NONE
        }
    }

    /** Whether new text content is processed on this device in server mode. */
    private suspend fun processesTextOnDevice(): Boolean =
        !authStore.isLocalMode() && devicePrefs.current().processTarget == StageTarget.DEVICE

    suspend fun addText(
        text: String,
        title: String,
        url: String = "",
        author: String = "",
        sourceType: String = SourceType.ARTICLE
    ) {
        if (authStore.isLocalMode()) {
            addLocalText(text, title, url, author, sourceType, LocalPipelineMode.NONE)
            return
        }
        if (processesTextOnDevice()) {
            addLocalText(text, title, url, author, sourceType, LocalPipelineMode.ALL)
            return
        }
        outboxWriter.enqueue(
            OutboxKind.ADD_TEXT,
            OutboxPayload.AddText(
                text = text,
                title = title,
                url = url,
                author = author,
                sourceType = sourceType
            )
        )
    }

    /**
     * Hands a finished audio transcript to the library.
     *
     * Tokenization and mode lookup run before opening the database transaction
     * so SQLite locks stay short, and follow-up workers are scheduled only after
     * the commit lands.
     */
    suspend fun handoffAudioTranscript(text: String, title: String, url: String, author: String) {
        val prepared = prepareAudioHandoff(text = text, title = title, url = url, author = author)
        database.withTransaction {
            insertAudioHandoff(prepared)
        }
        afterAudioHandoff(prepared)
    }

    /** Prepares mode lookup and tokenization outside any database transaction. */
    internal suspend fun prepareAudioHandoff(
        text: String,
        title: String,
        url: String,
        author: String
    ): PreparedAudioHandoff {
        val trimmedText = text.trim()
        val cappedAuthor = capAuthor(author)
        val localMode = authStore.isLocalMode()
        if (!localMode && !processesTextOnDevice()) {
            return PreparedAudioHandoff.Server(
                OutboxPayload.AddText(
                    text = trimmedText,
                    title = title,
                    url = url,
                    author = cappedAuthor,
                    sourceType = SourceType.AUDIO
                )
            )
        }
        val normalizedUrl = normalizeOptionalUrl(url)
        val urlHash = UrlNormalizer.urlHash(TEXT_HASH_PREFIX + trimmedText)
        val tokens = tokenize(trimmedText)
        val resolvedTitle = title.ifBlank { UrlNormalizer.deriveTitle(trimmedText) }
        return PreparedAudioHandoff.Local(
            url = normalizedUrl.orEmpty(),
            urlHash = urlHash,
            title = resolvedTitle,
            text = trimmedText,
            tokens = tokens,
            author = cappedAuthor,
            localPipeline = if (localMode) LocalPipelineMode.NONE else LocalPipelineMode.ALL
        )
    }

    /** Inserts a prepared audio transcript inside an active caller transaction. */
    internal suspend fun insertAudioHandoff(prepared: PreparedAudioHandoff) {
        when (prepared) {
            is PreparedAudioHandoff.Server -> outboxWriter.insertOnly(OutboxKind.ADD_TEXT, prepared.payload)
            is PreparedAudioHandoff.Local -> {
                if (database.articleMetaDao().getByUrlHash(prepared.urlHash) != null) return
                val articleId = UlidGenerator.next()
                database.articleMetaDao().upsert(
                    fetchedLocalArticle(
                        id = articleId,
                        url = prepared.url,
                        urlHash = prepared.urlHash,
                        title = prepared.title,
                        tokenCount = prepared.tokens.size,
                        author = prepared.author,
                        sourceType = SourceType.AUDIO,
                        localPipeline = prepared.localPipeline
                    )
                )
                database.articlePayloadDao().upsert(
                    fetchedLocalPayload(
                        id = articleId,
                        title = prepared.title,
                        text = prepared.text,
                        tokens = prepared.tokens,
                        author = prepared.author,
                        sourceType = SourceType.AUDIO
                    )
                )
            }
        }
    }

    /** Schedules the mode-appropriate background work after the handoff transaction commits. */
    internal fun afterAudioHandoff(prepared: PreparedAudioHandoff) {
        when (prepared) {
            is PreparedAudioHandoff.Server -> outboxWriter.scheduleDrain()
            is PreparedAudioHandoff.Local -> localPipelineScheduler.schedulePipeline()
        }
    }

    /**
     * Stores text as a readable article and starts the pipeline.
     *
     * The body is tokenized and lemmatized here, so the reader can open the
     * article as raw text immediately while enrichment runs. A transcript is
     * deduplicated by its own text, matching the server-side hash, and is always
     * stored as Markdown.
     */
    private suspend fun addLocalText(
        text: String,
        title: String,
        url: String,
        author: String,
        sourceType: String,
        localPipeline: String
    ) {
        val prepared = prepareLocalText(
            text = text,
            title = title,
            url = url,
            author = author,
            sourceType = sourceType
        ) ?: return
        val tokens = tokenize(prepared.body)
        val articleId = UlidGenerator.next()
        val inserted = database.withTransaction {
            if (database.articleMetaDao().getByUrlHash(prepared.urlHash) != null) return@withTransaction false
            database.articleMetaDao().upsert(
                fetchedLocalArticle(
                    id = articleId,
                    url = prepared.url,
                    urlHash = prepared.urlHash,
                    title = prepared.title,
                    tokenCount = tokens.size,
                    author = prepared.author,
                    sourceType = sourceType,
                    localPipeline = localPipeline
                )
            )
            database.articlePayloadDao().upsert(
                fetchedLocalPayload(
                    articleId,
                    prepared.title,
                    prepared.body,
                    tokens,
                    prepared.author,
                    sourceType,
                    prepared.contentFormat
                )
            )
            true
        }
        if (inserted) localPipelineScheduler.schedulePipeline()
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
        if (authStore.isLocalMode()) {
            updateLocalMeta(id) { it.copy(pinned = pinned) }
            return
        }
        val meta = database.articleMetaDao().getById(id)
        if (meta != null && LocalPipelineMode.isSet(meta.localPipeline)) {
            // The import request carries the pin, so no separate server write is needed.
            updateLocalMeta(id) { it.copy(pinned = pinned) }
            return
        }
        database.withTransaction {
            database.articleMetaDao().setPinned(id, pinned)
            outboxWriter.insertOnly(OutboxKind.PIN, OutboxPayload.Pin(id = id, pinned = pinned))
        }
        outboxWriter.scheduleDrain()
    }

    suspend fun delete(id: String) {
        if (authStore.isLocalMode()) {
            database.withTransaction {
                database.localStoreDao().deleteCascade(listOf(id))
                database.localLookupDedupeDao().deleteByArticle(id)
            }
            return
        }
        database.withTransaction {
            removePendingImport(id)
            database.localStoreDao().deleteCascade(listOf(id))
            outboxWriter.insertOnly(OutboxKind.DELETE_ARTICLE, OutboxPayload.DeleteArticle(id = id))
        }
        outboxWriter.scheduleDrain()
    }

    /**
     * Queues a stage-aware retry.
     *
     * Stored text skips the fetch stage, a failed top-up resumes as a top-up,
     * and only an article without downloaded content restarts from `queued`.
     */
    suspend fun retry(id: String) {
        if (authStore.isLocalMode()) {
            if (requeueLocal(id)) localPipelineScheduler.schedulePipeline()
            return
        }
        val localMeta = database.articleMetaDao().getById(id)
        if (localMeta != null && LocalPipelineMode.isSet(localMeta.localPipeline)) {
            if (requeueLocal(id)) localPipelineScheduler.schedulePipeline()
            return
        }
        database.withTransaction {
            val meta = database.articleMetaDao().getById(id)
            val payload = database.articlePayloadDao().getById(id)
            if (meta != null) {
                val hasContent = payload != null && payload.originalText.isNotBlank()
                val status = when {
                    meta.retryStage == ArticleStatus.TOPUP_QUEUED && hasContent -> ArticleStatus.TOPUP_QUEUED
                    meta.status == ArticleStatus.ENRICH_FAILED || hasContent -> ArticleStatus.FETCHED
                    else -> ArticleStatus.QUEUED
                }
                database.articleMetaDao().upsert(meta.copy(status = status, error = "", progressStage = ""))
                if (payload != null) {
                    database.articlePayloadDao().upsert(payload.copy(status = status, progressStage = ""))
                }
            }
            outboxWriter.insertOnly(OutboxKind.RETRY, OutboxPayload.Retry(id = id))
        }
        outboxWriter.scheduleDrain()
    }

    /**
     * Queues a re-enrichment and keeps the cached body readable.
     *
     * The body row is never dropped: a top-up keeps its annotations, and a full
     * run keeps its text and tokens while the article is annotated again. A
     * top-up reports its queued state through [ArticleStatus.TOPUP_QUEUED]; a
     * full run restarts from [ArticleStatus.FETCHED].
     */
    suspend fun reEnrich(id: String, mode: String) {
        if (authStore.isLocalMode()) {
            if (reEnrichLocal(id, mode)) localPipelineScheduler.schedulePipeline()
            return
        }
        val localMeta = database.articleMetaDao().getById(id)
        if (localMeta != null && LocalPipelineMode.isSet(localMeta.localPipeline)) {
            if (reEnrichLocal(id, mode)) localPipelineScheduler.schedulePipeline()
            return
        }
        database.withTransaction {
            val meta = database.articleMetaDao().getById(id)
            val payload = database.articlePayloadDao().getById(id)
            if (meta != null) {
                val topUp = mode == ReEnrichMode.TOPUP
                val status = if (topUp) ArticleStatus.TOPUP_QUEUED else ArticleStatus.FETCHED
                val retryStage = if (topUp) ArticleStatus.TOPUP_QUEUED else ""
                database.articleMetaDao().upsert(meta.copy(status = status, retryStage = retryStage))
                if (payload != null) {
                    database.articlePayloadDao().upsert(payload.copy(status = status, progressStage = ""))
                }
            }
            outboxWriter.insertOnly(OutboxKind.REENRICH, OutboxPayload.ReEnrich(id = id, mode = mode))
        }
        outboxWriter.scheduleDrain()
    }

    /** Stores a reading position and, in server mode, queues it for the server. */
    suspend fun saveProgress(articleId: String, position: Int, isRead: Boolean, readBoundary: Int? = null) {
        val progress = Progress(
            articleId = articleId,
            position = position,
            isRead = isRead,
            updatedAt = nowIsoTimestamp(),
            readBoundary = readBoundary
        )
        if (authStore.isLocalMode()) {
            storeProgress(progress, enqueue = false)
            return
        }
        val localMeta = database.articleMetaDao().getById(articleId)
        if (localMeta != null && LocalPipelineMode.isSet(localMeta.localPipeline)) {
            // The article is not on the server yet; the import upload replays progress.
            storeProgress(progress, enqueue = false)
            return
        }
        storeProgress(progress, enqueue = true)
    }

    /** Marks an article read or unread and rewinds the position to the start. */
    suspend fun setRead(articleId: String, isRead: Boolean) =
        saveProgress(articleId, position = 0, isRead = isRead, readBoundary = Progress.CLEARED_BOUNDARY)

    suspend fun resetProgress(articleId: String) = setRead(articleId, isRead = false)

    /** Stores the folded comment branches, replacing the whole set. */
    suspend fun setCollapsed(articleId: String, collapsed: List<Int>) {
        val record = ThreadCollapse(
            articleId = articleId,
            collapsed = collapsed,
            updatedAt = nowIsoTimestamp()
        )
        val localMeta = database.articleMetaDao().getById(articleId)
        val local = authStore.isLocalMode() ||
            (localMeta != null && LocalPipelineMode.isSet(localMeta.localPipeline))
        database.withTransaction {
            val stored = database.threadCollapseDao().getById(articleId)
            if (stored == null || !TimestampUtils.isNewer(stored.updatedAt, record.updatedAt)) {
                database.threadCollapseDao().upsert(record.toEntity())
            }
            if (!local) {
                outboxWriter.insertOnly(OutboxKind.COLLAPSE, OutboxPayload.CollapseState.from(record))
            }
        }
        if (!local) outboxWriter.scheduleDrain()
    }

    private suspend fun storeProgress(progress: Progress, enqueue: Boolean) {
        database.withTransaction {
            val local = database.progressDao().getById(progress.articleId)
            val update = progress.copy(readBoundary = progress.readBoundary ?: local?.readBoundary)
            if (local == null || !TimestampUtils.isNewer(local.updatedAt, progress.updatedAt)) {
                database.progressDao().upsert(update.toEntity())
            }
            if (enqueue) {
                outboxWriter.insertOnly(OutboxKind.PROGRESS, OutboxPayload.ProgressState.from(update))
            }
        }
        if (enqueue) outboxWriter.scheduleDrain()
    }

    /** Applies a local-only metadata change and stamps the row timestamp. */
    private suspend fun updateLocalMeta(id: String, transform: (ArticleMetaEntity) -> ArticleMetaEntity) {
        database.withTransaction {
            val meta = database.articleMetaDao().getById(id) ?: return@withTransaction
            database.articleMetaDao().upsert(transform(meta).copy(updatedAt = nowIsoTimestamp()))
        }
    }

    /** Drops a queued upload of an article the user deleted. */
    private suspend fun removePendingImport(articleId: String) {
        val entries = database.outboxDao().getByKind(OutboxKind.IMPORT_ARTICLE)
        val ids = entries.filter { entry ->
            runCatching {
                entry.decodeImportPayload().articleId == articleId
            }.getOrDefault(false)
        }.map { it.id }
        if (ids.isNotEmpty()) database.outboxDao().deleteByIds(ids)
    }

    /**
     * Moves a failed local article back into the pipeline.
     *
     * Stored text skips the fetch stage so downloaded, pasted, or transcribed
     * bodies are never fetched again, and a failed top-up resumes as a top-up.
     */
    private suspend fun requeueLocal(id: String): Boolean = database.withTransaction {
        val meta = database.articleMetaDao().getById(id) ?: return@withTransaction false
        val payload = database.articlePayloadDao().getById(id)
        val hasContent = payload != null && payload.originalText.isNotBlank()
        val status = when {
            meta.retryStage == ArticleStatus.TOPUP_QUEUED &&
                (hasContent || meta.status == ArticleStatus.ENRICH_FAILED) -> ArticleStatus.TOPUP_QUEUED
            meta.status == ArticleStatus.ENRICH_FAILED || hasContent -> ArticleStatus.FETCHED
            else -> ArticleStatus.QUEUED
        }
        val retryStage = if (status == ArticleStatus.TOPUP_QUEUED) ArticleStatus.TOPUP_QUEUED else ""
        database.articleMetaDao().upsert(meta.clearedFailure(status = status, retryStage = retryStage))
        if (payload != null) {
            database.articlePayloadDao().upsert(payload.copy(status = status, progressStage = ""))
        }
        true
    }

    /**
     * Marks a local article for re-enrichment.
     *
     * A full run clears the stored annotations and chunk checkpoints while
     * keeping the text and tokens, so the pipeline annotates the whole article
     * again and the reader still shows the content.
     */
    private suspend fun reEnrichLocal(id: String, mode: String): Boolean = database.withTransaction {
        val meta = database.articleMetaDao().getById(id) ?: return@withTransaction false
        val topUp = mode == ReEnrichMode.TOPUP
        val status = if (topUp) ArticleStatus.TOPUP_QUEUED else ArticleStatus.FETCHED
        val retryStage = if (topUp) ArticleStatus.TOPUP_QUEUED else ""
        database.articleMetaDao().upsert(
            meta.clearedFailure(
                status = status,
                coverage = if (topUp) meta.enrichmentCoverage else 0.0,
                retryStage = retryStage
            )
        )
        val payload = database.articlePayloadDao().getById(id)
        if (payload != null) {
            val updated = if (topUp) {
                payload.copy(status = status, progressStage = "")
            } else {
                payload.copy(
                    status = status,
                    enrichment = null,
                    enrichmentCoverage = 0.0,
                    progressStage = "",
                    completedSpansJson = ""
                )
            }
            database.articlePayloadDao().upsert(updated)
        }
        true
    }

    private fun ArticleMetaEntity.clearedFailure(
        status: String,
        coverage: Double = enrichmentCoverage,
        retryStage: String = this.retryStage
    ): ArticleMetaEntity = copy(
        status = status,
        error = "",
        rawResponse = "",
        enrichedAt = if (status == ArticleStatus.TOPUP_QUEUED) enrichedAt else null,
        progressStage = "",
        enrichmentCoverage = coverage,
        updatedAt = nowIsoTimestamp(),
        retryStage = retryStage
    )

    private fun queuedLocalArticle(url: String, urlHash: String, localPipeline: String): ArticleMetaEntity {
        val now = nowIsoTimestamp()
        return ArticleMetaEntity(
            id = UlidGenerator.next(),
            sourceUrl = url,
            title = "",
            author = "",
            sourceDomain = UrlNormalizer.hostOf(url),
            sourceType = SourceType.ARTICLE,
            status = ArticleStatus.QUEUED,
            pinned = true,
            createdAt = now,
            enrichedAt = null,
            enrichmentVersion = PipelineDefaults.ENRICHMENT_VERSION,
            tokenCount = 0,
            enrichmentCoverage = 0.0,
            summary = "",
            llmModel = "",
            progressStage = "",
            error = "",
            publicUrl = "",
            urlHash = urlHash,
            updatedAt = now,
            rawResponse = "",
            localPipeline = localPipeline
        )
    }

    @Suppress("LongParameterList")
    private fun fetchedLocalArticle(
        id: String,
        url: String,
        urlHash: String,
        title: String,
        tokenCount: Int,
        author: String = "",
        sourceType: String = SourceType.ARTICLE,
        localPipeline: String = LocalPipelineMode.NONE
    ): ArticleMetaEntity {
        val now = nowIsoTimestamp()
        return ArticleMetaEntity(
            id = id,
            sourceUrl = url,
            title = title,
            author = author,
            sourceDomain = if (url.isEmpty()) "" else UrlNormalizer.hostOf(url),
            sourceType = sourceType,
            status = ArticleStatus.FETCHED,
            pinned = true,
            createdAt = now,
            enrichedAt = null,
            enrichmentVersion = PipelineDefaults.ENRICHMENT_VERSION,
            tokenCount = tokenCount,
            enrichmentCoverage = 0.0,
            summary = "",
            llmModel = "",
            progressStage = "",
            error = "",
            publicUrl = "",
            urlHash = urlHash,
            updatedAt = now,
            rawResponse = "",
            localPipeline = localPipeline
        )
    }

    private fun fetchedLocalPayload(
        id: String,
        title: String,
        text: String,
        tokens: List<Token>,
        author: String = "",
        sourceType: String = SourceType.ARTICLE,
        contentFormat: String = if (sourceType == SourceType.AUDIO) ContentFormat.MARKDOWN else detectFormat(text)
    ): ArticlePayloadEntity = ArticlePayloadEntity(
        id = id,
        status = ArticleStatus.FETCHED,
        title = title,
        author = author,
        lang = "",
        originalText = text,
        contentFormat = contentFormat,
        sourceType = sourceType,
        summary = "",
        tokens = tokens,
        enrichment = null,
        enrichmentVersion = PipelineDefaults.ENRICHMENT_VERSION,
        enrichmentCoverage = 0.0,
        llmModel = "",
        progressStage = "",
        syncedUpdatedAt = ""
    )

    private fun ArticleMetaEntity.toLocalPayload(): ArticlePayload = ArticlePayload(
        id = id,
        status = status,
        title = title,
        author = author,
        lang = "",
        originalText = "",
        tokens = emptyList(),
        contentFormat = ContentFormat.PLAIN,
        sourceType = sourceType,
        summary = summary,
        enrichment = null,
        enrichmentVersion = enrichmentVersion,
        enrichmentCoverage = enrichmentCoverage,
        llmModel = llmModel,
        progressStage = progressStage
    )

    private suspend fun tokenize(text: String): List<Token> = withContext(Dispatchers.IO) {
        EnglishLemmatizer.annotate(Tokenizer.tokenize(text))
    }

    private companion object {
        const val TEXT_HASH_PREFIX = "text:"
        const val HTTP_NOT_FOUND = 404
    }
}

private const val LOCAL_TEXT_HASH_PREFIX = "text:"
private const val MAX_AUTHOR_CODE_POINTS = 200

private data class PreparedLocalText(
    val body: String,
    val title: String,
    val url: String,
    val urlHash: String,
    val author: String,
    val contentFormat: String
)

private fun prepareLocalText(
    text: String,
    title: String,
    url: String,
    author: String,
    sourceType: String
): PreparedLocalText? {
    val audio = sourceType == SourceType.AUDIO
    val frontmatter = if (!audio) parseFrontmatter(text.trim()) else null
    if (frontmatter != null && frontmatter.found && frontmatter.body.isEmpty()) return null
    val hasFrontmatter = frontmatter != null && frontmatter.found
    val body = when {
        audio -> text.trim()
        hasFrontmatter -> frontmatter.body
        else -> text
    }
    val normalizedUrl = normalizeOptionalUrl(url.ifBlank { frontmatter?.sourceUrl.orEmpty() })
    val urlHash = if (!audio && normalizedUrl != null) {
        UrlNormalizer.urlHash(normalizedUrl)
    } else {
        UrlNormalizer.urlHash(LOCAL_TEXT_HASH_PREFIX + body)
    }
    return PreparedLocalText(
        body = body,
        title = title.ifBlank { frontmatter?.title.orEmpty() }.ifBlank { UrlNormalizer.deriveTitle(body) },
        url = normalizedUrl.orEmpty(),
        urlHash = urlHash,
        author = capAuthor(author.ifBlank { frontmatter?.author.orEmpty() }),
        contentFormat = if (audio || hasFrontmatter) ContentFormat.MARKDOWN else detectFormat(body)
    )
}

private fun normalizeOptionalUrl(url: String): String? {
    if (url.isBlank()) return null
    return runCatching { UrlNormalizer.normalizeUrl(url.trim()) }.getOrNull()
}

private fun capAuthor(author: String): String {
    val trimmed = author.trim()
    if (trimmed.codePointCount(0, trimmed.length) <= MAX_AUTHOR_CODE_POINTS) return trimmed
    val endOffset = trimmed.offsetByCodePoints(0, MAX_AUTHOR_CODE_POINTS)
    return trimmed.substring(0, endOffset).trim()
}

/** Pre-tokenized or server-bound audio transcript ready to commit inside a Room transaction. */
internal sealed interface PreparedAudioHandoff {
    data class Server(val payload: OutboxPayload.AddText) : PreparedAudioHandoff

    data class Local(
        val url: String,
        val urlHash: String,
        val title: String,
        val text: String,
        val tokens: List<Token>,
        val author: String,
        val localPipeline: String
    ) : PreparedAudioHandoff
}

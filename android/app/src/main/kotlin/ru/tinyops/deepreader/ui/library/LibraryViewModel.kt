package ru.tinyops.deepreader.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.ZoneOffset
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import ru.tinyops.deepreader.core.library.LibraryFilter
import ru.tinyops.deepreader.core.library.filterLibrary
import ru.tinyops.deepreader.core.library.isDiscussion
import ru.tinyops.deepreader.core.library.readingProgressPercent
import ru.tinyops.deepreader.core.library.sortLibrary
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.RawResponse
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.safeApiCall
import ru.tinyops.deepreader.data.db.ArticleMetaEntity
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.db.ProgressEntity
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.isLocalMode
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.data.sync.SyncStatus
import ru.tinyops.deepreader.data.sync.SyncStatusMonitor
import ru.tinyops.deepreader.data.truncateRawResponse
import ru.tinyops.deepreader.ui.components.MarkdownBudgetLevel
import ru.tinyops.deepreader.ui.components.MarkdownBudgetStatus
import ru.tinyops.deepreader.ui.components.markdownBudgetStatus

/** One library row plus its reading state. */
data class LibraryItem(
    val article: ArticleMeta,
    val isRead: Boolean,
    /** Furthest reading position as a percentage in [0, 100]. */
    val progressPercent: Int,
    /** The article body is cached on this device and readable without a connection. */
    val isCachedOffline: Boolean,
    /** A cached body exists while enrichment has not finished, so it opens as raw text. */
    val canReadRaw: Boolean
)

/** A queued add that has no article on the server yet. */
data class PendingItem(
    /** Outbox row id, which the cancel action removes. */
    val outboxId: Long,
    val url: String,
    val title: String,
    /** Body excerpt for a pasted text; the URL itself for a link. */
    val preview: String
)

/** Everything the library screen renders. */
data class LibraryUiState(
    val items: List<LibraryItem> = emptyList(),
    /** Adds queued while offline, shown above the synced articles. */
    val pendingItems: List<PendingItem> = emptyList(),
    /** Size of the unfiltered library, which separates the empty and filtered-empty states. */
    val totalCount: Int = 0,
    val filter: LibraryFilter = LibraryFilter.ALL,
    /** The filter group only appears once the library holds a comment thread. */
    val hasDiscussions: Boolean = false,
    val initialLoading: Boolean = true,
    val syncStatus: SyncStatus = SyncStatus.Offline,
    val lastSyncedAt: String? = null,
    val budget: MarkdownBudgetStatus = markdownBudgetStatus(null, 0),
    val budgetBannerVisible: Boolean = false,
    /** True while the user-triggered pull-to-refresh runs. */
    val refreshing: Boolean = false
)

/** Outcome of the online-only raw response fetch behind the failure card. */
sealed interface RawResponseResult {
    data class Ready(val response: RawResponse) : RawResponseResult

    data object Offline : RawResponseResult

    data class Failed(val message: String) : RawResponseResult
}

/** A dismissed budget banner, sticky for the rest of the UTC day. */
data class BannerDismissal(val day: String, val atRemaining: Int)

/**
 * The article library.
 *
 * Room is the source of truth for the list; every action writes locally first
 * and lands in the outbox, so the screen stays usable offline. Pull-to-refresh
 * runs the shared sync engine and the status strip reads [SyncStatusMonitor].
 */
@Suppress("TooManyFunctions")
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val articles: ArticleRepository,
    private val database: DeepReaderDatabase,
    private val syncStatusMonitor: SyncStatusMonitor,
    private val syncEngine: SyncEngine,
    private val api: DeepReaderApi,
    private val authStore: EncryptedAuthStore
) : ViewModel() {
    private val filter = MutableStateFlow(LibraryFilter.ALL)
    private val dismissal = MutableStateFlow<BannerDismissal?>(null)
    private val refreshing = MutableStateFlow(false)

    private val chrome = combine(filter, dismissal, refreshing) { selected, dismissed, busy ->
        LibraryChrome(selected, dismissed, busy)
    }

    private val library = combine(
        articles.articles,
        database.progressDao().observeAll(),
        articles.observeCachedArticleIds()
    ) { rows, progress, cachedIds -> LibraryData(rows, progress, cachedIds) }

    val state: StateFlow<LibraryUiState> = combine(
        library,
        database.syncStateDao().observe(),
        syncStatusMonitor.status,
        database.outboxDao().observeAll(),
        chrome
    ) { data, syncState, syncStatus, outbox, chrome ->
        buildLibraryState(
            articles = data.articles,
            progress = data.progress,
            cachedIds = data.cachedIds,
            syncState = syncState,
            syncStatus = syncStatus,
            outbox = outbox,
            chrome = chrome
        )
    }.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), LibraryUiState())

    fun selectFilter(selected: LibraryFilter) {
        filter.value = selected
    }

    fun refresh() {
        viewModelScope.launch { refreshNow() }
    }

    fun dismissBudgetBanner() {
        viewModelScope.launch { dismissBudgetBannerNow() }
    }

    fun addUrl(url: String) {
        viewModelScope.launch { addUrlNow(url) }
    }

    fun addText(text: String, title: String, url: String) {
        viewModelScope.launch { addTextNow(text, title, url) }
    }

    /** Removes a queued add before it reaches the server. */
    fun cancelPendingAdd(outboxId: Long) {
        viewModelScope.launch { cancelPendingAddNow(outboxId) }
    }

    fun setPinned(id: String, pinned: Boolean) {
        viewModelScope.launch { setPinnedNow(id, pinned) }
    }

    fun setRead(id: String, isRead: Boolean) {
        viewModelScope.launch { setReadNow(id, isRead) }
    }

    fun resetProgress(id: String) {
        viewModelScope.launch { resetProgressNow(id) }
    }

    fun retry(id: String) {
        viewModelScope.launch { retryNow(id) }
    }

    fun deleteArticle(id: String) {
        viewModelScope.launch { deleteArticleNow(id) }
    }

    /**
     * Reads the failure detail that the reader shows under the raw text.
     *
     * The stored failure is served first, so a local failure and an already
     * inspected server failure both open without a connection. Server mode falls
     * back to the API and caches the answer for the next offline read.
     */
    suspend fun loadRawResponse(id: String): RawResponseResult {
        val meta = database.articleMetaDao().getById(id)
        if (meta != null && (meta.rawResponse.isNotEmpty() || meta.error.isNotEmpty())) {
            return RawResponseResult.Ready(meta.toRawResponse())
        }
        if (authStore.isLocalMode()) {
            return RawResponseResult.Ready(
                meta?.toRawResponse() ?: RawResponse(id = id, status = "", error = "", raw = "")
            )
        }
        return fetchRemoteRawResponse(id)
    }

    @Suppress("SwallowedException")
    private suspend fun fetchRemoteRawResponse(id: String): RawResponseResult = try {
        val response = safeApiCall { api.getArticleRaw(id) }
        cacheRawResponse(response)
        RawResponseResult.Ready(response)
    } catch (error: ApiError.OfflineError) {
        RawResponseResult.Offline
    } catch (error: ApiError) {
        RawResponseResult.Failed(error.message.orEmpty())
    }

    private suspend fun cacheRawResponse(response: RawResponse) {
        if (response.raw.isEmpty() && response.error.isEmpty()) return
        database.articleMetaDao().updateRawResponse(
            id = response.id,
            error = response.error,
            rawResponse = truncateRawResponse(response.raw)
        )
    }

    internal suspend fun refreshNow() {
        if (refreshing.value) return
        refreshing.value = true
        try {
            syncEngine.sync()
        } finally {
            refreshing.value = false
        }
    }

    internal suspend fun dismissBudgetBannerNow() {
        val syncState = database.syncStateDao().get()
        val status = budgetStatus(syncState)
        dismissal.value = BannerDismissal(day = utcDay(), atRemaining = status.remaining)
    }

    internal suspend fun addUrlNow(url: String) {
        val trimmed = url.trim()
        if (trimmed.isNotEmpty()) articles.addByUrl(trimmed)
    }

    internal suspend fun addTextNow(text: String, title: String, url: String) {
        val body = text.trim()
        if (body.isEmpty()) return
        articles.addText(text = body, title = title.trim(), url = url.trim())
    }

    internal suspend fun cancelPendingAddNow(outboxId: Long) = articles.cancelPendingAdd(outboxId)

    internal suspend fun setPinnedNow(id: String, pinned: Boolean) = articles.setPinned(id, pinned)

    internal suspend fun setReadNow(id: String, isRead: Boolean) = articles.setRead(id, isRead)

    internal suspend fun resetProgressNow(id: String) = articles.resetProgress(id)

    internal suspend fun retryNow(id: String) = articles.retry(id)

    internal suspend fun deleteArticleNow(id: String) = articles.delete(id)

    private fun budgetStatus(syncState: SyncStateEntity?): MarkdownBudgetStatus = markdownBudgetStatus(
        budget = syncState?.markdownBudget,
        threshold = syncState?.settings?.markdownWarnThreshold ?: SettingsDefaults.MARKDOWN_WARN_THRESHOLD
    )

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}

internal data class LibraryChrome(
    val filter: LibraryFilter,
    val dismissal: BannerDismissal?,
    val refreshing: Boolean
)

internal data class LibraryData(
    val articles: List<ArticleMeta>,
    val progress: List<ProgressEntity>,
    val cachedIds: Set<String>
)

/**
 * Projects the database snapshot into the screen state.
 *
 * The list keeps the newest article first within each sorting group because the
 * DAO already orders by creation time descending and the sort is stable. Queued
 * adds are projected from the outbox, so the library can show them before the
 * server assigns an article id.
 */
internal fun buildLibraryState(
    articles: List<ArticleMeta>,
    progress: List<ProgressEntity>,
    cachedIds: Set<String>,
    syncState: SyncStateEntity?,
    syncStatus: SyncStatus,
    outbox: List<OutboxEntity>,
    chrome: LibraryChrome
): LibraryUiState {
    val readIds = progress.filter { it.isRead }.map { it.articleId }.toSet()
    val positionById = progress.associate { it.articleId to it.position }
    val sorted = sortLibrary(articles, readIds)
    val hasDiscussions = articles.any(::isDiscussion)
    val effectiveFilter = if (hasDiscussions) chrome.filter else LibraryFilter.ALL
    val items = filterLibrary(sorted, effectiveFilter).map { article ->
        val progressPercent = positionById[article.id]?.let { position ->
            readingProgressPercent(position = position, tokenCount = article.tokenCount)
        } ?: 0
        val isCachedOffline = article.id in cachedIds
        LibraryItem(
            article = article,
            isRead = article.id in readIds,
            progressPercent = progressPercent,
            isCachedOffline = isCachedOffline,
            canReadRaw = isCachedOffline && article.status in RawReadableStatuses
        )
    }
    val pendingItems = if (effectiveFilter == LibraryFilter.DISCUSSIONS) {
        emptyList()
    } else {
        projectPendingAdds(outbox)
    }
    val threshold = syncState?.settings?.markdownWarnThreshold ?: SettingsDefaults.MARKDOWN_WARN_THRESHOLD
    val budget = markdownBudgetStatus(syncState?.markdownBudget, threshold)
    return LibraryUiState(
        items = items,
        pendingItems = pendingItems,
        totalCount = articles.size,
        filter = effectiveFilter,
        hasDiscussions = hasDiscussions,
        initialLoading = false,
        syncStatus = syncStatus,
        lastSyncedAt = syncState?.lastSyncedAt,
        budget = budget,
        budgetBannerVisible = budgetBannerVisible(budget, chrome.dismissal, utcDay()),
        refreshing = chrome.refreshing
    )
}

/** Queued add rows without an article yet, in enqueue order. */
internal fun projectPendingAdds(entries: List<OutboxEntity>): List<PendingItem> = entries.mapNotNull { entry ->
    when (val payload = runCatching { OutboxPayloads.decode(entry.payloadJson) }.getOrNull()) {
        is OutboxPayload.AddArticle -> PendingItem(
            outboxId = entry.id,
            url = payload.url,
            title = "",
            preview = payload.url
        )
        is OutboxPayload.AddText -> PendingItem(
            outboxId = entry.id,
            url = payload.url,
            title = payload.title,
            preview = payload.text.take(PENDING_PREVIEW_CHARS).trim()
        )
        else -> null
    }
}

/** A dismissal holds until the UTC day changes or the remaining count drops further. */
internal fun budgetBannerVisible(status: MarkdownBudgetStatus, dismissal: BannerDismissal?, day: String): Boolean {
    if (status.level == MarkdownBudgetLevel.HIDDEN) return false
    if (dismissal == null) return true
    return dismissal.day != day || status.remaining < dismissal.atRemaining
}

private fun utcDay(): String = LocalDate.now(ZoneOffset.UTC).toString()

/** Statuses whose cached body is readable before enrichment completes. */
internal val RawReadableStatuses = setOf(
    ArticleStatus.FETCHED,
    ArticleStatus.ENRICHING,
    ArticleStatus.TOPUP_QUEUED,
    ArticleStatus.ENRICH_FAILED
)

/** Projects the stored failure detail into the raw response dialog model. */
private fun ArticleMetaEntity.toRawResponse(): RawResponse = RawResponse(
    id = id,
    status = status,
    error = error,
    raw = rawResponse
)

private const val PENDING_PREVIEW_CHARS = 160

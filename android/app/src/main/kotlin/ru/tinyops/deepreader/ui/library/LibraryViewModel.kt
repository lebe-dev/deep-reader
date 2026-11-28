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
import ru.tinyops.deepreader.core.model.RawResponse
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.safeApiCall
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.ProgressEntity
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.data.sync.SyncStatus
import ru.tinyops.deepreader.data.sync.SyncStatusMonitor
import ru.tinyops.deepreader.ui.components.MarkdownBudgetLevel
import ru.tinyops.deepreader.ui.components.MarkdownBudgetStatus
import ru.tinyops.deepreader.ui.components.markdownBudgetStatus

/** One library row plus its reading state. */
data class LibraryItem(
    val article: ArticleMeta,
    val isRead: Boolean,
    /** Furthest reading position as a percentage in [0, 100]. */
    val progressPercent: Int
)

/** Everything the library screen renders. */
data class LibraryUiState(
    val items: List<LibraryItem> = emptyList(),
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
    private val api: DeepReaderApi
) : ViewModel() {
    private val filter = MutableStateFlow(LibraryFilter.ALL)
    private val dismissal = MutableStateFlow<BannerDismissal?>(null)
    private val refreshing = MutableStateFlow(false)

    private val chrome = combine(filter, dismissal, refreshing) { selected, dismissed, busy ->
        LibraryChrome(selected, dismissed, busy)
    }

    val state: StateFlow<LibraryUiState> = combine(
        articles.articles,
        database.progressDao().observeAll(),
        database.syncStateDao().observe(),
        syncStatusMonitor.status,
        chrome
    ) { rows, progress, syncState, syncStatus, chrome ->
        buildLibraryState(
            articles = rows,
            progress = progress,
            syncState = syncState,
            syncStatus = syncStatus,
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

    /** Fetches the raw failure body; the server keeps it online only. */
    @Suppress("SwallowedException")
    suspend fun loadRawResponse(id: String): RawResponseResult = try {
        RawResponseResult.Ready(safeApiCall { api.getArticleRaw(id) })
    } catch (error: ApiError.OfflineError) {
        RawResponseResult.Offline
    } catch (error: ApiError) {
        RawResponseResult.Failed(error.message.orEmpty())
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

/**
 * Projects the database snapshot into the screen state.
 *
 * The list keeps the newest article first within each sorting group because the
 * DAO already orders by creation time descending and the sort is stable.
 */
internal fun buildLibraryState(
    articles: List<ArticleMeta>,
    progress: List<ProgressEntity>,
    syncState: SyncStateEntity?,
    syncStatus: SyncStatus,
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
        LibraryItem(
            article = article,
            isRead = article.id in readIds,
            progressPercent = progressPercent
        )
    }
    val threshold = syncState?.settings?.markdownWarnThreshold ?: SettingsDefaults.MARKDOWN_WARN_THRESHOLD
    val budget = markdownBudgetStatus(syncState?.markdownBudget, threshold)
    return LibraryUiState(
        items = items,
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

/** A dismissal holds until the UTC day changes or the remaining count drops further. */
internal fun budgetBannerVisible(status: MarkdownBudgetStatus, dismissal: BannerDismissal?, day: String): Boolean {
    if (status.level == MarkdownBudgetLevel.HIDDEN) return false
    if (dismissal == null) return true
    return dismissal.day != day || status.remaining < dismissal.atRemaining
}

private fun utcDay(): String = LocalDate.now(ZoneOffset.UTC).toString()

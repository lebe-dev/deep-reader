package ru.tinyops.deepreader.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import ru.tinyops.deepreader.core.library.LibraryFilter
import ru.tinyops.deepreader.core.library.filterLibrary
import ru.tinyops.deepreader.core.library.isDiscussion
import ru.tinyops.deepreader.core.library.isVideo
import ru.tinyops.deepreader.core.library.readingProgressPercent
import ru.tinyops.deepreader.core.library.sortLibrary
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.MarkdownBudget
import ru.tinyops.deepreader.core.model.RawResponse
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.safeApiCall
import ru.tinyops.deepreader.data.db.ArticleMetaEntity
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.MarkdownUsageEntity
import ru.tinyops.deepreader.data.db.OutboxEntity
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.OutboxPayloads
import ru.tinyops.deepreader.data.db.ProgressEntity
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.db.TranscriptionJobEntity
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.DevicePrefs
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAudioConfigStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.isLocalMode
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.repo.TranscriptionRepository
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.data.sync.SyncStatus
import ru.tinyops.deepreader.data.sync.SyncStatusMonitor
import ru.tinyops.deepreader.data.todayUtcDay
import ru.tinyops.deepreader.data.truncateRawResponse
import ru.tinyops.deepreader.data.work.LocalPipelineScheduler
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryArea
import ru.tinyops.deepreader.telemetry.reportFailure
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
    val searchingTitles: Boolean = false,
    /** The filter group only appears once the library holds a comment thread or a video transcript. */
    val hasDiscussions: Boolean = false,
    /** The library holds at least one video transcript. */
    val hasVideo: Boolean = false,
    /** At least one article is still queued, fetching, or enriching. */
    val hasProcessingArticles: Boolean = false,
    /** Transcription jobs in flight or finished with a failure, newest first. */
    val transcriptionJobs: List<TranscriptionJobEntity> = emptyList(),
    /** A Whisper provider is configured, so a YouTube link can be transcribed. */
    val isAudioConfigured: Boolean = false,
    val initialLoading: Boolean = true,
    val syncStatus: SyncStatus = SyncStatus.Offline,
    val lastSyncedAt: String? = null,
    val budget: MarkdownBudgetStatus = markdownBudgetStatus(null, 0),
    val budgetBannerVisible: Boolean = false,
    /** True while the user-triggered pull-to-refresh runs. */
    val refreshing: Boolean = false,
    /** How the install gets its data; the status line switches on it. */
    val mode: AppMode = AppMode.UNCONFIGURED,
    /** A standalone provider is active, so the pipeline can enrich new articles. */
    val hasActiveLocalProvider: Boolean = true,
    /** An on-device pipeline run is active right now. */
    val localPipelineActive: Boolean = false,
    /** Articles waiting for the on-device pipeline or a connection. */
    val localQueuedCount: Int = 0
)

/** What the local status line says under the library title. */
sealed interface LocalLibraryStatus {
    /** No standalone provider is active; the hint opens the model settings. */
    data object NoProvider : LocalLibraryStatus

    /** Nothing is queued for the on-device pipeline. */
    data object Idle : LocalLibraryStatus

    /** Articles are being processed on the device. */
    data class Processing(val count: Int) : LocalLibraryStatus

    /** Articles wait for the on-device pipeline and a connection. */
    data class Queued(val count: Int) : LocalLibraryStatus
}

/** Outcome of the online-only raw response fetch behind the failure card. */
sealed interface RawResponseResult {
    data class Ready(val response: RawResponse) : RawResponseResult

    data object Offline : RawResponseResult

    data class Failed(val message: String) : RawResponseResult
}

/** A dismissed budget banner, sticky for the rest of the UTC day. */
data class BannerDismissal(val day: String, val atRemaining: Int)

/** One-shot UI events from the library view model. */
sealed interface LibraryEvent {
    data object ScrollToTop : LibraryEvent
}

/**
 * The article library.
 *
 * Room is the source of truth for the list; every action writes locally first
 * and lands in the outbox, so the screen stays usable offline. Pull-to-refresh
 * runs the shared sync engine in server mode and wakes the on-device pipeline in
 * standalone mode; the status strip reads [SyncStatusMonitor] or the local queue.
 */
@Suppress("TooManyFunctions", "LongParameterList")
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val articles: ArticleRepository,
    private val database: DeepReaderDatabase,
    private val syncStatusMonitor: SyncStatusMonitor,
    private val syncEngine: SyncEngine,
    private val api: DeepReaderApi,
    private val authStore: EncryptedAuthStore,
    private val localProviders: LocalLlmProviderStore,
    private val localPipeline: LocalPipelineScheduler,
    private val devicePrefsStore: DevicePrefsStore,
    private val transcriptionRepository: TranscriptionRepository,
    private val audioConfigStore: EncryptedAudioConfigStore,
    private val telemetry: SentryReporter
) : ViewModel() {
    private val filter = MutableStateFlow(LibraryFilter.ALL)
    private val searchQuery = MutableStateFlow("")
    val titleQuery: StateFlow<String> = searchQuery.asStateFlow()
    val recentSearches: Flow<List<String>> = devicePrefsStore.recentLibrarySearches
    private val dismissal = MutableStateFlow<BannerDismissal?>(null)
    private val refreshing = MutableStateFlow(false)
    private val _events = MutableSharedFlow<LibraryEvent>(extraBufferCapacity = 16)

    /** One-shot UI events for the screen, never replayed. */
    val events: Flow<LibraryEvent> = _events.asSharedFlow()

    private val chrome = combine(filter, dismissal, refreshing, searchQuery) { selected, dismissed, busy, query ->
        LibraryChrome(selected, dismissed, busy, query)
    }

    private val library = combine(
        articles.articles,
        database.progressDao().observeAll(),
        articles.observeCachedArticleIds()
    ) { rows, progress, cachedIds -> LibraryData(rows, progress, cachedIds) }

    private val snapshot = combine(
        library,
        database.syncStateDao().observe(),
        syncStatusMonitor.status,
        database.outboxDao().observeAll(),
        chrome
    ) { data, syncState, syncStatus, outbox, chrome ->
        LibrarySnapshot(
            articles = data.articles,
            progress = data.progress,
            cachedIds = data.cachedIds,
            syncState = syncState,
            syncStatus = syncStatus,
            outbox = outbox,
            chrome = chrome
        )
    }

    private val local = combine(
        authStore.mode,
        localProviders.observeAll(),
        localPipeline.isPipelineRunning,
        database.articleMetaDao().observePendingWorkCount(),
        devicePrefsStore.prefs
    ) { mode, providers, running, pendingCount, prefs ->
        LocalSnapshot(
            mode = mode,
            hasActiveProvider = providers.any { it.isActive },
            pipelineRunning = running,
            queuedCount = pendingCount,
            prefs = prefs
        )
    }

    val state: StateFlow<LibraryUiState> = combine(
        snapshot,
        local,
        database.markdownUsageDao().observe(todayUtcDay()),
        transcriptionRepository.jobs,
        audioConfigStore.config
    ) { snapshot, local, usage, jobs, audioConfig ->
        buildLibraryState(
            snapshot = snapshot,
            local = local,
            markdownUsage = usage,
            transcriptionJobs = jobs,
            isAudioConfigured = audioConfig.isConfigured
        )
    }.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), LibraryUiState())

    fun selectFilter(selected: LibraryFilter) {
        filter.value = selected
    }

    fun setTitleQuery(query: String) {
        searchQuery.value = query
    }

    fun submitTitleSearch(value: String) {
        val query = value.trim()
        if (query.isEmpty()) return
        setTitleQuery(query)
        viewModelScope.launch { devicePrefsStore.recordLibrarySearch(query) }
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

    /** Validates a YouTube link and queues it for on-device transcription. */
    fun addYouTube(url: String) {
        viewModelScope.launch { addYouTubeNow(url) }
    }

    fun cancelTranscription(jobId: String) {
        viewModelScope.launch { cancelTranscriptionNow(jobId) }
    }

    @Suppress("TooGenericExceptionCaught")
    fun retryTranscription(jobId: String) {
        viewModelScope.launch {
            try {
                retryTranscriptionNow(jobId)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                reportFailure(OPERATION_RETRY_TRANSCRIPTION, error)
            }
        }
    }

    fun dismissTranscription(jobId: String) {
        viewModelScope.launch { dismissTranscriptionNow(jobId) }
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
            if (authStore.isLocalMode()) {
                localPipeline.schedulePipeline()
                localPipeline.scheduleTranslation()
            } else {
                syncEngine.sync()
            }
        } finally {
            refreshing.value = false
        }
    }

    /** Silently pulls server updates while articles are still processing. */
    suspend fun syncProcessing() {
        if (authStore.isLocalMode() || refreshing.value) return
        syncEngine.sync()
    }

    internal suspend fun dismissBudgetBannerNow() {
        val status = currentBudgetStatus()
        dismissal.value = BannerDismissal(day = todayUtcDay(), atRemaining = status.remaining)
    }

    internal suspend fun addUrlNow(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        articles.addByUrl(trimmed)
        _events.tryEmit(LibraryEvent.ScrollToTop)
    }

    internal suspend fun addTextNow(text: String, title: String, url: String) {
        val body = text.trim()
        if (body.isEmpty()) return
        articles.addText(text = body, title = title.trim(), url = url.trim())
        _events.tryEmit(LibraryEvent.ScrollToTop)
    }

    internal suspend fun addYouTubeNow(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        transcriptionRepository.enqueue(trimmed).onFailure { error ->
            reportFailure(OPERATION_ENQUEUE_TRANSCRIPTION, error)
        }.onSuccess {
            _events.tryEmit(LibraryEvent.ScrollToTop)
        }
    }

    internal suspend fun cancelPendingAddNow(outboxId: Long) = articles.cancelPendingAdd(outboxId)

    internal suspend fun setPinnedNow(id: String, pinned: Boolean) = articles.setPinned(id, pinned)

    internal suspend fun setReadNow(id: String, isRead: Boolean) = articles.setRead(id, isRead)

    internal suspend fun resetProgressNow(id: String) = articles.resetProgress(id)

    internal suspend fun retryNow(id: String) = articles.retry(id)

    internal suspend fun deleteArticleNow(id: String) = articles.delete(id)

    internal suspend fun cancelTranscriptionNow(jobId: String) = transcriptionRepository.cancel(jobId)

    internal suspend fun retryTranscriptionNow(jobId: String) = transcriptionRepository.retry(jobId)

    internal suspend fun dismissTranscriptionNow(jobId: String) = transcriptionRepository.dismiss(jobId)

    private suspend fun currentBudgetStatus(): MarkdownBudgetStatus {
        val syncState = database.syncStateDao().get()
        val threshold = syncState?.settings?.markdownWarnThreshold ?: SettingsDefaults.MARKDOWN_WARN_THRESHOLD
        val budget = if (authStore.isLocalMode()) {
            localMarkdownBudget(devicePrefsStore.current(), markdownUnitsUsed())
        } else {
            syncState?.markdownBudget
        }
        return markdownBudgetStatus(budget, threshold)
    }

    private suspend fun markdownUnitsUsed(): Int = database.markdownUsageDao().get(todayUtcDay())?.unitsUsed ?: 0

    /** A failed queue write is invisible on screen, so it must at least reach the log and Sentry. */
    private fun reportFailure(operation: String, error: Throwable) {
        telemetry.reportFailure(TAG, TelemetryArea.AUDIO, operation, error)
    }

    private companion object {
        const val TAG = "Library"
        const val STOP_TIMEOUT_MS = 5_000L
        const val OPERATION_ENQUEUE_TRANSCRIPTION = "enqueue_transcription"
        const val OPERATION_RETRY_TRANSCRIPTION = "retry_transcription"
    }
}

internal data class LibraryChrome(
    val filter: LibraryFilter,
    val dismissal: BannerDismissal?,
    val refreshing: Boolean,
    val titleQuery: String
)

internal data class LibraryData(
    val articles: List<ArticleMeta>,
    val progress: List<ProgressEntity>,
    val cachedIds: Set<String>
)

/** The data snapshot the library projects into rows. */
internal data class LibrarySnapshot(
    val articles: List<ArticleMeta>,
    val progress: List<ProgressEntity>,
    val cachedIds: Set<String>,
    val syncState: SyncStateEntity?,
    val syncStatus: SyncStatus,
    val outbox: List<OutboxEntity>,
    val chrome: LibraryChrome
)

/** The standalone state of the install, read from Room and the device preferences. */
internal data class LocalSnapshot(
    val mode: AppMode = AppMode.UNCONFIGURED,
    val hasActiveProvider: Boolean = true,
    val pipelineRunning: Boolean = false,
    val queuedCount: Int = 0,
    val prefs: DevicePrefs = DevicePrefs()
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
    snapshot: LibrarySnapshot,
    local: LocalSnapshot,
    markdownUsage: MarkdownUsageEntity?,
    transcriptionJobs: List<TranscriptionJobEntity> = emptyList(),
    isAudioConfigured: Boolean = false
): LibraryUiState {
    val readIds = snapshot.progress.filter { it.isRead }.map { it.articleId }.toSet()
    val positionById = snapshot.progress.associate { it.articleId to it.position }
    val sorted = sortLibrary(snapshot.articles, readIds)
    val hasDiscussions = snapshot.articles.any(::isDiscussion)
    val hasVideo = snapshot.articles.any(::isVideo)
    val hasProcessingArticles = snapshot.articles.any { it.status in ProcessingStatuses }
    val effectiveFilter = effectiveLibraryFilter(snapshot.chrome.filter, hasDiscussions, hasVideo)
    val searchingTitles = snapshot.chrome.titleQuery.isNotBlank()
    val items = filterLibrary(sorted, effectiveFilter, snapshot.chrome.titleQuery).map { article ->
        val progressPercent = positionById[article.id]?.let { position ->
            readingProgressPercent(position = position, tokenCount = article.tokenCount)
        } ?: 0
        val isCachedOffline = article.id in snapshot.cachedIds
        LibraryItem(
            article = article,
            isRead = article.id in readIds,
            progressPercent = progressPercent,
            isCachedOffline = isCachedOffline,
            canReadRaw = isCachedOffline && article.status in RawReadableStatuses
        )
    }
    val pendingItems = if (
        !searchingTitles && (effectiveFilter == LibraryFilter.ALL || effectiveFilter == LibraryFilter.ARTICLES)
    ) {
        projectPendingAdds(snapshot.outbox)
    } else {
        emptyList()
    }
    val visibleTranscriptionJobs = if (
        !searchingTitles && (effectiveFilter == LibraryFilter.ALL || effectiveFilter == LibraryFilter.VIDEOS)
    ) {
        transcriptionJobs
    } else {
        emptyList()
    }
    val threshold = snapshot.syncState?.settings?.markdownWarnThreshold ?: SettingsDefaults.MARKDOWN_WARN_THRESHOLD
    val budget = markdownBudgetStatus(budgetSnapshot(snapshot.syncState, local, markdownUsage), threshold)
    return LibraryUiState(
        items = items,
        pendingItems = pendingItems,
        totalCount = snapshot.articles.size,
        filter = effectiveFilter,
        searchingTitles = searchingTitles,
        hasDiscussions = hasDiscussions,
        hasVideo = hasVideo,
        hasProcessingArticles = hasProcessingArticles,
        transcriptionJobs = visibleTranscriptionJobs,
        isAudioConfigured = isAudioConfigured,
        initialLoading = false,
        syncStatus = snapshot.syncStatus,
        lastSyncedAt = snapshot.syncState?.lastSyncedAt,
        budget = budget,
        budgetBannerVisible = budgetBannerVisible(budget, snapshot.chrome.dismissal, todayUtcDay()),
        refreshing = snapshot.chrome.refreshing,
        mode = local.mode,
        hasActiveLocalProvider = local.hasActiveProvider,
        localPipelineActive = local.pipelineRunning,
        localQueuedCount = local.queuedCount
    )
}

/**
 * Resets a filter whose content type no longer exists, so removing the last
 * discussion or video item never leaves the list stuck on an empty tab.
 */
internal fun effectiveLibraryFilter(
    selected: LibraryFilter,
    hasDiscussions: Boolean,
    hasVideo: Boolean
): LibraryFilter = when (selected) {
    LibraryFilter.DISCUSSIONS -> if (hasDiscussions) selected else LibraryFilter.ALL
    LibraryFilter.VIDEOS -> if (hasVideo) selected else LibraryFilter.ALL
    else -> selected
}

/** The filter tabs offered by the filter group, in display order. */
internal fun availableLibraryFilters(hasDiscussions: Boolean, hasVideo: Boolean): List<LibraryFilter> = buildList {
    add(LibraryFilter.ALL)
    add(LibraryFilter.ARTICLES)
    if (hasDiscussions) add(LibraryFilter.DISCUSSIONS)
    if (hasVideo) add(LibraryFilter.VIDEOS)
}

/** The server budget in server mode and the Room counter in standalone mode. */
private fun budgetSnapshot(
    syncState: SyncStateEntity?,
    local: LocalSnapshot,
    markdownUsage: MarkdownUsageEntity?
): MarkdownBudget? = if (local.mode == AppMode.LOCAL) {
    localMarkdownBudget(local.prefs, markdownUsage?.unitsUsed ?: 0)
} else {
    syncState?.markdownBudget
}

/** Standalone budget built from the device limit and today's used units. */
internal fun localMarkdownBudget(prefs: DevicePrefs, unitsUsed: Int): MarkdownBudget? {
    val limit = prefs.localMarkdownDailyLimit
    if (!prefs.localMarkdownNewEnabled || limit <= 0) return null
    val used = unitsUsed.coerceAtLeast(0)
    val remaining = (limit - used).coerceAtLeast(0)
    return MarkdownBudget(
        enabled = true,
        dailyLimit = limit,
        costPerArticle = 1,
        unitsUsed = used,
        unitsRemaining = remaining,
        articlesRemaining = remaining
    )
}

/** Picks the local status line copy from the standalone state. */
internal fun localLibraryStatus(
    hasActiveProvider: Boolean,
    pipelineRunning: Boolean,
    queuedCount: Int,
    online: Boolean
): LocalLibraryStatus = when {
    !hasActiveProvider -> LocalLibraryStatus.NoProvider
    queuedCount > 0 && (pipelineRunning || online) -> LocalLibraryStatus.Processing(queuedCount)
    queuedCount > 0 -> LocalLibraryStatus.Queued(queuedCount)
    else -> LocalLibraryStatus.Idle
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

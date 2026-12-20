package ru.tinyops.deepreader.ui.reader

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.ReEnrichMode
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.reader.PopoverContent
import ru.tinyops.deepreader.core.reader.resolveClickContent
import ru.tinyops.deepreader.core.vocab.CaptureInput
import ru.tinyops.deepreader.core.vocab.CaptureSession
import ru.tinyops.deepreader.core.vocab.CaptureTarget
import ru.tinyops.deepreader.core.vocab.ManualSaveInput
import ru.tinyops.deepreader.core.vocab.VocabIndex
import ru.tinyops.deepreader.core.vocab.buildLookupEvent
import ru.tinyops.deepreader.core.vocab.buildManualEvent
import ru.tinyops.deepreader.core.vocab.buildVocabIndex
import ru.tinyops.deepreader.core.vocab.emptyVocabIndex
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.ArticleFetchResult
import ru.tinyops.deepreader.data.local.LocalLlmProviderStore
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.DevicePrefs
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.ReaderTheme
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.repo.VocabRepository
import ru.tinyops.deepreader.data.sync.NetworkMonitor
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryArea
import ru.tinyops.deepreader.telemetry.reportFailure

/** What the reader is showing while the cached payload is still missing. */
sealed interface ReaderLoad {
    /** Waiting for the cache or the network. */
    data object Loading : ReaderLoad

    /** The article is readable. */
    data object Ready : ReaderLoad

    /** No cached payload and no connection. */
    data object Offline : ReaderLoad

    /** The server still has to enrich the article. */
    data class Processing(
        val stage: String,
        val coverage: Double,
        val status: String = ""
    ) : ReaderLoad

    /** The payload could not be loaded for another reason. */
    data class Failed(val message: String?) : ReaderLoad

    /** Processing did not finish within the polling window. */
    data object Stalled : ReaderLoad

    /** The server-side pipeline has not delivered a body yet and the device is offline. */
    data class Queued(val status: String) : ReaderLoad
}

/** Non-intrusive strip under the reader header while the body is still raw. */
sealed interface ReaderBanner {
    /** Enrichment is pending; [stage] is the pipeline step, when the server reported one. */
    data class Processing(val stage: String, val queued: Boolean) : ReaderBanner

    /** Enrichment failed; the cached body stays readable and can be retried. */
    data object EnrichFailed : ReaderBanner
}

/** The stored article the screen renders. */
data class ReaderArticle(
    val meta: ArticleMeta? = null,
    val payload: ArticlePayload? = null,
    val progress: Progress? = null,
    val collapsed: Set<Int> = emptySet(),
    val title: String = "",
    /** Comment threads carry a copy control beside every link. */
    val copyLinks: Boolean = false
)

/** What the reader renders. */
data class ReaderUiState(
    val articleId: String,
    val load: ReaderLoad = ReaderLoad.Loading,
    val article: ReaderArticle = ReaderArticle(),
    val appearance: ReaderAppearance = ReaderAppearance(),
    val theme: ReaderTheme = ReaderTheme.LIGHT,
    val items: List<ReaderListItem> = emptyList(),
    val textModels: Map<String, TokenTextModel> = emptyMap(),
    val marks: ReaderMarks = ReaderMarks.EMPTY,
    /** Set while the cached body is readable but enrichment has not finished. */
    val banner: ReaderBanner? = null,
    val online: Boolean = true,
    /** How the install gets its data, which hides server-only actions. */
    val mode: AppMode = AppMode.UNCONFIGURED,
    /** A standalone provider is active, so enrichment can run on the device. */
    val hasActiveLocalProvider: Boolean = true
)

/**
 * Loads one article from Room, flattening it into reading rows off the main
 * thread whenever the payload, the fold state, the vocabulary, or the marks
 * change.
 *
 * It also owns the interactive reading experience: word and phrase selection,
 * passive lookup capture, manual saves, debounced progress, and the processing
 * poll that keeps a re-enrichment moving.
 */
@Suppress("TooManyFunctions", "LongParameterList")
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ReaderViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val articleRepository: ArticleRepository,
    private val vocabRepository: VocabRepository,
    private val settingsRepository: SettingsRepository,
    private val devicePrefsStore: DevicePrefsStore,
    private val networkMonitor: NetworkMonitor,
    private val syncEngine: SyncEngine,
    authStore: EncryptedAuthStore,
    localProviders: LocalLlmProviderStore,
    private val telemetry: SentryReporter
) : ViewModel() {
    private val articleId: String = checkNotNull(savedStateHandle.get<String>(ARTICLE_ID_ARG))

    private val loadStatus = MutableStateFlow<ReaderLoad>(ReaderLoad.Loading)
    private val payloadReadAttempt = MutableStateFlow(0)
    private val palette = MutableStateFlow(ReaderPalette.LIGHT)
    private val interaction = MutableStateFlow(InteractionState())
    private val captureSession = CaptureSession()

    /** Click-resolution structures of the current payload, built off the main thread. */
    private val tapMaps = ReaderTapMapsCache()
    private val marksCache = ReaderMarksCache()

    /** One instance for the assist-off case, so caches keyed by identity keep hitting. */
    private val noVocabIndex = emptyVocabIndex()

    /** The vocabulary matcher, rebuilt off the main thread whenever the cache changes. */
    private val vocabIndex: StateFlow<VocabIndex> = vocabRepository.entries
        .mapLatest { entries -> withContext(Dispatchers.Default) { buildVocabIndex(entries) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyVocabIndex())

    private val content: StateFlow<ContentSnapshot> = combine(
        articleRepository.observeArticle(articleId),
        payloadReadAttempt.flatMapLatest {
            articleRepository.observePayload(articleId).catch { error ->
                if (error !is Exception || error is CancellationException) throw error
                reportLoadFailure(error)
                loadStatus.value = ReaderLoad.Failed(error.message)
                emit(null)
            }
        },
        articleRepository.observeProgress(articleId),
        articleRepository.observeCollapsed(articleId).map { it?.collapsed?.toSet().orEmpty() },
        vocabIndex
    ) { meta, payload, progress, collapsed, vocab ->
        ContentSnapshot(meta, payload, progress, collapsed, vocab)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = ContentSnapshot(null, null, null, emptySet(), emptyVocabIndex())
    )

    private val appearance: StateFlow<AppearanceSnapshot> = combine(
        devicePrefsStore.prefs,
        settingsRepository.settings
    ) { prefs, settings -> AppearanceSnapshot(prefs, settings) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = AppearanceSnapshot(DevicePrefs(), null)
        )

    /** Operation mode and local provider presence, refreshed on every store change. */
    private val account: StateFlow<AccountSnapshot> = combine(
        authStore.mode,
        localProviders.observeAll()
    ) { mode, providers -> AccountSnapshot(mode = mode, hasActiveLocalProvider = providers.any { it.isActive }) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = AccountSnapshot(AppMode.UNCONFIGURED, hasActiveLocalProvider = true)
        )

    private val runtime = combine(networkMonitor.isOnline, account) { online, account ->
        RuntimeSnapshot(online = online, account = account)
    }

    val state: StateFlow<ReaderUiState> = combine(
        content,
        appearance,
        palette,
        loadStatus,
        runtime
    ) { content, appearance, palette, load, runtime ->
        Draft(content = content, appearance = appearance, palette = palette, load = load, runtime = runtime)
    }
        .mapLatest { draft -> build(draft) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = ReaderUiState(articleId = articleId)
        )

    val overlays: StateFlow<ReaderOverlays> = combine(
        interaction,
        content,
        appearance,
        runtime
    ) { interaction, content, appearance, runtime ->
        OverlayDraft(interaction, content, appearance, runtime)
    }
        .map { draft -> buildOverlays(draft) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = ReaderOverlays()
        )

    private var pollJob: Job? = null
    private var progressJob: Job? = null
    private val collapseMutex = Mutex()
    private var furthestSeen = 0
    private var pendingFurthest: Int? = null

    @Volatile
    private var cachedFlatten: CachedFlatten? = null

    init {
        captureSession.reset()
        viewModelScope.launch { loadArticle() }
        viewModelScope.launch {
            networkMonitor.isOnline.drop(1).collect { online -> if (online) loadArticle() }
        }
    }

    /** Applies the theme colors the text models are built with. */
    fun setPalette(value: ReaderPalette) {
        if (palette.value != value) palette.value = value
    }

    /** Updates the active reader theme. */
    fun setTheme(theme: ReaderTheme) {
        viewModelScope.launch { devicePrefsStore.setReaderTheme(theme) }
    }

    /** Retries a failed or offline load. */
    fun retry() {
        payloadReadAttempt.update { it + 1 }
        viewModelScope.launch { loadArticle() }
    }

    /** Folds or unfolds one comment branch and queues the new set. */
    fun toggleCollapsed(foldKey: Int) {
        viewModelScope.launch {
            collapseMutex.withLock {
                val collapsed = articleRepository.cachedCollapsedBranches(articleId).toMutableSet()
                if (!collapsed.remove(foldKey)) collapsed.add(foldKey)
                articleRepository.setCollapsed(articleId, collapsed.toList())
            }
        }
    }

    fun markRead(isRead: Boolean) {
        furthestSeen = 0
        cancelProgress()
        viewModelScope.launch { articleRepository.setRead(articleId, isRead) }
    }

    fun resetProgress() {
        furthestSeen = 0
        cancelProgress()
        viewModelScope.launch { articleRepository.resetProgress(articleId) }
    }

    /** Queues a failed enrichment retry while the cached body stays readable. */
    fun retryEnrichment() {
        viewModelScope.launch {
            articleRepository.retry(articleId)
            startPolling()
        }
    }

    /**
     * Queues a re-enrichment and follows it with the processing poll.
     *
     * A standalone install without an active provider cannot enrich, so the
     * request is ignored there. A full re-run needs the network in server mode;
     * a top-up is queued in the outbox like any other offline write.
     */
    fun reEnrich(mode: String) {
        val account = account.value
        if (account.mode == AppMode.LOCAL && !account.hasActiveLocalProvider) return
        if (mode == ReEnrichMode.FULL && !networkMonitor.isOnline.value && account.mode != AppMode.LOCAL) return
        interaction.value = InteractionState()
        cancelProgress()
        viewModelScope.launch {
            articleRepository.reEnrich(articleId, mode)
            loadStatus.value = ReaderLoad.Processing(stage = "", coverage = 0.0)
            startPolling()
        }
    }

    /** Deletes the article locally and on the server, then leaves the reader. */
    fun delete(onDeleted: () -> Unit) {
        pollJob?.cancel()
        pollJob = null
        cancelProgress()
        viewModelScope.launch {
            articleRepository.delete(articleId)
            onDeleted()
        }
    }

    /**
     * Handles a short tap on a token.
     *
     * In phrase-selection mode the tap names the other end of the phrase and
     * saves it; tapping the anchor again cancels. Otherwise the token resolves
     * through the enrichment and vocabulary precedence, and a plain token
     * dismisses the open popover or sentence menu.
     */
    fun onTokenTap(tokenIndex: Int) {
        val current = interaction.value
        val anchor = current.phraseAnchor
        if (anchor != null) {
            interaction.value = current.copy(phraseAnchor = null, menu = null, sheet = null)
            if (anchor == tokenIndex) return
            val start = minOf(anchor, tokenIndex)
            val end = maxOf(anchor, tokenIndex)
            if (end - start + 1 > MAX_MANUAL_PHRASE_TOKENS) return
            val existingSeen = content.value.payload?.let { payload ->
                resolvePopover(payload, activeVocabIndex(), start, end, tapMaps.of(payload))?.content?.seenCountOrNull()
            }
            interaction.value = interaction.value.copy(selection = TokenSelection(start, end, seenCount = existingSeen))
            viewModelScope.launch { saveTerm(LookupKind.PHRASE, start, end) }
            return
        }

        val payload = content.value.payload ?: return
        val index = activeVocabIndex()
        val resolved = resolveSelection(payload, index, tokenIndex)
        if (resolved == null) {
            dismissTransientOverlays()
            return
        }
        val range = resolved.tokenRange()
        interaction.value = interaction.value.copy(
            selection = TokenSelection(range.first, range.last, seenCount = resolved.seenCountOrNull()),
            menu = null,
            sheet = null
        )
        capture(resolved, payload)
    }

    /** Opens the sentence menu for a long-pressed token; suppressed while picking a phrase. */
    fun onTokenLongPress(tokenIndex: Int) {
        if (interaction.value.phraseAnchor != null) return
        val payload = content.value.payload ?: return
        val maps = tapMaps.of(payload)
        val menu = buildReaderSentenceMenu(payload, activeVocabIndex(), tokenIndex, maps.byteToCharIndex) ?: return
        interaction.value = interaction.value.copy(selection = null, menu = menu, sheet = null)
    }

    fun dismissPopover() {
        interaction.value = interaction.value.copy(selection = null)
    }

    fun dismissMenu() {
        interaction.value = interaction.value.copy(menu = null)
    }

    /** Closes any anchored popover or sentence menu (e.g. on scroll or background tap). */
    fun dismissTransientOverlays() {
        val current = interaction.value
        if (current.selection != null || current.menu != null) {
            interaction.value = current.copy(selection = null, menu = null)
        }
    }

    fun dismissSheet() {
        interaction.value = interaction.value.copy(sheet = null)
    }

    fun cancelPhraseSelection() {
        interaction.value = interaction.value.copy(phraseAnchor = null)
    }

    /** Saves the word of the open menu. */
    fun saveMenuWord() {
        val menu = interaction.value.menu ?: return
        interaction.value = interaction.value.copy(menu = null)
        viewModelScope.launch { saveTerm(LookupKind.WORD, menu.tokenIndex, menu.tokenIndex) }
    }

    /** Starts picking the other end of a phrase that begins at the menu's token. */
    fun startPhraseSelection() {
        val menu = interaction.value.menu ?: return
        interaction.value = interaction.value.copy(menu = null, phraseAnchor = menu.tokenIndex)
    }

    /** Opens the sentence sheet for the open menu. */
    fun openSheetFromMenu() {
        val menu = interaction.value.menu ?: return
        if (!menu.hasTranslation) return
        interaction.value = interaction.value.copy(
            menu = null,
            sheet = ReaderSentenceSheet(menu.original, menu.translation)
        )
    }

    /**
     * Advances the furthest reading position and writes it after the debounce.
     *
     * Only forward movement is stored, so scrolling back never rewinds the
     * position.
     */
    fun reportProgress(tokenIndex: Int) {
        if (content.value.payload == null) return
        val stored = content.value.progress?.position ?: 0
        if (furthestSeen < stored) furthestSeen = stored
        val highWater = maxOf(furthestSeen, pendingFurthest ?: 0)
        if (tokenIndex <= highWater) return
        pendingFurthest = tokenIndex
        progressJob?.cancel()
        progressJob = viewModelScope.launch {
            delay(PROGRESS_DEBOUNCE_MS)
            val target = pendingFurthest ?: return@launch
            val isRead = content.value.progress?.isRead ?: false
            articleRepository.saveProgress(articleId, target, isRead)
            furthestSeen = maxOf(furthestSeen, target)
            if (pendingFurthest == target) pendingFurthest = null
        }
    }

    /** Flushes any pending progress write immediately, called when leaving the reader. */
    fun flushProgress() {
        val target = pendingFurthest ?: return
        progressJob?.cancel()
        progressJob = null
        pendingFurthest = null
        val isRead = content.value.progress?.isRead ?: false
        viewModelScope.launch(NonCancellable) {
            articleRepository.saveProgress(articleId, target, isRead)
            furthestSeen = maxOf(furthestSeen, target)
        }
    }

    /** Drops a pending progress write without persisting it. */
    fun cancelProgress() {
        progressJob?.cancel()
        progressJob = null
        pendingFurthest = null
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun loadArticle() {
        try {
            if (syncEngine.isReEnrichPending(articleId)) {
                loadStatus.value = ReaderLoad.Processing(stage = "", coverage = 0.0)
                startPolling()
                return
            }
            val cached = articleRepository.cachedPayload(articleId)
            if (cached != null) {
                loadStatus.value = ReaderLoad.Ready
                pollWhileProcessing(cached)
                return
            }
            if (!networkMonitor.isOnline.value) {
                loadStatus.value = offlineLoad(articleRepository.article(articleId)?.status)
                return
            }
            loadStatus.value = ReaderLoad.Loading
            when (val result = articleRepository.refreshPayload(articleId)) {
                is ArticleFetchResult.Ready -> loadStatus.value = ReaderLoad.Ready
                is ArticleFetchResult.Processing -> {
                    loadStatus.value = result.payload.processing()
                    startPolling()
                }
            }
        } catch (error: ApiError.OfflineError) {
            loadStatus.value = ReaderLoad.Offline
        } catch (error: ApiError) {
            reportLoadFailure(error)
            loadStatus.value = ReaderLoad.Failed(error.message)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            reportLoadFailure(error)
            loadStatus.value = ReaderLoad.Failed(error.message)
        }
    }

    /** Records a load that failed for a reason other than being offline. */
    private fun reportLoadFailure(error: Throwable) {
        telemetry.reportFailure(TAG, TelemetryArea.READER, OPERATION_LOAD_ARTICLE, error)
    }

    /** Keeps the processing screen live when the cache is readable but stale. */
    private suspend fun pollWhileProcessing(cached: ArticlePayload) {
        val status = articleRepository.article(articleId)?.status ?: cached.status
        if (status in PROCESSING_STATUSES) startPolling()
    }

    /**
     * Polls the article until it is enriched.
     *
     * A re-enrichment still queued in the outbox keeps the current payload, so
     * the poll skips its tick without counting it against the stall budget.
     */
    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = viewModelScope.launch {
            var attempts = 0
            while (isActive) {
                delay(POLL_INTERVAL_MS)
                when (pollTick()) {
                    PollOutcome.READY -> return@launch
                    PollOutcome.SKIPPED -> continue
                    PollOutcome.KEEP_POLLING -> {
                        attempts++
                        if (attempts >= POLL_MAX_ATTEMPTS) {
                            loadStatus.value = ReaderLoad.Stalled
                            return@launch
                        }
                    }
                }
            }
        }
    }

    /** One poll tick: ready stops polling, skipped does not consume an attempt. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun pollTick(): PollOutcome {
        if (!networkMonitor.isOnline.value) return PollOutcome.SKIPPED
        if (syncEngine.isReEnrichPending(articleId)) return PollOutcome.SKIPPED
        return try {
            when (val result = articleRepository.refreshPayload(articleId, noStore = true)) {
                is ArticleFetchResult.Ready -> {
                    loadStatus.value = ReaderLoad.Ready
                    PollOutcome.READY
                }

                is ArticleFetchResult.Processing -> {
                    loadStatus.value = result.payload.processing()
                    PollOutcome.KEEP_POLLING
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: ApiError.OfflineError) {
            PollOutcome.SKIPPED
        } catch (_: ApiError) {
            // Transient server errors are expected while polling.
            PollOutcome.KEEP_POLLING
        } catch (_: Exception) {
            PollOutcome.KEEP_POLLING
        }
    }

    private enum class PollOutcome { READY, KEEP_POLLING, SKIPPED }

    private fun ArticlePayload.processing(): ReaderLoad.Processing =
        ReaderLoad.Processing(stage = progressStage, coverage = enrichmentCoverage, status = status)

    /** A missing body with a queued article waits for the server instead of failing as offline. */
    private fun offlineLoad(status: String?): ReaderLoad =
        if (status in PROCESSING_STATUSES) ReaderLoad.Queued(status.orEmpty()) else ReaderLoad.Offline

    /**
     * The raw reading banner: pending enrichment for a readable body, or the
     * failure notice that keeps the raw text on screen with a retry.
     */
    private fun readerBanner(payload: ArticlePayload, meta: ArticleMeta?, online: Boolean): ReaderBanner? {
        val status = meta?.status ?: payload.status
        if (status == ArticleStatus.ENRICHED && payload.enrichment != null) return null
        if (status == ArticleStatus.ENRICH_FAILED || payload.status == ArticleStatus.ENRICH_FAILED) {
            return ReaderBanner.EnrichFailed
        }
        val stage = payload.progressStage.ifBlank { meta?.progressStage.orEmpty() }
        return ReaderBanner.Processing(stage = stage, queued = !online)
    }

    private fun activeVocabIndex(): VocabIndex =
        if (appearance.value.settings?.vocabAssist == false) noVocabIndex else vocabIndex.value

    private fun resolveSelection(payload: ArticlePayload, index: VocabIndex, tokenIndex: Int): PopoverContent? {
        val maps = tapMaps.of(payload)
        return resolveClickContent(
            tokenIndex = tokenIndex,
            tokens = payload.tokens,
            originalText = payload.originalText,
            difficultWordMap = maps.difficultWords,
            phraseMap = maps.phrases,
            vocab = vocabLookupOf(index),
            byteToCharIndex = maps.byteToCharIndex
        )
    }

    /** Records a lookup the user actually saw, fire and forget. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun capture(resolved: PopoverContent, payload: ArticlePayload) {
        viewModelScope.launch {
            val target = when (resolved) {
                is PopoverContent.Word -> CaptureTarget.Word(
                    tokenIndex = resolved.tokenIndex,
                    surface = resolved.original,
                    translation = resolved.translation,
                    cefrLevel = resolved.cefrLevel.ifBlank { null }
                )

                is PopoverContent.Phrase -> CaptureTarget.Phrase(
                    startIndex = resolved.startIndex,
                    endIndex = resolved.endIndex,
                    surface = resolved.original,
                    translation = resolved.translationOrDefinition,
                    phraseType = resolved.phraseType.ifBlank { null }
                )
            }
            val input = CaptureInput(
                articleId = articleId,
                articleTitle = payload.title.ifBlank { content.value.meta?.title.orEmpty() },
                target = target,
                tokens = payload.tokens,
                originalText = payload.originalText,
                enrichment = payload.enrichment ?: Enrichment(),
                targetLang = targetLanguage()
            )
            val event = buildLookupEvent(input) ?: return@launch
            if (!captureSession.tryClaim(event)) return@launch
            try {
                vocabRepository.recordLookup(event)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                captureSession.release(event)
            }
        }
    }

    /** Saves a word or phrase the user picked by hand, translating it later when unknown. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun saveTerm(kind: String, startIndex: Int, endIndex: Int) {
        val payload = content.value.payload ?: return
        val input = ManualSaveInput(
            articleId = articleId,
            articleTitle = payload.title.ifBlank { content.value.meta?.title.orEmpty() },
            kind = kind,
            startIndex = startIndex,
            endIndex = endIndex,
            tokens = payload.tokens,
            originalText = payload.originalText,
            enrichment = payload.enrichment ?: Enrichment(),
            targetLang = targetLanguage()
        )
        val event = buildManualEvent(input) ?: return
        if (!captureSession.tryClaim(event)) return
        try {
            vocabRepository.saveManualTerm(event)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            captureSession.release(event)
        }
    }

    private fun targetLanguage(): String = appearance.value.settings?.targetLanguage ?: SettingsDefaults.TARGET_LANGUAGE

    private suspend fun build(draft: Draft): ReaderUiState {
        val snapshot = draft.content
        val loaded = appearanceOf(draft.appearance)
        val payload = snapshot.payload
        val meta = snapshot.meta
        // A ready status without a body would render an empty screen, so keep
        // loading until the cached payload actually reaches the flow.
        val load = when {
            payload != null -> ReaderLoad.Ready
            draft.load is ReaderLoad.Ready -> ReaderLoad.Loading
            else -> draft.load
        }
        val title = payload?.title?.takeIf { it.isNotBlank() } ?: meta?.title.orEmpty()
        val sourceType = payload?.sourceType ?: meta?.sourceType ?: SourceType.ARTICLE
        val copyLinks = sourceType == SourceType.COMMENTS
        val article = ReaderArticle(
            meta = meta,
            payload = payload,
            progress = snapshot.progress,
            collapsed = snapshot.collapsed,
            title = title,
            copyLinks = copyLinks
        )
        if (payload == null) {
            return ReaderUiState(
                articleId = articleId,
                load = load,
                article = article,
                appearance = loaded,
                theme = draft.appearance.prefs.readerTheme,
                online = draft.runtime.online,
                mode = draft.runtime.account.mode,
                hasActiveLocalProvider = draft.runtime.account.hasActiveLocalProvider
            )
        }

        val flattenKey = FlattenKey(
            payload = payload,
            meta = meta,
            collapsed = snapshot.collapsed,
            isRead = snapshot.progress?.isRead ?: false,
            vocabIndex = if (loaded.vocabAssist) snapshot.vocabIndex else noVocabIndex,
            palette = draft.palette,
            copyLinks = copyLinks
        )
        val existing = cachedFlatten
        val flattened = if (existing != null && existing.key == flattenKey) {
            existing.result
        } else {
            withContext(Dispatchers.Default) {
                flatten(draft, payload, loaded, article, copyLinks)
            }.also { result -> cachedFlatten = CachedFlatten(flattenKey, result) }
        }
        return ReaderUiState(
            articleId = articleId,
            load = load,
            article = article,
            appearance = loaded,
            theme = draft.appearance.prefs.readerTheme,
            items = flattened.items,
            textModels = flattened.models,
            marks = flattened.marks,
            banner = readerBanner(payload, meta, online = draft.runtime.online),
            online = draft.runtime.online,
            mode = draft.runtime.account.mode,
            hasActiveLocalProvider = draft.runtime.account.hasActiveLocalProvider
        )
    }

    private fun flatten(
        draft: Draft,
        payload: ArticlePayload,
        loaded: ReaderAppearance,
        article: ReaderArticle,
        copyLinks: Boolean
    ): Flattened {
        val meta = article.meta
        val enriched = payload.status == ArticleStatus.ENRICHED || payload.enrichment != null
        val coverage = if (enriched) {
            payload.enrichmentCoverage.takeIf { it > 0.0 } ?: meta?.enrichmentCoverage?.takeIf { it > 0.0 }
        } else {
            null
        }
        val header = ReaderHeader(
            title = article.title,
            author = payload.author.ifBlank { meta?.author.orEmpty() },
            sourceDomain = meta?.sourceDomain.orEmpty(),
            sourceUrl = meta?.sourceUrl.orEmpty(),
            publicUrl = meta?.publicUrl.orEmpty(),
            coverage = coverage,
            model = payload.llmModel.ifBlank { meta?.llmModel.orEmpty() },
            isRead = article.progress?.isRead ?: false
        )
        val input = ReaderFlattenInput(
            header = header,
            content = ReaderContent(
                tokens = payload.tokens,
                originalText = payload.originalText,
                contentFormat = payload.contentFormat,
                sourceType = payload.sourceType
            ),
            summary = payload.summary.ifBlank { meta?.summary.orEmpty() },
            glossary = payload.enrichment?.glossary.orEmpty(),
            collapsed = article.collapsed,
            showEndActions = true
        )

        val vocabIndex = if (loaded.vocabAssist) draft.content.vocabIndex else noVocabIndex
        // Prebuild the tap structures once per payload while already off the main thread.
        tapMaps.of(payload)
        val marks = marksCache.of(payload, vocabIndex)
        val items = flattenReader(input)
        val styles = TokenTextStyles.of(draft.palette)
        val models = buildTokenTextModels(items, marks, styles, copyLinks)
        return Flattened(items = items, models = models, marks = marks)
    }

    private fun buildOverlays(draft: OverlayDraft): ReaderOverlays {
        val payload = draft.content.payload ?: return ReaderOverlays()
        val assist = draft.appearance.settings?.vocabAssist ?: true
        val index = if (assist) draft.content.vocabIndex else noVocabIndex
        val selection = draft.interaction.selection
        val maps = tapMaps.of(payload)
        val popover = selection?.let { sel ->
            resolvePopover(payload, index, sel.startIndex, sel.endIndex, maps)?.withSeenCount(sel.seenCount)
        }
        val highlight = popover?.highlight()
            ?: draft.interaction.phraseAnchor?.let { TokenHighlight.Word(it) }
        return ReaderOverlays(
            popover = popover,
            menu = draft.interaction.menu,
            sheet = draft.interaction.sheet,
            phraseAnchor = draft.interaction.phraseAnchor,
            highlight = highlight,
            online = draft.runtime.online,
            localMode = draft.runtime.account.mode == AppMode.LOCAL,
            hasActiveLocalProvider = draft.runtime.account.hasActiveLocalProvider
        )
    }

    private fun appearanceOf(snapshot: AppearanceSnapshot): ReaderAppearance = ReaderAppearance(
        font = readerFontOf(snapshot.prefs.readerFont),
        fontSize = readerFontSizeOf(snapshot.settings?.fontSize),
        lineHeight = readerLineHeightOf(snapshot.settings?.lineHeight),
        measure = readerMeasureOf(snapshot.prefs.readerWidth),
        showMarks = snapshot.prefs.showReaderMarks,
        targetLanguage = snapshot.settings?.targetLanguage ?: SettingsDefaults.TARGET_LANGUAGE,
        vocabAssist = snapshot.settings?.vocabAssist ?: true
    )

    /** The popover selection and the transient overlay that is open. */
    private data class InteractionState(
        val selection: TokenSelection? = null,
        val phraseAnchor: Int? = null,
        val menu: ReaderSentenceMenu? = null,
        val sheet: ReaderSentenceSheet? = null
    )

    private data class TokenSelection(val startIndex: Int, val endIndex: Int, val seenCount: Int? = null)

    private data class ContentSnapshot(
        val meta: ArticleMeta?,
        val payload: ArticlePayload?,
        val progress: Progress?,
        val collapsed: Set<Int>,
        val vocabIndex: VocabIndex
    )

    private data class AppearanceSnapshot(val prefs: DevicePrefs, val settings: Settings?)

    private data class AccountSnapshot(val mode: AppMode, val hasActiveLocalProvider: Boolean)

    private data class RuntimeSnapshot(val online: Boolean, val account: AccountSnapshot)

    private data class Draft(
        val content: ContentSnapshot,
        val appearance: AppearanceSnapshot,
        val palette: ReaderPalette,
        val load: ReaderLoad,
        val runtime: RuntimeSnapshot
    )

    private data class OverlayDraft(
        val interaction: InteractionState,
        val content: ContentSnapshot,
        val appearance: AppearanceSnapshot,
        val runtime: RuntimeSnapshot
    )

    private data class Flattened(
        val items: List<ReaderListItem>,
        val models: Map<String, TokenTextModel>,
        val marks: ReaderMarks
    )

    private data class FlattenKey(
        val payload: ArticlePayload,
        val meta: ArticleMeta?,
        val collapsed: Set<Int>,
        val isRead: Boolean,
        val vocabIndex: VocabIndex,
        val palette: ReaderPalette,
        val copyLinks: Boolean
    )

    private data class CachedFlatten(val key: FlattenKey, val result: Flattened)

    companion object {
        /** Navigation argument holding the article id. */
        const val ARTICLE_ID_ARG = "articleId"

        private const val TAG = "Reader"
        private const val OPERATION_LOAD_ARTICLE = "load_article"
        private const val STOP_TIMEOUT_MS = 5_000L
        private const val PROGRESS_DEBOUNCE_MS = 2_000L
        private const val POLL_INTERVAL_MS = 4_000L
        private const val MAX_MANUAL_PHRASE_TOKENS = 15

        /** Five minutes of ticks at [POLL_INTERVAL_MS]. */
        private const val POLL_MAX_ATTEMPTS = 75

        private val PROCESSING_STATUSES = setOf(
            ArticleStatus.QUEUED,
            ArticleStatus.FETCHING,
            ArticleStatus.FETCHED,
            ArticleStatus.ENRICHING,
            ArticleStatus.TOPUP_QUEUED
        )
    }
}

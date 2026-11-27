package ru.tinyops.deepreader.ui.reader

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.vocab.buildVocabIndex
import ru.tinyops.deepreader.core.vocab.emptyVocabIndex
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.ArticleFetchResult
import ru.tinyops.deepreader.data.prefs.DevicePrefs
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.repo.VocabRepository
import ru.tinyops.deepreader.data.sync.NetworkMonitor

/** What the reader is showing while the cached payload is still missing. */
sealed interface ReaderLoad {
    /** Waiting for the cache or the network. */
    data object Loading : ReaderLoad

    /** The article is readable. */
    data object Ready : ReaderLoad

    /** No cached payload and no connection. */
    data object Offline : ReaderLoad

    /** The server still has to enrich the article. */
    data class Processing(val stage: String, val coverage: Double) : ReaderLoad

    /** The payload could not be loaded for another reason. */
    data class Failed(val message: String?) : ReaderLoad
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
    val items: List<ReaderListItem> = emptyList(),
    val textModels: Map<String, TokenTextModel> = emptyMap(),
    val marks: ReaderMarks = ReaderMarks.EMPTY
)

/**
 * Loads one article from Room, flattening it into reading rows off the main
 * thread whenever the payload, the fold state, the vocabulary, or the marks
 * change.
 */
@Suppress("TooManyFunctions")
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ReaderViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val articleRepository: ArticleRepository,
    private val vocabRepository: VocabRepository,
    private val settingsRepository: SettingsRepository,
    private val devicePrefsStore: DevicePrefsStore,
    private val networkMonitor: NetworkMonitor
) : ViewModel() {
    private val articleId: String = checkNotNull(savedStateHandle.get<String>(ARTICLE_ID_ARG))

    private val loadStatus = MutableStateFlow<ReaderLoad>(ReaderLoad.Loading)
    private val palette = MutableStateFlow(ReaderPalette.LIGHT)

    private val content = combine(
        articleRepository.observeArticle(articleId),
        articleRepository.observePayload(articleId),
        articleRepository.observeProgress(articleId),
        articleRepository.observeCollapsed(articleId).map { it?.collapsed?.toSet().orEmpty() },
        vocabRepository.entries
    ) { meta, payload, progress, collapsed, vocab ->
        ContentSnapshot(meta, payload, progress, collapsed, vocab)
    }

    private val appearance = combine(
        devicePrefsStore.prefs,
        settingsRepository.settings
    ) { prefs, settings -> AppearanceSnapshot(prefs, settings) }

    val state: StateFlow<ReaderUiState> = combine(
        content,
        appearance,
        palette,
        loadStatus
    ) { content, appearance, palette, load ->
        Draft(content = content, appearance = appearance, palette = palette, load = load)
    }
        .mapLatest { draft -> build(draft) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = ReaderUiState(articleId = articleId)
        )

    init {
        viewModelScope.launch { loadArticle() }
        viewModelScope.launch {
            networkMonitor.isOnline.drop(1).collect { online -> if (online) loadArticle() }
        }
    }

    /** Applies the theme colors the text models are built with. */
    fun setPalette(value: ReaderPalette) {
        if (palette.value != value) palette.value = value
    }

    /** Retries a failed or offline load. */
    fun retry() {
        viewModelScope.launch { loadArticle() }
    }

    /** Folds or unfolds one comment branch and queues the new set. */
    fun toggleCollapsed(foldKey: Int) {
        viewModelScope.launch {
            val collapsed = articleRepository.cachedCollapsedBranches(articleId).toMutableSet()
            if (!collapsed.remove(foldKey)) collapsed.add(foldKey)
            articleRepository.setCollapsed(articleId, collapsed.toList())
        }
    }

    fun markRead(isRead: Boolean) {
        viewModelScope.launch { articleRepository.setRead(articleId, isRead) }
    }

    fun resetProgress() {
        viewModelScope.launch { articleRepository.resetProgress(articleId) }
    }

    /** Queues a re-enrichment; the waiting state follows the article status. */
    fun reEnrich(mode: String) {
        viewModelScope.launch { articleRepository.reEnrich(articleId, mode) }
    }

    fun dismissLegend() {
        viewModelScope.launch { devicePrefsStore.setLegendDismissed(true) }
    }

    fun showLegend() {
        viewModelScope.launch { devicePrefsStore.setLegendDismissed(false) }
    }

    /** Deletes the article locally and on the server, then leaves the reader. */
    fun delete(onDeleted: () -> Unit) {
        viewModelScope.launch {
            articleRepository.delete(articleId)
            onDeleted()
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun loadArticle() {
        if (articleRepository.cachedPayload(articleId) != null) {
            loadStatus.value = ReaderLoad.Ready
            return
        }
        if (!networkMonitor.isOnline.value) {
            loadStatus.value = ReaderLoad.Offline
            return
        }
        loadStatus.value = ReaderLoad.Loading
        try {
            when (val result = articleRepository.refreshPayload(articleId)) {
                is ArticleFetchResult.Ready -> loadStatus.value = ReaderLoad.Ready
                is ArticleFetchResult.Processing -> loadStatus.value = ReaderLoad.Processing(
                    stage = result.payload.progressStage,
                    coverage = result.payload.enrichmentCoverage
                )
            }
        } catch (error: ApiError.OfflineError) {
            loadStatus.value = ReaderLoad.Offline
        } catch (error: ApiError) {
            loadStatus.value = ReaderLoad.Failed(error.message)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            loadStatus.value = ReaderLoad.Failed(error.message)
        }
    }

    private suspend fun build(draft: Draft): ReaderUiState {
        val snapshot = draft.content
        val loaded = appearanceOf(draft.appearance)
        val payload = snapshot.payload
        val meta = snapshot.meta
        val load = if (payload != null) ReaderLoad.Ready else draft.load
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
                appearance = loaded
            )
        }

        val flattened = withContext(Dispatchers.Default) {
            flatten(draft, payload, loaded, article, copyLinks)
        }
        return ReaderUiState(
            articleId = articleId,
            load = load,
            article = article,
            appearance = loaded,
            items = flattened.items,
            textModels = flattened.models,
            marks = flattened.marks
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
            showLegend = !loaded.legendDismissed,
            showEndActions = true
        )

        val vocabIndex = if (loaded.vocabAssist) buildVocabIndex(draft.content.vocabEntries) else emptyVocabIndex()
        val marks = buildReaderMarks(payload, vocabIndex)
        val items = flattenReader(input)
        val styles = TokenTextStyles.of(draft.palette)
        val models = buildTokenTextModels(items, marks, styles, copyLinks)
        return Flattened(items = items, models = models, marks = marks)
    }

    private fun appearanceOf(snapshot: AppearanceSnapshot): ReaderAppearance = ReaderAppearance(
        font = readerFontOf(snapshot.prefs.readerFont),
        fontSize = readerFontSizeOf(snapshot.settings?.fontSize),
        lineHeight = readerLineHeightOf(snapshot.settings?.lineHeight),
        measure = readerMeasureOf(snapshot.prefs.readerWidth),
        showMarks = snapshot.prefs.showReaderMarks,
        legendDismissed = snapshot.prefs.legendDismissed,
        targetLanguage = snapshot.settings?.targetLanguage ?: SettingsDefaults.TARGET_LANGUAGE,
        vocabAssist = snapshot.settings?.vocabAssist ?: true
    )

    private data class ContentSnapshot(
        val meta: ArticleMeta?,
        val payload: ArticlePayload?,
        val progress: Progress?,
        val collapsed: Set<Int>,
        val vocabEntries: List<VocabEntry>
    )

    private data class AppearanceSnapshot(val prefs: DevicePrefs, val settings: Settings?)

    private data class Draft(
        val content: ContentSnapshot,
        val appearance: AppearanceSnapshot,
        val palette: ReaderPalette,
        val load: ReaderLoad
    )

    private data class Flattened(
        val items: List<ReaderListItem>,
        val models: Map<String, TokenTextModel>,
        val marks: ReaderMarks
    )

    companion object {
        /** Navigation argument holding the article id. */
        const val ARTICLE_ID_ARG = "articleId"

        private const val STOP_TIMEOUT_MS = 5_000L
    }
}

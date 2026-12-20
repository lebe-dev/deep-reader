@file:Suppress("TooManyFunctions", "LongParameterList", "LongMethod")

package ru.tinyops.deepreader.ui.reader

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.export.articleAgentJson
import ru.tinyops.deepreader.core.export.articleMarkdown
import ru.tinyops.deepreader.core.library.readingProgressPercent
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.ReEnrichMode
import ru.tinyops.deepreader.core.reader.isHttpUrl
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.MotionCuesMode
import ru.tinyops.deepreader.data.prefs.ReaderTheme
import ru.tinyops.deepreader.ui.components.ExpressiveLoadingIndicator
import ru.tinyops.deepreader.ui.theme.DeepReaderPalette
import ru.tinyops.deepreader.ui.theme.LocalDeepReaderColors
import ru.tinyops.deepreader.ui.theme.LocalReducedMotion
import ru.tinyops.deepreader.ui.theme.motionPolicy

/**
 * The reading screen: a virtualized column of blocks over the cached article,
 * with the reader chrome the block list does not carry.
 *
 * [highlight] and [phraseAnchor] are the selection state the word overlays drive;
 * [actions] receive the token taps and long-presses together with their screen
 * anchors.
 */
@Composable
fun ReaderScreen(
    articleId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: ReaderActions = ReaderActions(),
    highlight: TokenHighlight? = null,
    phraseAnchor: Int? = null,
    viewModel: ReaderViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val overlays by viewModel.overlays.collectAsStateWithLifecycle()
    val palette = rememberReaderPalette()
    LaunchedEffect(palette) { viewModel.setPalette(palette) }
    ReaderScreenContent(
        articleId = articleId,
        state = state,
        overlays = overlays,
        palette = palette,
        onBack = onBack,
        actions = actions,
        highlight = highlight ?: phraseAnchor?.let { TokenHighlight.Word(it) },
        viewModel = viewModel,
        modifier = modifier
    )
}

@Composable
private fun rememberReaderPalette(): ReaderPalette {
    val colors = MaterialTheme.colorScheme
    val readerColors = LocalDeepReaderColors.current
    return remember(colors, readerColors) { readerPalette(colors, readerColors) }
}

@Suppress("LongMethod")
@Composable
private fun ReaderScreenContent(
    articleId: String,
    state: ReaderUiState,
    overlays: ReaderOverlays,
    palette: ReaderPalette,
    onBack: () -> Unit,
    actions: ReaderActions,
    highlight: TokenHighlight?,
    viewModel: ReaderViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val reducedMotion = LocalReducedMotion.current

    var menuOpen by remember { mutableStateOf(false) }
    var summaryExpanded by rememberSaveable(articleId) { mutableStateOf(false) }
    var glossaryExpanded by rememberSaveable(articleId) { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showPublish by remember { mutableStateOf(false) }
    var showChat by rememberSaveable(articleId) { mutableStateOf(false) }
    var pendingChatQuote by rememberSaveable(articleId) { mutableStateOf<String?>(null) }
    var copiedUrl by remember { mutableStateOf<String?>(null) }
    val tokenAnchors = remember { mutableStateMapOf<Int, Rect>() }
    var lastTappedToken by remember { mutableStateOf<Int?>(null) }
    var lightbox by remember { mutableStateOf<ReaderImageTap?>(null) }

    LaunchedEffect(copiedUrl) {
        if (copiedUrl != null) {
            delay(COPY_FEEDBACK_MS)
            copiedUrl = null
        }
    }
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) viewModel.dismissTransientOverlays()
    }

    val onCopyLink: (String) -> Unit = { url ->
        clipboard.setText(AnnotatedString(url))
        copiedUrl = url
    }
    val interactiveActions = readerInteractiveActions(
        actions = actions,
        viewModel = viewModel,
        onAnchor = { tap ->
            tokenAnchors[tap.tokenIndex] = tap.anchor
            lastTappedToken = tap.tokenIndex
        },
        onImage = { tap ->
            lightbox = tap
            actions.onImageTap?.invoke(tap)
        }
    )
    val bodyStyle = remember(state.appearance) { state.appearance.bodyStyle() }
    val env = tokenTextEnv(
        state = state,
        palette = palette,
        actions = interactiveActions,
        copiedUrl = copiedUrl,
        onCopyLink = onCopyLink,
        onEmptyTap = viewModel::dismissTransientOverlays
    )
    val scrollToTop: () -> Unit = {
        val smooth = motionPolicy(reducedMotion).smoothScroll
        scope.launch {
            if (smooth) listState.animateScrollToItem(0) else listState.scrollToItem(0)
        }
    }
    val jumpToOutline: (String) -> Unit = { key ->
        val index = state.items.indexOfFirst { it.key == key }
        if (index >= 0) {
            val smooth = motionPolicy(reducedMotion).smoothScroll
            scope.launch {
                if (smooth) listState.animateScrollToItem(index) else listState.scrollToItem(index)
            }
        }
    }
    val resumeReading: (Int) -> Unit = { position ->
        val smooth = motionPolicy(reducedMotion).smoothScroll
        scope.launch { listState.scrollToReadingPosition(state.items, position, smooth) }
    }
    val chrome = ReaderChromeUi(
        theme = state.theme,
        motionCuesMode = state.motionCuesMode,
        menuOpen = menuOpen,
        onBack = onBack,
        onSelectTheme = viewModel::setTheme,
        onSelectMotionCuesMode = viewModel::setMotionCuesMode,
        onOpenChat = {
            viewModel.dismissTransientOverlays()
            showChat = true
        },
        onOpenMenu = { menuOpen = true },
        onDismissMenu = { menuOpen = false },
        onReEnrich = viewModel::reEnrich,
        onRetryEnrichment = viewModel::retryEnrichment,
        onToggleRead = {
            val isRead = state.article.progress?.isRead == true
            viewModel.markRead(!isRead)
            if (!isRead) scrollToTop()
        },
        onResetProgress = viewModel::resetProgress,
        onPublish = { showPublish = true },
        onDelete = { confirmDelete = true }
    )
    val bodyUi = rememberReaderBodyUi(
        env = env,
        highlight = overlays.highlight ?: highlight,
        summaryExpanded = summaryExpanded,
        onToggleSummary = { summaryExpanded = !summaryExpanded },
        glossaryExpanded = glossaryExpanded,
        onToggleGlossary = { glossaryExpanded = !glossaryExpanded },
        bodyStyle = bodyStyle,
        actions = interactiveActions,
        viewModel = viewModel,
        scrollToTop = scrollToTop,
        onOutlineJump = jumpToOutline
    )
    val tokenAnchor = resolveOverlayAnchor(overlays, tokenAnchors, lastTappedToken)
    val overlayUi = readerOverlayUi(
        overlays = overlays,
        anchor = tokenAnchor,
        languageTag = state.appearance.targetLanguage,
        viewModel = viewModel,
        onCopySentence = { text ->
            clipboard.setText(AnnotatedString(text))
            viewModel.dismissMenu()
        },
        onAskSentence = { quote ->
            pendingChatQuote = quote.trim().takeIf { it.isNotEmpty() }
            viewModel.dismissMenu()
            showChat = true
        }
    )

    val payload = state.article.payload
    val backgroundGeometry = remember(articleId, payload?.originalText, payload?.tokens) {
        ReaderReadBackground(payload)
    }
    val pendingBoundary by viewModel.pendingBoundary.collectAsStateWithLifecycle()
    val restored = ReaderProgressEffects(
        articleId = articleId,
        state = state,
        listState = listState,
        viewModel = viewModel,
        readBackground = backgroundGeometry
    )

    ReaderLayout(
        articleId = articleId,
        state = state,
        chrome = chrome,
        ui = bodyUi,
        listState = listState,
        onBack = onBack,
        onRetry = viewModel::retry,
        onResume = resumeReading,
        resumeReady = restored,
        readBackground = ReaderBackgroundUi(backgroundGeometry, pendingBoundary),
        overlay = { ReaderOverlaysHost(ui = overlayUi) },
        modifier = modifier
    )

    if (showPublish) PublishDialog(onDismiss = { showPublish = false })

    if (showChat) {
        ArticleChatSheet(
            articleTitle = state.article.title,
            pendingQuote = pendingChatQuote,
            languageTag = state.appearance.targetLanguage,
            onDismissQuote = { pendingChatQuote = null },
            onDismiss = { showChat = false }
        )
    }

    lightbox?.let { image ->
        ImageLightbox(image = image, online = state.online, onDismiss = { lightbox = null })
    }
    if (confirmDelete) {
        ReaderDeleteDialog(
            onDismiss = { confirmDelete = false },
            onConfirm = {
                confirmDelete = false
                viewModel.delete(onDeleted = onBack)
            }
        )
    }
}

/** Overlay actions, or the caller's own handlers when it supplies them. */
private fun readerInteractiveActions(
    actions: ReaderActions,
    viewModel: ReaderViewModel,
    onAnchor: (TokenTap) -> Unit,
    onImage: (ReaderImageTap) -> Unit
): ReaderActions = ReaderActions(
    onTokenTap = actions.onTokenTap ?: { tap ->
        onAnchor(tap)
        viewModel.onTokenTap(tap.tokenIndex)
    },
    onTokenLongPress = actions.onTokenLongPress ?: { tap ->
        onAnchor(tap)
        viewModel.onTokenLongPress(tap.tokenIndex)
    },
    onLinkTap = actions.onLinkTap,
    onImageTap = onImage,
    onPublish = actions.onPublish
)

/** Binds the anchor rect to the active overlay's token range so a dismiss tap never shifts the card. */
private fun resolveOverlayAnchor(overlays: ReaderOverlays, tokenAnchors: Map<Int, Rect>, lastTappedToken: Int?): Rect? {
    overlays.popover?.let { popover ->
        val range = popover.startIndex..popover.endIndex
        if (lastTappedToken != null && lastTappedToken in range) {
            tokenAnchors[lastTappedToken]?.let { return it }
        }
        for (index in range) {
            tokenAnchors[index]?.let { return it }
        }
        return null
    }
    overlays.menu?.let { menu ->
        return tokenAnchors[menu.tokenIndex]
    }
    return null
}

private fun readerOverlayUi(
    overlays: ReaderOverlays,
    anchor: Rect?,
    languageTag: String,
    viewModel: ReaderViewModel,
    onCopySentence: (String) -> Unit,
    onAskSentence: (String) -> Unit
): ReaderOverlayUi = ReaderOverlayUi(
    overlays = overlays,
    anchor = anchor,
    languageTag = languageTag,
    onDismissPopover = viewModel::dismissPopover,
    onDismissMenu = viewModel::dismissMenu,
    onSaveWord = viewModel::saveMenuWord,
    onSavePhrase = viewModel::startPhraseSelection,
    onCopySentence = onCopySentence,
    onTranslateSentence = viewModel::openSheetFromMenu,
    onAskSentence = onAskSentence,
    onCancelPhrase = viewModel::cancelPhraseSelection,
    onDismissSheet = viewModel::dismissSheet
)

@Composable
private fun tokenTextEnv(
    state: ReaderUiState,
    palette: ReaderPalette,
    actions: ReaderActions,
    copiedUrl: String?,
    onCopyLink: (String) -> Unit,
    onEmptyTap: () -> Unit
): TokenTextEnv {
    val context = LocalContext.current
    val styles = remember(palette) { TokenTextStyles.of(palette) }
    val tokenActions = TokenTextActions(
        onTokenTap = actions.onTokenTap,
        onTokenLongPress = actions.onTokenLongPress,
        onLinkTap = actions.onLinkTap ?: { url -> openExternal(context, url) },
        onCopyLink = onCopyLink,
        onEmptyTap = onEmptyTap
    )
    return TokenTextEnv(
        options = TokenTextOptions(
            styles = styles,
            palette = palette,
            showMarks = state.appearance.showMarks,
            copiedUrl = copiedUrl
        ),
        actions = tokenActions
    )
}

@Composable
private fun rememberReaderBodyUi(
    bodyStyle: TextStyle,
    env: TokenTextEnv,
    highlight: TokenHighlight?,
    summaryExpanded: Boolean,
    onToggleSummary: () -> Unit,
    glossaryExpanded: Boolean,
    onToggleGlossary: () -> Unit,
    actions: ReaderActions,
    viewModel: ReaderViewModel,
    scrollToTop: () -> Unit,
    onOutlineJump: (String) -> Unit
): ReaderBodyUi {
    val context = LocalContext.current
    return ReaderBodyUi(
        bodyStyle = bodyStyle,
        env = env,
        highlight = highlight,
        summaryExpanded = summaryExpanded,
        onToggleSummary = onToggleSummary,
        glossaryExpanded = glossaryExpanded,
        onToggleGlossary = onToggleGlossary,
        onOutlineJump = onOutlineJump,
        onToggleCollapse = viewModel::toggleCollapsed,
        onMarkRead = {
            viewModel.markRead(true)
            scrollToTop()
        },
        onBackToTop = scrollToTop,
        onOpenUrl = actions.onLinkTap ?: { url -> openExternal(context, url) },
        onImageTap = actions.onImageTap
    )
}

@Composable
private fun ReaderLayout(
    articleId: String,
    state: ReaderUiState,
    chrome: ReaderChromeUi,
    ui: ReaderBodyUi,
    listState: LazyListState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onResume: (Int) -> Unit,
    resumeReady: Boolean,
    readBackground: ReaderBackgroundUi,
    overlay: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokenCount = state.article.payload?.tokens?.size ?: state.article.meta?.tokenCount ?: 0
    val visiblePosition by remember(state.load, state.items, listState) {
        derivedStateOf { readerVisiblePosition(state.load, state.items, listState) }
    }
    val readingProgress by remember(state.load, state.article.progress, visiblePosition, tokenCount) {
        derivedStateOf {
            if (state.load !is ReaderLoad.Ready) return@derivedStateOf 0f
            if (state.article.progress?.isRead == true) return@derivedStateOf 1f
            if (tokenCount <= 0) return@derivedStateOf 0f
            val pos = maxOf(state.article.progress?.position ?: 0, visiblePosition)
            if (pos <= 0) 0f else readingProgressPercent(pos, tokenCount) / 100f
        }
    }
    val resumeAnchor = rememberResumeAnchor(
        articleId = articleId,
        storedPosition = state.article.progress?.position ?: 0,
        visiblePosition = visiblePosition
    )
    val resumePercent = if (resumeReady && state.article.progress?.isRead != true) {
        readerResumePercent(resumeAnchor, visiblePosition, tokenCount)
    } else {
        null
    }
    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            ReaderTopBar(
                title = state.article.title,
                readingProgress = readingProgress,
                resumePercent = resumePercent,
                onResume = { onResume(resumeAnchor) },
                state = state,
                chrome = chrome
            )
            state.banner?.let { banner ->
                ReaderBannerStrip(banner = banner, onRetry = chrome.onRetryEnrichment)
            }
            when (val load = state.load) {
                is ReaderLoad.Ready -> ReaderBody(
                    state = state,
                    listState = listState,
                    ui = ui,
                    readBackground = readBackground,
                    modifier = Modifier.weight(1f)
                )

                else -> ReaderStatusScreen(
                    load = load,
                    onBack = onBack,
                    onRetry = onRetry,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        overlay()
    }
}

/** Token at the top of the viewport, or zero while the article is not laid out. */
private fun readerVisiblePosition(load: ReaderLoad, items: List<ReaderListItem>, listState: LazyListState): Int {
    if (load !is ReaderLoad.Ready || items.isEmpty()) return 0
    val visible = listState.layoutInfo.visibleItemsInfo.map {
        ReaderVisibleItem(index = it.index, offset = it.offset, size = it.size)
    }
    if (visible.isEmpty()) return 0
    return readerProgressPositionFromItems(items, visible, atEnd = !listState.canScrollForward)
}

/**
 * The token the resume control returns to: the furthest position reached while
 * the article stayed open, or the stored one when the article was just opened.
 *
 * Scrolling back lowers the visible position but never this anchor, and a reset
 * of the stored progress drops it to the viewport.
 */
@Composable
private fun rememberResumeAnchor(articleId: String, storedPosition: Int, visiblePosition: Int): Int {
    var anchor by remember(articleId) { mutableIntStateOf(0) }
    LaunchedEffect(storedPosition) { anchor = storedPosition }
    LaunchedEffect(visiblePosition) { if (visiblePosition > anchor) anchor = visiblePosition }
    return anchor
}

@Composable
private fun ReaderTopBar(
    title: String,
    readingProgress: Float,
    resumePercent: Int?,
    onResume: () -> Unit,
    state: ReaderUiState,
    chrome: ReaderChromeUi
) {
    val askLabel = stringResource(R.string.reader_ask_article)
    val options = stringResource(R.string.reader_article_options)
    val back = stringResource(R.string.action_back)
    Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = chrome.onBack, modifier = Modifier.semantics { contentDescription = back }) {
                BackGlyph(modifier = Modifier.width(20.dp).height(20.dp))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (resumePercent != null) {
                ReaderResumeButton(percent = resumePercent, onClick = onResume)
            }
            if (state.article.payload != null) {
                IconButton(
                    onClick = chrome.onOpenChat,
                    modifier = Modifier.semantics { contentDescription = askLabel }
                ) {
                    ChatGlyph(modifier = Modifier.width(18.dp).height(18.dp))
                }
            }
            ReaderThemeSwitcher(
                current = chrome.theme,
                onSelect = chrome.onSelectTheme
            )
            Box {
                IconButton(
                    onClick = chrome.onOpenMenu,
                    modifier = Modifier.semantics { contentDescription = options }
                ) {
                    EllipsisGlyph(modifier = Modifier.width(18.dp).height(18.dp))
                }
                ReaderOverflowMenu(expanded = chrome.menuOpen, state = state, chrome = chrome)
            }
        }
        Box(modifier = Modifier.fillMaxWidth().height(2.dp)) {
            if (readingProgress > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(readingProgress.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
        }
    }
}

@Composable
private fun ReaderOverflowMenu(expanded: Boolean, state: ReaderUiState, chrome: ReaderChromeUi) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val payload = state.article.payload
    val coverage = state.items.filterIsInstance<ArticleHeaderItem>().firstOrNull()?.header?.coverage
    val canTopUp = coverage != null && coverage < 1.0
    val isRead = state.article.progress?.isRead == true
    val position = state.article.progress?.position ?: 0
    val isEnriched = payload?.enrichment != null
    val local = state.mode == AppMode.LOCAL
    val missingProvider = local && !state.hasActiveLocalProvider
    val canPublish = chrome.onPublish != null && isEnriched && !local
    DropdownMenu(expanded = expanded, onDismissRequest = chrome.onDismissMenu) {
        SectionLabel(text = stringResource(R.string.reader_menu_reading))
        ReadingItems(
            chrome = chrome,
            isRead = isRead,
            canReset = position > 0 || isRead || (state.article.progress?.readBoundary ?: -1) >= 0
        )
        MotionCuesMenuRow(
            selectedMode = chrome.motionCuesMode,
            onSelect = chrome.onSelectMotionCuesMode
        )
        if (payload != null) {
            HorizontalDivider()
            SectionLabel(text = stringResource(R.string.reader_menu_copy))
            CopyItems(
                meta = state.article.meta,
                payload = payload,
                progress = state.article.progress,
                onCopied = { text, message -> copyArticleText(clipboard, context, text, message) },
                onDismiss = chrome.onDismissMenu
            )
        }
        HorizontalDivider()
        SectionLabel(text = stringResource(R.string.reader_menu_translation))
        ReEnrichItems(
            chrome = chrome,
            canTopUp = canTopUp,
            offline = !state.online && !local,
            missingProvider = missingProvider
        )
        if (canPublish) {
            HorizontalDivider()
            DropdownMenuItem(
                text = {
                    Column {
                        Text(text = stringResource(R.string.reader_publish))
                        if (!state.online) {
                            Text(
                                text = stringResource(R.string.reader_publish_offline),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                enabled = state.online,
                onClick = {
                    chrome.onDismissMenu()
                    chrome.onPublish?.invoke()
                }
            )
        }
        HorizontalDivider()
        DropdownMenuItem(
            text = {
                Text(
                    text = stringResource(R.string.reader_delete),
                    color = MaterialTheme.colorScheme.error
                )
            },
            onClick = {
                chrome.onDismissMenu()
                chrome.onDelete()
            }
        )
    }
}

@Composable
private fun ReEnrichItems(chrome: ReaderChromeUi, canTopUp: Boolean, offline: Boolean, missingProvider: Boolean) {
    DropdownMenuItem(
        text = {
            Column {
                Text(text = stringResource(R.string.reader_reenrich_full))
                if (missingProvider) ProviderHintLine()
            }
        },
        enabled = !offline && !missingProvider,
        onClick = {
            chrome.onDismissMenu()
            chrome.onReEnrich(ReEnrichMode.FULL)
        }
    )
    DropdownMenuItem(
        text = {
            Column {
                Text(text = stringResource(R.string.reader_reenrich_topup))
                if (missingProvider) ProviderHintLine()
            }
        },
        enabled = canTopUp && !missingProvider,
        onClick = {
            chrome.onDismissMenu()
            chrome.onReEnrich(ReEnrichMode.TOPUP)
        }
    )
}

@Composable
private fun ProviderHintLine() {
    Text(
        text = stringResource(R.string.reader_reenrich_no_provider),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun ReadingItems(chrome: ReaderChromeUi, isRead: Boolean, canReset: Boolean) {
    DropdownMenuItem(
        text = { Text(text = stringResource(R.string.reader_ask_article)) },
        onClick = {
            chrome.onDismissMenu()
            chrome.onOpenChat()
        }
    )
    DropdownMenuItem(
        text = {
            Text(
                text = stringResource(if (isRead) R.string.reader_mark_unread else R.string.reader_mark_read)
            )
        },
        onClick = {
            chrome.onDismissMenu()
            chrome.onToggleRead()
        }
    )
    if (canReset) {
        DropdownMenuItem(
            text = { Text(text = stringResource(R.string.reader_reset_progress)) },
            onClick = {
                chrome.onDismissMenu()
                chrome.onResetProgress()
            }
        )
    }
}

@Composable
private fun MotionCuesMenuRow(selectedMode: MotionCuesMode, onSelect: (MotionCuesMode) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = stringResource(R.string.reader_motion_cues_label),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurface
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MotionCuesMode.entries.forEach { mode ->
                val isSelected = mode == selectedMode
                val container = if (isSelected) colors.primaryContainer else colors.surfaceContainerLow
                val content = if (isSelected) colors.onPrimaryContainer else colors.onSurfaceVariant
                val border = if (isSelected) colors.primary else colors.outlineVariant
                Surface(
                    shape = RoundedCornerShape(50),
                    color = container,
                    contentColor = content,
                    border = BorderStroke(1.dp, border),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onSelect(mode) }
                        .semantics { selected = isSelected }
                ) {
                    Text(
                        text = stringResource(mode.readerLabelRes()),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}

private fun MotionCuesMode.readerLabelRes(): Int = when (this) {
    MotionCuesMode.AUTOMATIC -> R.string.reader_motion_cues_auto
    MotionCuesMode.ON -> R.string.reader_motion_cues_on
    MotionCuesMode.OFF -> R.string.reader_motion_cues_off
}

@Composable
private fun CopyItems(
    meta: ArticleMeta?,
    payload: ArticlePayload,
    progress: Progress?,
    onCopied: (String, Int) -> Unit,
    onDismiss: () -> Unit
) {
    DropdownMenuItem(
        text = { Text(text = stringResource(R.string.reader_copy_markdown)) },
        onClick = {
            onDismiss()
            onCopied(articleMarkdown(meta, payload), R.string.reader_copied_markdown)
        }
    )
    DropdownMenuItem(
        text = { Text(text = stringResource(R.string.reader_copy_agent)) },
        onClick = {
            onDismiss()
            onCopied(articleAgentJson(meta, payload, progress), R.string.reader_copied_agent)
        }
    )
}

private fun copyArticleText(clipboard: ClipboardManager, context: Context, text: String, message: Int) {
    clipboard.setText(AnnotatedString(text))
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

@Composable
private fun ReaderDeleteDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.reader_delete_title)) },
        text = { Text(text = stringResource(R.string.reader_delete_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(R.string.reader_delete_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.reader_cancel))
            }
        }
    )
}

@Composable
private fun ReaderBody(
    state: ReaderUiState,
    listState: LazyListState,
    ui: ReaderBodyUi,
    readBackground: ReaderBackgroundUi,
    modifier: Modifier = Modifier
) {
    val thresholdPx = with(LocalDensity.current) { BACK_TO_TOP_THRESHOLD_DP.dp.roundToPx() }
    val showBackToTop by remember(listState, thresholdPx) {
        derivedStateOf {
            readerScrolledPastTop(
                firstVisibleIndex = listState.firstVisibleItemIndex,
                firstVisibleOffset = listState.firstVisibleItemScrollOffset,
                thresholdPx = thresholdPx
            )
        }
    }
    val tokens = state.article.payload?.tokens.orEmpty()
    val openingEstimate = remember(readBackground.geometry) {
        readerSavedBoundary(state.article.progress?.takeIf { it.readBoundary == null }, tokens)
    }
    val offset = readBackground.pendingBoundary ?: state.article.progress?.readBoundary ?: openingEstimate
    val boundary = offset?.takeIf { it >= 0 }
    val read = state.article.progress?.isRead == true
    val backgroundColor = LocalDeepReaderColors.current.readBackground
    val body = remember(state.items) {
        val start = state.items.indexOfFirst { it.isBodyItem() }
        val end = state.items.indexOfLast { it.isBodyItem() }
        if (start < 0) IntRange.EMPTY else start..end
    }
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val side = ((maxWidth - state.appearance.measure.width) / 2).coerceAtLeast(16.dp)
        CompositionLocalProvider(LocalReaderReadBackground provides readBackground.geometry) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .onGloballyPositioned(readBackground.geometry::placeViewport)
                    .drawBehind {
                        val (start, end) = readBackground.geometry.shadeRange(
                            listState,
                            state.items,
                            body,
                            boundary,
                            read
                        ) ?: return@drawBehind
                        val top = start.coerceIn(0f, size.height)
                        val bottom = end.coerceIn(0f, size.height)
                        val inset = side.toPx()
                        if (bottom > top && size.width > inset * 2) {
                            drawRect(backgroundColor, Offset(inset, top), Size(size.width - inset * 2, bottom - top))
                        }
                    },
                contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = 32.dp)
            ) {
                items(items = state.items, key = { it.key }, contentType = { it.contentType }) { item ->
                    ReaderListItemContent(item = item, state = state, ui = ui)
                }
            }
        }
        ReaderBackToTopButton(
            visible = showBackToTop,
            onClick = ui.onBackToTop,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 16.dp, bottom = 16.dp)
        )
    }
}

private data class ReaderBackgroundUi(val geometry: ReaderReadBackground, val pendingBoundary: Int?)

private fun ReaderListItem.isBodyItem(): Boolean = when (this) {
    is HeadingItem, is ParagraphItem, is ListItemBlock, is CodeBlockItem,
    is TableBlockItem, is ImageBlockItem, is HorizontalRuleItem, is CommentHeaderItem -> true
    else -> false
}

@Suppress("CyclomaticComplexMethod")
@Composable
private fun ReaderListItemContent(item: ReaderListItem, state: ReaderUiState, ui: ReaderBodyUi) {
    val models = state.textModels
    when (item) {
        is ArticleHeaderItem -> ArticleHeaderBlock(item = item, onOpenUrl = ui.onOpenUrl)
        is SummaryCardItem -> SummaryCardBlock(
            summary = item.summary,
            expanded = ui.summaryExpanded,
            onToggle = ui.onToggleSummary
        )

        is ReaderOutlineItem -> ReaderOutlineBlock(item = item, onJump = ui.onOutlineJump)
        is HeadingItem -> HeadingBlockContent(item, models[item.key], ui.bodyStyle, ui.env, ui.highlight)
        is ParagraphItem -> ParagraphBlockContent(models[item.key], item.quote, ui.bodyStyle, ui.env, ui.highlight)
        is ListItemBlock -> ListItemBlockContent(item, models[item.key], ui.bodyStyle, ui.env, ui.highlight)
        is CodeBlockItem -> CodeBlockContent(item = item, bodyStyle = ui.bodyStyle)
        is TableBlockItem -> TableBlockContent(item, models, ui.bodyStyle, ui.env, ui.highlight)
        is ImageBlockItem -> ImageBlockContent(item = item, online = state.online, onImageTap = ui.onImageTap)
        is HorizontalRuleItem -> HorizontalRuleContent(item = item)
        is CommentHeaderItem -> CommentHeaderBlock(
            item = item,
            model = models[item.key],
            bodyStyle = ui.bodyStyle,
            env = ui.env,
            highlight = ui.highlight,
            onToggleCollapse = ui.onToggleCollapse
        )

        is GlossaryHeaderItem -> GlossaryHeaderBlock(
            expanded = ui.glossaryExpanded,
            onToggle = ui.onToggleGlossary
        )

        is GlossaryRowItem -> if (ui.glossaryExpanded) {
            GlossaryRowBlock(item = item, languageTag = state.appearance.targetLanguage)
        }
        is EndOfArticleActionsItem -> EndOfArticleBlock(
            isRead = state.article.progress?.isRead == true,
            onMarkRead = ui.onMarkRead,
            onBackToTop = ui.onBackToTop
        )
    }
}

@Composable
private fun ReaderBannerStrip(banner: ReaderBanner, onRetry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val failed = banner is ReaderBanner.EnrichFailed
    val container = if (failed) colors.errorContainer else colors.secondaryContainer
    val content = if (failed) colors.onErrorContainer else colors.onSecondaryContainer
    Surface(color = container, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (banner is ReaderBanner.Processing && !banner.queued) {
                val dot = Modifier.size(6.dp).clip(CircleShape).background(colors.primary)
                Box(modifier = dot)
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = bannerText(banner),
                style = MaterialTheme.typography.bodySmall,
                color = content,
                modifier = Modifier.weight(1f)
            )
            if (failed) {
                TextButton(
                    onClick = onRetry,
                    colors = ButtonDefaults.textButtonColors(contentColor = content)
                ) {
                    Text(text = stringResource(R.string.reader_retry))
                }
            }
        }
    }
}

@Composable
private fun bannerText(banner: ReaderBanner): String = when (banner) {
    is ReaderBanner.Processing -> when {
        banner.queued -> stringResource(R.string.reader_banner_queued)
        banner.stage.isNotBlank() -> banner.stage
        else -> stringResource(R.string.reader_processing)
    }
    ReaderBanner.EnrichFailed -> stringResource(R.string.reader_banner_failed)
}

@Composable
private fun ReaderStatusScreen(
    load: ReaderLoad,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        when (load) {
            is ReaderLoad.Loading -> LoadingStatus()
            is ReaderLoad.Offline -> OfflineStatus(onBack = onBack)
            is ReaderLoad.Queued -> QueuedStatus(onBack = onBack)
            is ReaderLoad.Processing -> ProcessingStatus(load = load, onBack = onBack)
            is ReaderLoad.Stalled -> StalledStatus(onBack = onBack, onRetry = onRetry)
            is ReaderLoad.Failed -> FailedStatus(load = load, onBack = onBack, onRetry = onRetry)
            is ReaderLoad.Ready -> Unit
        }
    }
}

@Composable
private fun LoadingStatus() {
    ExpressiveLoadingIndicator()
    Spacer(Modifier.height(16.dp))
    Text(text = stringResource(R.string.reader_loading), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun OfflineStatus(onBack: () -> Unit) {
    StatusTitle(text = stringResource(R.string.reader_offline_title))
    StatusBody(text = stringResource(R.string.reader_offline_body))
    Spacer(Modifier.height(24.dp))
    Button(onClick = onBack) {
        Text(text = stringResource(R.string.reader_back_to_library))
    }
}

@Composable
private fun QueuedStatus(onBack: () -> Unit) {
    StatusTitle(text = stringResource(R.string.reader_queued_title))
    StatusBody(text = stringResource(R.string.reader_queued_body))
    Spacer(Modifier.height(24.dp))
    Button(onClick = onBack) {
        Text(text = stringResource(R.string.reader_back_to_library))
    }
}

@Composable
private fun ProcessingStatus(load: ReaderLoad.Processing, onBack: () -> Unit) {
    val percent = (load.coverage * 100).roundToInt().coerceIn(0, 100)
    val stage = load.stage.ifBlank { load.status.ifBlank { stringResource(R.string.reader_processing) } }
    StatusTitle(text = stage)
    Spacer(Modifier.height(12.dp))
    LinearProgressIndicator(
        progress = { load.coverage.toFloat().coerceIn(0f, 1f) },
        modifier = Modifier.width(220.dp)
    )
    StatusBody(text = stringResource(R.string.reader_processing_body))
    if (percent > 0) {
        Text(
            text = stringResource(R.string.reader_coverage, percent),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    Spacer(Modifier.height(24.dp))
    Button(onClick = onBack) {
        Text(text = stringResource(R.string.reader_back_to_library))
    }
}

@Composable
private fun StalledStatus(onBack: () -> Unit, onRetry: () -> Unit) {
    StatusTitle(text = stringResource(R.string.reader_stalled_title))
    StatusBody(text = stringResource(R.string.reader_stalled_body))
    Spacer(Modifier.height(24.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onBack) {
            Text(text = stringResource(R.string.reader_back_to_library))
        }
        Button(onClick = onRetry) {
            Text(text = stringResource(R.string.reader_retry))
        }
    }
}

@Composable
private fun FailedStatus(load: ReaderLoad.Failed, onBack: () -> Unit, onRetry: () -> Unit) {
    StatusTitle(text = stringResource(R.string.reader_failed_title))
    load.message?.let { message ->
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    Spacer(Modifier.height(24.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onBack) {
            Text(text = stringResource(R.string.reader_back_to_library))
        }
        Button(onClick = onRetry) {
            Text(text = stringResource(R.string.reader_retry))
        }
    }
}

@Composable
private fun StatusTitle(text: String) {
    Text(text = text, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun StatusBody(text: String) {
    Spacer(Modifier.height(8.dp))
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** Single top-bar button that opens a dropdown to pick Light, Sepia, or Dark. */
@Composable
private fun ReaderThemeSwitcher(current: ReaderTheme, onSelect: (ReaderTheme) -> Unit, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    val description = stringResource(R.string.settings_theme_label)
    Box(modifier = modifier) {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.semantics { contentDescription = description }
        ) {
            ThemeGlyph(modifier = Modifier.width(18.dp).height(18.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ReaderTheme.entries.forEach { theme ->
                val isSelected = theme == current
                val borderColor = if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                }
                DropdownMenuItem(
                    text = { Text(text = stringResource(theme.labelRes())) },
                    leadingIcon = {
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(theme.swatchColor())
                                .border(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = borderColor,
                                    shape = CircleShape
                                )
                        )
                    },
                    trailingIcon = if (isSelected) {
                        { CheckGlyph(modifier = Modifier.width(16.dp).height(16.dp)) }
                    } else {
                        null
                    },
                    onClick = {
                        expanded = false
                        onSelect(theme)
                    }
                )
            }
        }
    }
}

private fun ReaderTheme.labelRes(): Int = when (this) {
    ReaderTheme.LIGHT -> R.string.theme_light
    ReaderTheme.SEPIA -> R.string.theme_sepia
    ReaderTheme.DARK -> R.string.theme_dark
    ReaderTheme.SKY_CASTLE -> R.string.theme_sky_castle
}

private fun ReaderTheme.swatchColor(): Color = when (this) {
    ReaderTheme.LIGHT -> Color(DeepReaderPalette.LIGHT_BACKGROUND)
    ReaderTheme.SEPIA -> Color(DeepReaderPalette.SEPIA_BACKGROUND)
    ReaderTheme.DARK -> Color(DeepReaderPalette.DARK_BACKGROUND)
    ReaderTheme.SKY_CASTLE -> Color(DeepReaderPalette.SKY_CASTLE_BACKGROUND)
}

private fun openExternal(context: Context, url: String) {
    if (!isHttpUrl(url)) return
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
    runCatching { context.startActivity(intent) }
}

private data class ReaderBodyUi(
    val bodyStyle: TextStyle,
    val env: TokenTextEnv,
    val highlight: TokenHighlight?,
    val summaryExpanded: Boolean,
    val onToggleSummary: () -> Unit,
    val glossaryExpanded: Boolean,
    val onToggleGlossary: () -> Unit,
    val onOutlineJump: (String) -> Unit,
    val onToggleCollapse: (Int) -> Unit,
    val onMarkRead: () -> Unit,
    val onBackToTop: () -> Unit,
    val onOpenUrl: (String) -> Unit,
    val onImageTap: ((ReaderImageTap) -> Unit)?
)

private data class ReaderChromeUi(
    val theme: ReaderTheme,
    val motionCuesMode: MotionCuesMode = MotionCuesMode.AUTOMATIC,
    val menuOpen: Boolean,
    val onBack: () -> Unit,
    val onSelectTheme: (ReaderTheme) -> Unit,
    val onSelectMotionCuesMode: (MotionCuesMode) -> Unit = {},
    val onOpenChat: () -> Unit = {},
    val onOpenMenu: () -> Unit,
    val onDismissMenu: () -> Unit,
    val onReEnrich: (String) -> Unit,
    val onRetryEnrichment: () -> Unit,
    val onToggleRead: () -> Unit,
    val onResetProgress: () -> Unit,
    val onPublish: (() -> Unit)?,
    val onDelete: () -> Unit
)

private const val COPY_FEEDBACK_MS = 1500L

@file:Suppress("TooManyFunctions")

package ru.tinyops.deepreader.ui.library

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.library.LibraryFilter
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.sync.SyncStatus
import ru.tinyops.deepreader.ui.components.MarkdownBudgetBanner
import ru.tinyops.deepreader.ui.components.SearchGlyph
import ru.tinyops.deepreader.ui.theme.LocalReducedMotion
import ru.tinyops.deepreader.ui.theme.motionPolicy

/**
 * The article library: the signed-in home screen.
 *
 * The list is a reactive projection of Room, so background syncs and optimistic
 * actions update it without a reload. Pull-to-refresh runs the shared sync
 * engine in server mode and wakes the on-device pipeline in standalone mode;
 * adding an article opens [AddArticleSheet] in URL, text, or YouTube mode.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onOpenArticle: (String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenModelSettings: () -> Unit = {},
    onOpenAudioSettings: () -> Unit = {},
    viewModel: LibraryViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var addSheetOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(viewModel, listState) {
        viewModel.titleQuery.drop(1).collect {
            listState.requestScrollToItem(0)
        }
    }
    val requestNotificationPermission = rememberNotificationPermissionRequest()
    ProcessingSyncEffect(state = state, onPoll = viewModel::syncProcessing)
    LibraryScrollToTopEffect(
        events = viewModel.events,
        topItemKey = firstLibraryItemKey(state),
        listState = listState
    )
    val actions = rememberArticleCardActions(onOpenArticle = onOpenArticle, viewModel = viewModel)
    val transcriptionActions = rememberTranscriptionJobActions(viewModel = viewModel)

    Column(modifier = modifier.fillMaxSize()) {
        LibrarySearchHeader(
            state = state,
            viewModel = viewModel,
            onOpenModelSettings = onOpenModelSettings,
            onAdd = { addSheetOpen = true }
        )
        if (state.budgetBannerVisible) {
            MarkdownBudgetBanner(
                status = state.budget,
                onDismiss = viewModel::dismissBudgetBanner,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }
        if (state.hasDiscussions || state.hasVideo) {
            FilterGroup(
                state = state,
                onSelect = viewModel::selectFilter,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }
        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = viewModel::refresh,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            LibraryList(
                state = state,
                listState = listState,
                actions = actions,
                transcriptionActions = transcriptionActions,
                onAdd = { addSheetOpen = true },
                onCancelPending = viewModel::cancelPendingAdd,
                loadRawResponse = viewModel::loadRawResponse
            )
        }
    }

    if (addSheetOpen) {
        AddArticleSheetHost(
            state = state,
            viewModel = viewModel,
            requestNotificationPermission = requestNotificationPermission,
            onDismiss = { addSheetOpen = false },
            onOpenAudioSettings = {
                addSheetOpen = false
                onOpenAudioSettings()
            }
        )
    }
}

@Composable
private fun rememberArticleCardActions(
    onOpenArticle: (String) -> Unit,
    viewModel: LibraryViewModel
): ArticleCardActions = remember(onOpenArticle, viewModel) {
    ArticleCardActions(
        onOpen = onOpenArticle,
        onTogglePin = viewModel::setPinned,
        onSetRead = viewModel::setRead,
        onResetProgress = viewModel::resetProgress,
        onRetry = viewModel::retry,
        onDelete = viewModel::deleteArticle
    )
}

@Composable
private fun rememberTranscriptionJobActions(viewModel: LibraryViewModel): TranscriptionJobActions =
    remember(viewModel) {
        TranscriptionJobActions(
            onCancel = viewModel::cancelTranscription,
            onRetry = viewModel::retryTranscription,
            onDismiss = viewModel::dismissTranscription
        )
    }

/** Hosts the add sheet and asks for notifications before the first transcription. */
@Composable
private fun AddArticleSheetHost(
    state: LibraryUiState,
    viewModel: LibraryViewModel,
    requestNotificationPermission: () -> Unit,
    onDismiss: () -> Unit,
    onOpenAudioSettings: () -> Unit
) {
    AddArticleSheet(
        budget = state.budget,
        isAudioConfigured = state.isAudioConfigured,
        onDismiss = onDismiss,
        onSubmitUrl = viewModel::addUrl,
        onSubmitText = viewModel::addText,
        onSubmitYouTube = { url ->
            requestNotificationPermission()
            viewModel.addYouTube(url)
        },
        onOpenAudioSettings = onOpenAudioSettings
    )
}

/**
 * Asks for the notification permission on Android 13 and later before the first
 * transcription starts. A denied permission only silences the progress
 * notification; the foreground service keeps working.
 */
@Composable
private fun rememberNotificationPermissionRequest(): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    return remember(context, launcher) {
        {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !granted) {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@Composable
private fun LibraryList(
    state: LibraryUiState,
    listState: LazyListState,
    actions: ArticleCardActions,
    transcriptionActions: TranscriptionJobActions,
    onAdd: () -> Unit,
    onCancelPending: (Long) -> Unit,
    loadRawResponse: suspend (String) -> RawResponseResult
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val noQueuedCards = state.pendingItems.isEmpty() && state.transcriptionJobs.isEmpty()
        val waitingForSync = !state.searchingTitles && state.totalCount == 0 &&
            noQueuedCards && state.syncStatus == SyncStatus.Syncing
        when {
            state.initialLoading || waitingForSync -> {
                items(SKELETON_COUNT) { SkeletonCard() }
            }
            state.items.isEmpty() && noQueuedCards -> item {
                when {
                    state.searchingTitles -> FilteredEmptyState(message = stringResource(R.string.library_search_empty))
                    state.totalCount > 0 -> FilteredEmptyState()
                    else -> EmptyLibrary(onAdd = onAdd)
                }
            }
            else -> {
                items(state.transcriptionJobs, key = { "job-${it.id}" }) { job ->
                    TranscriptionJobCard(job = job, actions = transcriptionActions)
                }
                items(state.pendingItems, key = { "pending-${it.outboxId}" }) { item ->
                    PendingArticleCard(item = item, onCancel = { onCancelPending(item.outboxId) })
                }
                items(state.items, key = { it.article.id }) { item ->
                    ArticleCard(
                        item = item,
                        actions = actions,
                        loadRawResponse = loadRawResponse
                    )
                }
            }
        }
    }
}

@Composable
private fun LibrarySearchHeader(
    state: LibraryUiState,
    viewModel: LibraryViewModel,
    onOpenModelSettings: () -> Unit,
    onAdd: () -> Unit
) {
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val titleQuery by viewModel.titleQuery.collectAsStateWithLifecycle()
    val recentSearches by viewModel.recentSearches.collectAsStateWithLifecycle(initialValue = emptyList())
    LibraryHeader(
        state = state,
        searchOpen = searchOpen,
        onRefresh = viewModel::refresh,
        onToggleSearch = {
            searchOpen = !searchOpen
            if (!searchOpen) viewModel.setTitleQuery("")
        },
        onOpenModelSettings = onOpenModelSettings,
        onAdd = onAdd
    )
    if (searchOpen) {
        LibrarySearchBar(
            query = titleQuery,
            recentSearches = recentSearches,
            onQueryChange = viewModel::setTitleQuery,
            onSubmit = viewModel::submitTitleSearch,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun LibraryHeader(
    state: LibraryUiState,
    searchOpen: Boolean,
    onRefresh: () -> Unit,
    onToggleSearch: () -> Unit,
    onOpenModelSettings: () -> Unit,
    onAdd: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.library_title),
                style = MaterialTheme.typography.headlineSmall
            )
            if (state.mode == AppMode.LOCAL) {
                LocalStatusLine(state = state, onOpenModelSettings = onOpenModelSettings)
            } else {
                SyncStatusLine(status = state.syncStatus, lastSyncedAt = state.lastSyncedAt)
            }
        }
        val syncDescription = syncNowLabel(local = state.mode == AppMode.LOCAL)
        IconButton(
            onClick = onRefresh,
            enabled = !state.refreshing && (state.mode == AppMode.LOCAL || state.syncStatus != SyncStatus.Offline),
            modifier = Modifier.semantics { contentDescription = syncDescription }
        ) {
            RefreshGlyph(modifier = Modifier.size(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val searchDescription = stringResource(
            if (searchOpen) R.string.library_search_close else R.string.library_search_open
        )
        IconButton(
            onClick = onToggleSearch,
            modifier = Modifier.semantics { contentDescription = searchDescription }
        ) {
            SearchGlyph(modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Button(onClick = onAdd) {
            PlusGlyph(modifier = Modifier.size(18.dp), color = MaterialTheme.colorScheme.onPrimary)
            Spacer(Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.library_add),
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

@Composable
private fun FilterGroup(state: LibraryUiState, onSelect: (LibraryFilter) -> Unit, modifier: Modifier = Modifier) {
    val filters = availableLibraryFilters(hasDiscussions = state.hasDiscussions, hasVideo = state.hasVideo)
    val labels = filters.map { filter ->
        val labelRes = when (filter) {
            LibraryFilter.ALL -> R.string.library_filter_all
            LibraryFilter.ARTICLES -> R.string.library_filter_articles
            LibraryFilter.DISCUSSIONS -> R.string.library_filter_comments
            LibraryFilter.VIDEOS -> R.string.library_filter_video
        }
        stringResource(labelRes)
    }
    val groupLabel = stringResource(R.string.library_filter_group)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup()
            .semantics { contentDescription = groupLabel },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        filters.forEachIndexed { index, filter ->
            val selected = state.filter == filter
            val contentColor = if (selected) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
            Row(
                modifier = Modifier
                    .weight(if (selected) 2.2f else 1f)
                    .clip(CircleShape)
                    .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(filter) })
                    .height(36.dp)
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (filter) {
                    LibraryFilter.ALL -> BookGlyph(modifier = Modifier.size(18.dp), color = contentColor)
                    LibraryFilter.ARTICLES -> FileTextGlyph(modifier = Modifier.size(18.dp), color = contentColor)
                    LibraryFilter.DISCUSSIONS -> MessagesGlyph(modifier = Modifier.size(18.dp), color = contentColor)
                    LibraryFilter.VIDEOS -> VideoPlayGlyph(modifier = Modifier.size(18.dp), color = contentColor)
                }
                if (selected) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = labels[index],
                        style = MaterialTheme.typography.labelLarge,
                        color = contentColor,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun SkeletonCard() {
    val reduced = LocalReducedMotion.current
    val pulse = if (reduced) {
        0.35f
    } else {
        val transition = rememberInfiniteTransition(label = "skeleton")
        val value by transition.animateFloat(
            initialValue = 0.2f,
            targetValue = 0.5f,
            animationSpec = infiniteRepeatable(tween(durationMillis = 1100), RepeatMode.Reverse),
            label = "skeleton-alpha"
        )
        value
    }
    val placeholder = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = pulse)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(16.dp)
    ) {
        Box(
            Modifier
                .fillMaxWidth(0.72f)
                .height(16.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(placeholder)
        )
        Box(
            Modifier
                .padding(top = 10.dp)
                .fillMaxWidth(0.36f)
                .height(11.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(placeholder)
        )
    }
}

@Composable
private fun EmptyLibrary(onAdd: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            BookGlyph(modifier = Modifier.size(30.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            text = stringResource(R.string.library_empty_title),
            style = MaterialTheme.typography.titleMedium
        )
        Text(
            text = stringResource(R.string.library_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        TextButton(onClick = onAdd) {
            PlusGlyph(modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.library_add))
        }
    }
}

@Composable
private fun FilteredEmptyState(message: String = stringResource(R.string.library_empty_filtered)) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 48.dp)
    )
}

@Composable
private fun syncNowLabel(local: Boolean): String = stringResource(
    if (local) R.string.library_process_now else R.string.library_sync_now
)

@Composable
private fun ProcessingSyncEffect(state: LibraryUiState, onPoll: suspend () -> Unit) {
    val shouldPoll = state.mode == AppMode.SERVER &&
        state.hasProcessingArticles &&
        state.syncStatus != SyncStatus.Offline
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(shouldPoll, lifecycleOwner) {
        if (!shouldPoll) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                delay(PROCESSING_POLL_INTERVAL_MS)
                onPoll()
            }
        }
    }
}

@Composable
private fun LibraryScrollToTopEffect(events: Flow<LibraryEvent>, topItemKey: String?, listState: LazyListState) {
    val smooth = motionPolicy(LocalReducedMotion.current).smoothScroll
    val latestTopKey by rememberUpdatedState(topItemKey)
    var scrollTrigger by remember { mutableIntStateOf(0) }

    LaunchedEffect(events) {
        events.collect { event ->
            when (event) {
                LibraryEvent.ScrollToTop -> scrollTrigger++
            }
        }
    }

    LaunchedEffect(scrollTrigger) {
        if (scrollTrigger == 0) return@LaunchedEffect
        val beforeKey = latestTopKey
        scrollListToTop(listState, smooth)
        // Room emits the new row slightly after the write finishes; if it lands
        // at index 0 after the initial scroll, Compose anchors on the old first
        // item and shifts the new row above the viewport.
        if (latestTopKey == beforeKey) {
            withTimeoutOrNull(SCROLL_SETTLE_TIMEOUT_MS) {
                snapshotFlow { latestTopKey }.first { it != beforeKey }
            }?.let {
                scrollListToTop(listState, smooth)
            }
        }
    }
}

private suspend fun scrollListToTop(listState: LazyListState, smooth: Boolean) {
    if (smooth) listState.animateScrollToItem(0) else listState.scrollToItem(0)
}

internal fun firstLibraryItemKey(state: LibraryUiState): String? = when {
    state.transcriptionJobs.isNotEmpty() -> "job-${state.transcriptionJobs.first().id}"
    state.pendingItems.isNotEmpty() -> "pending-${state.pendingItems.first().outboxId}"
    state.items.isNotEmpty() -> state.items.first().article.id
    else -> null
}

private const val SKELETON_COUNT = 4
private const val PROCESSING_POLL_INTERVAL_MS = 4_000L
private const val SCROLL_SETTLE_TIMEOUT_MS = 500L

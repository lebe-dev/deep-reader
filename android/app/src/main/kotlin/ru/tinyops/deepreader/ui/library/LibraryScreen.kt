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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.library.LibraryFilter
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.sync.SyncStatus
import ru.tinyops.deepreader.ui.components.ExpressiveButtonGroup
import ru.tinyops.deepreader.ui.components.ExpressiveSplitButton
import ru.tinyops.deepreader.ui.components.MarkdownBudgetBanner
import ru.tinyops.deepreader.ui.theme.LocalReducedMotion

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
    var sheetMode by rememberSaveable { mutableStateOf<AddArticleMode?>(null) }
    val requestNotificationPermission = rememberNotificationPermissionRequest()
    val actions = remember(onOpenArticle, viewModel) {
        ArticleCardActions(
            onOpen = onOpenArticle,
            onTogglePin = viewModel::setPinned,
            onSetRead = viewModel::setRead,
            onResetProgress = viewModel::resetProgress,
            onRetry = viewModel::retry,
            onDelete = viewModel::deleteArticle
        )
    }
    val transcriptionActions = remember(viewModel) {
        TranscriptionJobActions(
            onCancel = viewModel::cancelTranscription,
            onRetry = viewModel::retryTranscription,
            onDismiss = viewModel::dismissTranscription
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        LibraryHeader(
            state = state,
            onRefresh = viewModel::refresh,
            onOpenModelSettings = onOpenModelSettings,
            onAddUrl = { sheetMode = AddArticleMode.URL },
            onAddText = { sheetMode = AddArticleMode.TEXT },
            onAddYouTube = { sheetMode = AddArticleMode.YOUTUBE }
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
        if (state.hasDiscussions || state.hasAudio) {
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
                actions = actions,
                transcriptionActions = transcriptionActions,
                onAddArticle = { sheetMode = AddArticleMode.URL },
                onCancelPending = viewModel::cancelPendingAdd,
                loadRawResponse = viewModel::loadRawResponse
            )
        }
    }

    sheetMode?.let { mode ->
        AddArticleSheetHost(
            mode = mode,
            state = state,
            viewModel = viewModel,
            requestNotificationPermission = requestNotificationPermission,
            onDismiss = { sheetMode = null },
            onOpenAudioSettings = {
                sheetMode = null
                onOpenAudioSettings()
            }
        )
    }
}

/** Hosts the add sheet and asks for notifications before the first transcription. */
@Composable
private fun AddArticleSheetHost(
    mode: AddArticleMode,
    state: LibraryUiState,
    viewModel: LibraryViewModel,
    requestNotificationPermission: () -> Unit,
    onDismiss: () -> Unit,
    onOpenAudioSettings: () -> Unit
) {
    AddArticleSheet(
        mode = mode,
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
    actions: ArticleCardActions,
    transcriptionActions: TranscriptionJobActions,
    onAddArticle: () -> Unit,
    onCancelPending: (Long) -> Unit,
    loadRawResponse: suspend (String) -> RawResponseResult
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val noQueuedCards = state.pendingItems.isEmpty() && state.transcriptionJobs.isEmpty()
        when {
            state.initialLoading ||
                (state.totalCount == 0 && noQueuedCards && state.syncStatus == SyncStatus.Syncing) -> {
                items(SKELETON_COUNT) { SkeletonCard() }
            }
            state.items.isEmpty() && noQueuedCards && state.totalCount > 0 -> item {
                FilteredEmptyState()
            }
            state.items.isEmpty() && noQueuedCards -> item {
                EmptyLibrary(onAddArticle = onAddArticle)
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
private fun LibraryHeader(
    state: LibraryUiState,
    onRefresh: () -> Unit,
    onOpenModelSettings: () -> Unit,
    onAddUrl: () -> Unit,
    onAddText: () -> Unit,
    onAddYouTube: () -> Unit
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
        ExpressiveSplitButton(
            primaryLabel = stringResource(R.string.library_add_article),
            onPrimaryClick = onAddUrl,
            trailingContentDescription = stringResource(R.string.library_more_add_options),
            leadingIcon = {
                PlusGlyph(modifier = Modifier.size(18.dp), color = MaterialTheme.colorScheme.onPrimary)
            }
        ) { dismiss ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.library_add_article)) },
                leadingIcon = { PlusGlyph(modifier = Modifier.size(18.dp)) },
                onClick = {
                    dismiss()
                    onAddUrl()
                }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.library_add_text)) },
                leadingIcon = { FileTextGlyph(modifier = Modifier.size(18.dp)) },
                onClick = {
                    dismiss()
                    onAddText()
                }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.library_add_youtube)) },
                leadingIcon = { VideoPlayGlyph(modifier = Modifier.size(18.dp)) },
                onClick = {
                    dismiss()
                    onAddYouTube()
                }
            )
        }
    }
}

@Composable
private fun FilterGroup(state: LibraryUiState, onSelect: (LibraryFilter) -> Unit, modifier: Modifier = Modifier) {
    val filters = availableLibraryFilters(hasDiscussions = state.hasDiscussions, hasAudio = state.hasAudio)
    val labels = filters.map { filter ->
        val labelRes = when (filter) {
            LibraryFilter.ALL -> R.string.library_filter_all
            LibraryFilter.ARTICLES -> R.string.library_filter_articles
            LibraryFilter.DISCUSSIONS -> R.string.library_filter_discussions
            LibraryFilter.AUDIO -> R.string.library_filter_audio
        }
        stringResource(labelRes)
    }
    val groupLabel = stringResource(R.string.library_filter_group)
    ExpressiveButtonGroup(
        options = labels,
        selectedIndex = filters.indexOf(state.filter).coerceAtLeast(0),
        onSelect = { index -> onSelect(filters[index]) },
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = groupLabel }
    )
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
private fun EmptyLibrary(onAddArticle: () -> Unit) {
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
        TextButton(onClick = onAddArticle) {
            PlusGlyph(modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.library_add_article))
        }
    }
}

@Composable
private fun FilteredEmptyState() {
    Text(
        text = stringResource(R.string.library_empty_filtered),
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

private const val SKELETON_COUNT = 4

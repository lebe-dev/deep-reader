package ru.tinyops.deepreader.ui.library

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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.library.LibraryFilter
import ru.tinyops.deepreader.data.sync.SyncStatus
import ru.tinyops.deepreader.ui.components.ExpressiveButtonGroup
import ru.tinyops.deepreader.ui.components.ExpressiveLoadingIndicator
import ru.tinyops.deepreader.ui.components.ExpressiveSplitButton
import ru.tinyops.deepreader.ui.components.MarkdownBudgetBanner
import ru.tinyops.deepreader.ui.theme.LocalReducedMotion

/**
 * The article library: the signed-in home screen.
 *
 * The list is a reactive projection of Room, so background syncs and optimistic
 * actions update it without a reload. Pull-to-refresh runs the shared sync
 * engine; adding an article opens [AddArticleSheet] in URL or text mode.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onOpenArticle: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: LibraryViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var sheetMode by rememberSaveable { mutableStateOf<AddArticleMode?>(null) }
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

    Column(modifier = modifier.fillMaxSize()) {
        LibraryHeader(
            state = state,
            onRefresh = viewModel::refresh,
            onAddUrl = { sheetMode = AddArticleMode.URL },
            onAddText = { sheetMode = AddArticleMode.TEXT }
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
        if (state.hasDiscussions) {
            FilterGroup(
                selected = state.filter,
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
                onAddArticle = { sheetMode = AddArticleMode.URL },
                onCancelPending = viewModel::cancelPendingAdd,
                loadRawResponse = viewModel::loadRawResponse
            )
        }
    }

    sheetMode?.let { mode ->
        AddArticleSheet(
            mode = mode,
            budget = state.budget,
            onDismiss = { sheetMode = null },
            onSubmitUrl = viewModel::addUrl,
            onSubmitText = viewModel::addText
        )
    }
}

@Composable
private fun LibraryList(
    state: LibraryUiState,
    actions: ArticleCardActions,
    onAddArticle: () -> Unit,
    onCancelPending: (Long) -> Unit,
    loadRawResponse: suspend (String) -> RawResponseResult
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        when {
            state.initialLoading ||
                (state.totalCount == 0 && state.pendingItems.isEmpty() && state.syncStatus == SyncStatus.Syncing) -> {
                items(SKELETON_COUNT) { SkeletonCard() }
            }
            state.items.isEmpty() && state.pendingItems.isEmpty() && state.totalCount > 0 -> item {
                FilteredEmptyState()
            }
            state.items.isEmpty() && state.pendingItems.isEmpty() -> item {
                EmptyLibrary(onAddArticle = onAddArticle)
            }
            else -> {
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
private fun LibraryHeader(state: LibraryUiState, onRefresh: () -> Unit, onAddUrl: () -> Unit, onAddText: () -> Unit) {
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
            SyncStatusLine(status = state.syncStatus, lastSyncedAt = state.lastSyncedAt)
        }
        val syncDescription = syncNowLabel()
        IconButton(
            onClick = onRefresh,
            enabled = state.syncStatus != SyncStatus.Offline && !state.refreshing,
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
        }
    }
}

@Composable
private fun SyncStatusLine(status: SyncStatus, lastSyncedAt: String?) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        when (status) {
            SyncStatus.Offline -> {
                WifiOffGlyph(modifier = Modifier.size(14.dp), color = color)
                StatusText(stringResource(R.string.library_sync_offline))
            }
            SyncStatus.Syncing -> {
                ExpressiveLoadingIndicator(size = 12.dp)
                StatusText(stringResource(R.string.library_sync_syncing))
            }
            is SyncStatus.Pending -> {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                )
                StatusText(pluralStringResource(R.plurals.library_sync_pending, status.count, status.count))
            }
            SyncStatus.Synced -> {
                if (lastSyncedAt != null) {
                    StatusText(stringResource(R.string.library_sync_synced))
                }
            }
        }
    }
}

@Composable
private fun StatusText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun FilterGroup(selected: LibraryFilter, onSelect: (LibraryFilter) -> Unit, modifier: Modifier = Modifier) {
    val labels = listOf(
        stringResource(R.string.library_filter_all),
        stringResource(R.string.library_filter_articles),
        stringResource(R.string.library_filter_discussions)
    )
    val groupLabel = stringResource(R.string.library_filter_group)
    ExpressiveButtonGroup(
        options = labels,
        selectedIndex = selected.ordinal,
        onSelect = { index -> onSelect(libraryFilterValues[index]) },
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
private fun syncNowLabel(): String = stringResource(R.string.library_sync_now)

private val libraryFilterValues = LibraryFilter.entries

private const val SKELETON_COUNT = 4

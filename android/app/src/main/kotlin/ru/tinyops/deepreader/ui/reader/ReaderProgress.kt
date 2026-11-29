package ru.tinyops.deepreader.ui.reader

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop

/**
 * Restores the saved reading position and reports forward movement.
 *
 * The position is the first visible block that carries text, which is also the
 * block the restore scrolls back to the top. Tracking is armed only after the
 * restored layout settles, because the first visible-items snapshot describes
 * the viewport, not reading. The snapshot collector is cancelled with the
 * composition, and a pending write is flushed when the app leaves the
 * foreground, so leaving the article or the process being stopped never drops
 * the position.
 */
@Composable
internal fun ReaderProgressEffects(
    articleId: String,
    state: ReaderUiState,
    listState: LazyListState,
    viewModel: ReaderViewModel
) {
    var armed by remember(articleId) { mutableStateOf(false) }
    val items by rememberUpdatedState(state.items)
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(articleId, state.load, state.items.isEmpty()) {
        if (armed || state.load !is ReaderLoad.Ready || items.isEmpty()) return@LaunchedEffect
        val position = state.article.progress?.position ?: 0
        if (position > 0) {
            val targetIndex = readerItemIndexForPosition(items, position)
            listState.scrollToItem(targetIndex)
            withFrameNanos { }
            val targetItem = items.getOrNull(targetIndex)
            val itemInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex }
            if (targetItem != null && itemInfo != null && position > targetItem.firstTokenIndex) {
                val offset = readerScrollOffsetForPosition(targetItem, position, itemInfo.size)
                if (offset > 0) listState.scrollToItem(targetIndex, offset)
            }
        }
        // Two frames let the restored scroll and the text layout settle.
        withFrameNanos { }
        withFrameNanos { }
        armed = true
    }

    LaunchedEffect(articleId, armed) {
        if (!armed) return@LaunchedEffect
        snapshotFlow {
            val visible = listState.layoutInfo.visibleItemsInfo.map {
                ReaderVisibleItem(index = it.index, offset = it.offset, size = it.size)
            }
            readerProgressPositionFromItems(items, visible, atEnd = !listState.canScrollForward)
        }
            .distinctUntilChanged()
            .drop(1)
            .collect { tokenIndex -> viewModel.reportProgress(tokenIndex) }
    }

    DisposableEffect(articleId, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) viewModel.flushProgress()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.flushProgress()
        }
    }
}

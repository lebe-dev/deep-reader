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
 *
 * Returns whether the restore settled, so the chrome can withhold controls that
 * describe the reading position until the saved one is on screen.
 */
@Composable
internal fun ReaderProgressEffects(
    articleId: String,
    state: ReaderUiState,
    listState: LazyListState,
    viewModel: ReaderViewModel,
    readBackground: ReaderReadBackground
): Boolean {
    var armed by remember(articleId) { mutableStateOf(false) }
    val items by rememberUpdatedState(state.items)
    val currentBackground by rememberUpdatedState(readBackground)
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(articleId, state.load, state.items.isEmpty()) {
        if (armed || state.load !is ReaderLoad.Ready || items.isEmpty()) return@LaunchedEffect
        val position = state.article.progress?.position ?: 0
        if (position > 0) listState.scrollToReadingPosition(items, position)
        // Two frames let the restored scroll and the text layout settle.
        withFrameNanos { }
        withFrameNanos { }
        armed = true
    }

    LaunchedEffect(articleId, armed) {
        if (!armed) return@LaunchedEffect
        var previousIndex = listState.firstVisibleItemIndex
        var previousOffset = listState.firstVisibleItemScrollOffset
        snapshotFlow {
            val visible = listState.layoutInfo.visibleItemsInfo.map {
                ReaderVisibleItem(index = it.index, offset = it.offset, size = it.size)
            }
            val position = readerProgressPositionFromItems(items, visible, atEnd = !listState.canScrollForward)
            val scrollIndex = listState.firstVisibleItemIndex
            val scrollOffset = listState.firstVisibleItemScrollOffset
            ReaderProgressSample(position, scrollIndex, scrollOffset, listState.isScrollInProgress)
        }.drop(1).collect { sample ->
            val down = sample.index > previousIndex ||
                (sample.index == previousIndex && sample.offset > previousOffset)
            val boundary = if (down && sample.scrolling) {
                withFrameNanos { }
                currentBackground.firstFullyVisibleLine()
            } else {
                null
            }
            viewModel.reportProgress(sample.position, boundary)
            previousIndex = sample.index
            previousOffset = sample.offset
        }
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

    return armed
}

/**
 * Scrolls the list to the row that covers [position], landing inside a tall
 * block when the position falls in its middle.
 */
internal suspend fun LazyListState.scrollToReadingPosition(
    items: List<ReaderListItem>,
    position: Int,
    smooth: Boolean = false
) {
    if (position <= 0 || items.isEmpty()) return
    val targetIndex = readerItemIndexForPosition(items, position)
    if (smooth) animateScrollToItem(targetIndex) else scrollToItem(targetIndex)
    withFrameNanos { }
    val targetItem = items.getOrNull(targetIndex) ?: return
    val itemInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex } ?: return
    if (position <= targetItem.firstTokenIndex) return
    val offset = readerScrollOffsetForPosition(targetItem, position, itemInfo.size)
    if (offset <= 0) return
    if (smooth) animateScrollToItem(targetIndex, offset) else scrollToItem(targetIndex, offset)
}

private data class ReaderProgressSample(val position: Int, val index: Int, val offset: Int, val scrolling: Boolean)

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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop

/**
 * Restores the saved reading position and reports forward movement.
 *
 * Tracking is armed only after the restored layout settles, because the first
 * visible-items snapshot describes the viewport, not reading. The snapshot
 * collector is cancelled with the composition, so leaving the article drops a
 * pending debounce instead of writing the position onto another article.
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

    LaunchedEffect(articleId, state.load) {
        if (armed || state.load !is ReaderLoad.Ready || items.isEmpty()) return@LaunchedEffect
        val position = state.article.progress?.position ?: 0
        if (position > 0) {
            listState.scrollToItem(readerItemIndexForPosition(items, position))
        }
        // Two frames let the restored scroll and the text layout settle.
        withFrameNanos { }
        withFrameNanos { }
        armed = true
    }

    LaunchedEffect(articleId, armed) {
        if (!armed) return@LaunchedEffect
        snapshotFlow {
            val visible = listState.layoutInfo.visibleItemsInfo
            visible.maxOfOrNull { info -> items.getOrNull(info.index)?.lastTokenIndex ?: 0 } ?: 0
        }
            .distinctUntilChanged()
            .drop(1)
            .collect { tokenIndex -> viewModel.reportProgress(tokenIndex) }
    }

    DisposableEffect(articleId) {
        onDispose { viewModel.cancelProgress() }
    }
}

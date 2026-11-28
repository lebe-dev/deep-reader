package ru.tinyops.deepreader.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.data.sync.SyncStatus
import ru.tinyops.deepreader.ui.components.ExpressiveLoadingIndicator

/**
 * The standalone status line: processing progress, the offline queue, or the
 * missing provider hint that opens the model settings.
 */
@Composable
internal fun LocalStatusLine(state: LibraryUiState, onOpenModelSettings: () -> Unit) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val status = localLibraryStatus(
        hasActiveProvider = state.hasActiveLocalProvider,
        pipelineRunning = state.localPipelineActive,
        queuedCount = state.localQueuedCount,
        online = state.syncStatus != SyncStatus.Offline
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        when (status) {
            LocalLibraryStatus.NoProvider -> TextButton(onClick = onOpenModelSettings) {
                Text(
                    text = stringResource(R.string.library_local_no_provider),
                    style = MaterialTheme.typography.labelSmall
                )
            }
            LocalLibraryStatus.Idle -> {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                )
                StatusText(stringResource(R.string.library_local_idle))
            }
            is LocalLibraryStatus.Processing -> {
                ExpressiveLoadingIndicator(size = 12.dp)
                StatusText(pluralStringResource(R.plurals.library_local_processing, status.count, status.count))
            }
            is LocalLibraryStatus.Queued -> {
                WifiOffGlyph(modifier = Modifier.size(14.dp), color = color)
                StatusText(pluralStringResource(R.plurals.library_local_queued, status.count, status.count))
            }
        }
    }
}

@Composable
internal fun SyncStatusLine(status: SyncStatus, lastSyncedAt: String?) {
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
internal fun StatusText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

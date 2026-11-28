package ru.tinyops.deepreader.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import java.util.Locale
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.data.prefs.AppMode

/**
 * Cache metrics and the maintenance actions for the current mode.
 *
 * Standalone installs only expose the image cache: the cached article bodies
 * are the library itself and must never be wiped by a cache action.
 */
@Composable
internal fun StorageSettingsSection(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    modifier: Modifier = Modifier
) {
    val local = state.mode == AppMode.LOCAL
    var confirmingClear by remember { mutableStateOf(false) }
    var confirmingResync by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { onEvent(SettingsEvent.Storage.Refresh) }

    SettingsSectionScaffold(modifier = modifier) {
        SettingsSectionHeader(
            title = stringResource(R.string.settings_storage_title),
            description = stringResource(R.string.settings_storage_description)
        )
        StorageMetricsCard(state)
        if (local) {
            ClearImagesCard(state = state, onClear = { confirmingClear = true })
        } else {
            OfflineDownloadCard(state = state, onEvent = onEvent)
            ClearCacheCard(state = state, onClear = { confirmingClear = true })
            ResyncCard(state = state, onResync = { confirmingResync = true })
        }
    }
    if (confirmingClear) {
        ClearCacheDialog(local = local, onConfirm = {
            confirmingClear = false
            onEvent(SettingsEvent.Storage.ClearCache)
        }, onDismiss = { confirmingClear = false })
    }
    if (confirmingResync) {
        SettingsConfirmDialog(
            title = stringResource(R.string.settings_full_resync_title),
            body = stringResource(R.string.settings_full_resync_body),
            confirmLabel = stringResource(R.string.settings_confirm_resync),
            onConfirm = {
                confirmingResync = false
                onEvent(SettingsEvent.Storage.FullResync)
            },
            onDismiss = { confirmingResync = false }
        )
    }
}

@Composable
private fun ClearImagesCard(state: SettingsUiState, onClear: () -> Unit) {
    SettingsGroupCard {
        SettingsLabel(stringResource(R.string.settings_storage_clear_images))
        SettingsHint(stringResource(R.string.settings_storage_clear_images_hint))
        OutlinedButton(
            onClick = onClear,
            enabled = state.task == null && state.storage.loaded
        ) {
            Text(text = stringResource(R.string.settings_storage_clear_images))
        }
    }
}

@Composable
private fun ClearCacheCard(state: SettingsUiState, onClear: () -> Unit) {
    SettingsGroupCard {
        SettingsLabel(stringResource(R.string.settings_storage_clear))
        SettingsHint(stringResource(R.string.settings_storage_clear_hint))
        OutlinedButton(
            onClick = onClear,
            enabled = state.task == null && state.storage.loaded
        ) {
            Text(text = stringResource(R.string.settings_storage_clear))
        }
    }
}

@Composable
private fun ResyncCard(state: SettingsUiState, onResync: () -> Unit) {
    SettingsGroupCard {
        SettingsLabel(stringResource(R.string.settings_storage_resync))
        SettingsHint(stringResource(R.string.settings_storage_resync_hint))
        OutlinedButton(
            onClick = onResync,
            enabled = state.task == null
        ) {
            Text(text = stringResource(R.string.settings_storage_resync))
        }
    }
}

@Composable
private fun ClearCacheDialog(local: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    SettingsConfirmDialog(
        title = stringResource(
            if (local) R.string.settings_clear_image_cache_title else R.string.settings_clear_cache_title
        ),
        body = stringResource(
            if (local) R.string.settings_clear_image_cache_body else R.string.settings_clear_cache_body
        ),
        confirmLabel = stringResource(
            if (local) R.string.settings_confirm_clear_images else R.string.settings_confirm_clear
        ),
        onConfirm = onConfirm,
        onDismiss = onDismiss
    )
}

@Composable
private fun OfflineDownloadCard(state: SettingsUiState, onEvent: (SettingsEvent) -> Unit) {
    SettingsGroupCard {
        SettingsLabel(stringResource(R.string.settings_storage_download))
        SettingsHint(stringResource(R.string.settings_storage_download_hint))
        OutlinedButton(
            onClick = { onEvent(SettingsEvent.Storage.DownloadAllOffline) },
            enabled = state.task == null && state.storage.loaded
        ) {
            Text(
                text = stringResource(
                    if (state.task == SettingsTask.DOWNLOAD_OFFLINE) {
                        R.string.settings_storage_downloading
                    } else {
                        R.string.settings_storage_download
                    }
                )
            )
        }
        state.offlineDownload?.let { progress ->
            SettingsHint(
                stringResource(
                    R.string.settings_storage_download_progress,
                    progress.done,
                    progress.total
                )
            )
        }
    }
}

@Composable
private fun StorageMetricsCard(state: SettingsUiState) {
    SettingsGroupCard {
        if (!state.storage.loaded) {
            SettingsHint(stringResource(R.string.settings_storage_not_measured))
            return@SettingsGroupCard
        }
        MetricRow(stringResource(R.string.settings_storage_articles), state.storage.articles.toString())
        MetricRow(stringResource(R.string.settings_storage_bodies), state.storage.payloads.toString())
        MetricRow(stringResource(R.string.settings_storage_pending), state.storage.pendingWrites.toString())
        MetricRow(stringResource(R.string.settings_storage_database), formatBytes(state.storage.databaseBytes))
        MetricRow(stringResource(R.string.settings_storage_images), formatBytes(state.storage.imageCacheBytes))
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(text = value, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Human file size for the storage metrics. */
internal fun formatBytes(bytes: Long): String = when {
    bytes <= 0L -> "0 KB"
    bytes < KIB -> "$bytes B"
    bytes < MIB -> String.format(Locale.getDefault(), "%.1f KB", bytes / KIB.toDouble())
    else -> String.format(Locale.getDefault(), "%.1f MB", bytes / MIB.toDouble())
}

private const val KIB = 1024L
private const val MIB = 1024L * 1024L

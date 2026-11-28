package ru.tinyops.deepreader.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.unit.dp
import java.util.Locale
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.data.backup.BackupExporter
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
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(BACKUP_MIME_TYPE)
    ) { uri -> if (uri != null) onEvent(SettingsEvent.Storage.ExportBackup(uri)) }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) onEvent(SettingsEvent.Storage.InspectBackup(uri)) }
    LaunchedEffect(Unit) { onEvent(SettingsEvent.Storage.Refresh) }

    SettingsSectionScaffold(modifier = modifier) {
        SettingsSectionHeader(
            title = stringResource(R.string.settings_storage_title),
            description = stringResource(R.string.settings_storage_description)
        )
        StorageMetricsCard(state)
        BackupCard(
            state = state,
            onExport = { exportLauncher.launch(BackupExporter.suggestedFileName()) },
            onImport = { importLauncher.launch(backupMimeTypes) }
        )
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
    state.backupPreview?.let { selection ->
        BackupImportDialog(
            selection = selection,
            settingsDefaultOn = state.storage.loaded && state.storage.articles == 0,
            onConfirm = { options -> onEvent(SettingsEvent.Storage.ImportBackup(selection.uri, options)) },
            onDismiss = { onEvent(SettingsEvent.Storage.DismissBackupPreview) }
        )
    }
}

/** Export and import of the whole library, available in both operation modes. */
@Composable
private fun BackupCard(state: SettingsUiState, onExport: () -> Unit, onImport: () -> Unit) {
    SettingsGroupCard(title = stringResource(R.string.settings_backup_title)) {
        SettingsHint(stringResource(R.string.settings_backup_description))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onExport,
                enabled = state.task == null,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = stringResource(
                        if (state.task == SettingsTask.EXPORT_BACKUP) {
                            R.string.settings_backup_exporting
                        } else {
                            R.string.settings_backup_export
                        }
                    )
                )
            }
            OutlinedButton(
                onClick = onImport,
                enabled = state.task == null,
                modifier = Modifier.weight(1f)
            ) {
                Text(text = stringResource(R.string.settings_backup_import))
            }
        }
        SettingsHint(stringResource(R.string.settings_backup_secret_note))
        val progress = state.backupProgress
        when {
            progress != null && progress.total > 0 ->
                SettingsHint(stringResource(R.string.settings_backup_progress, progress.done, progress.total))
            state.task == SettingsTask.IMPORT_BACKUP ->
                SettingsHint(stringResource(R.string.settings_backup_importing))
            state.task == SettingsTask.EXPORT_BACKUP ->
                SettingsHint(stringResource(R.string.settings_backup_exporting))
        }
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
        MetricRow(stringResource(R.string.settings_storage_audio), formatBytes(state.storage.audioCacheBytes))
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

/** Document type created by the backup export. */
private const val BACKUP_MIME_TYPE = "application/zip"

/** Archive types the picker accepts on import. */
private val backupMimeTypes = arrayOf("application/zip", "application/octet-stream")

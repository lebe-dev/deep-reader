package ru.tinyops.deepreader.ui.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.ui.components.noticeActionColors

/** Feedback line under the hub tabs. */
@Composable
internal fun SettingsNoticeBanner(notice: SettingsNotice, onDismiss: () -> Unit) {
    val isProblem = notice.isProblem()
    Surface(
        color = if (isProblem) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = noticeText(notice),
                modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = if (isProblem) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSecondaryContainer
                }
            )
            TextButton(onClick = onDismiss, colors = noticeActionColors(isProblem)) {
                Text(text = stringResource(R.string.settings_notice_dismiss))
            }
        }
    }
}

@Composable
@Suppress("CyclomaticComplexMethod")
private fun noticeText(notice: SettingsNotice): String = when (notice) {
    SettingsNotice.SettingsSaved -> stringResource(R.string.settings_saved)
    SettingsNotice.SyncCompleted -> stringResource(R.string.settings_sync_completed)
    SettingsNotice.SyncOffline -> stringResource(R.string.settings_sync_offline)
    SettingsNotice.SyncFailed -> stringResource(R.string.settings_sync_failed)
    SettingsNotice.ConnectionOk -> stringResource(R.string.settings_connection_ok)
    SettingsNotice.ConnectionFailed -> stringResource(R.string.settings_connection_failed)
    SettingsNotice.CacheCleared -> stringResource(R.string.settings_cache_cleared)
    SettingsNotice.ImageCacheCleared -> stringResource(R.string.settings_image_cache_cleared)
    SettingsNotice.SignedOut -> stringResource(R.string.settings_signed_out)
    SettingsNotice.ServerSwitched -> stringResource(R.string.settings_server_switched)
    is SettingsNotice.OfflineDownloaded -> stringResource(R.string.settings_offline_downloaded, notice.count)
    SettingsNotice.OfflineDownloadOffline -> stringResource(R.string.settings_offline_download_offline)
    SettingsNotice.OfflineDownloadFailed -> stringResource(R.string.settings_offline_download_failed)
    SettingsNotice.BackupExported -> stringResource(R.string.settings_backup_exported)
    SettingsNotice.BackupImported -> stringResource(R.string.settings_backup_imported)
    SettingsNotice.BackupImportedWithoutKeys -> stringResource(R.string.settings_backup_imported_no_keys)
    SettingsNotice.BackupNotReadable -> stringResource(R.string.settings_backup_invalid)
    SettingsNotice.BackupFailed -> stringResource(R.string.settings_backup_failed)
    is SettingsNotice.InvalidInput -> invalidInputText(notice.input)
}

@Composable
private fun invalidInputText(input: SettingsInput): String = when (input) {
    SettingsInput.MIN_DIFFICULTY -> stringResource(R.string.settings_invalid_min_difficulty)
    SettingsInput.MARKDOWN_THRESHOLD -> stringResource(R.string.settings_invalid_markdown_threshold)
    SettingsInput.PUBLIC_TTL -> stringResource(R.string.settings_invalid_public_ttl)
    SettingsInput.SERVER_URL -> stringResource(R.string.settings_invalid_server_url)
    SettingsInput.BOT_WALL_SIGNATURES -> stringResource(R.string.settings_invalid_bot_wall)
}

private fun SettingsNotice.isProblem(): Boolean = when (this) {
    SettingsNotice.SyncOffline,
    SettingsNotice.SyncFailed,
    SettingsNotice.ConnectionFailed,
    SettingsNotice.OfflineDownloadOffline,
    SettingsNotice.OfflineDownloadFailed,
    SettingsNotice.BackupNotReadable,
    SettingsNotice.BackupFailed,
    is SettingsNotice.InvalidInput -> true
    else -> false
}

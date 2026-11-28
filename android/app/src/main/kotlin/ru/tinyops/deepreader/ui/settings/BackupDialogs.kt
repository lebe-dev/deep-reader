package ru.tinyops.deepreader.ui.settings

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.data.backup.BackupImportMode
import ru.tinyops.deepreader.data.backup.BackupImportOptions
import ru.tinyops.deepreader.data.backup.BackupPreview

/** A validated archive and the document it was read from. */
data class BackupPreviewSelection(val uri: Uri, val preview: BackupPreview)

/** Progress of a running backup operation, counted in articles. */
data class BackupProgress(val done: Int, val total: Int)

/**
 * Import preview: what the archive holds, how it should be applied, and whether
 * the settings and model provider profiles travel with it.
 */
@Composable
internal fun BackupImportDialog(
    selection: BackupPreviewSelection,
    settingsDefaultOn: Boolean,
    onConfirm: (BackupImportOptions) -> Unit,
    onDismiss: () -> Unit
) {
    val preview = selection.preview
    var replace by rememberSaveable { mutableStateOf(false) }
    var includeSettings by rememberSaveable { mutableStateOf(settingsDefaultOn) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.settings_backup_import_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(
                        R.string.settings_backup_import_summary,
                        preview.articleCount,
                        preview.vocabCount,
                        preview.providerCount
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
                ImportModeOption(
                    label = stringResource(R.string.settings_backup_mode_merge),
                    hint = stringResource(R.string.settings_backup_mode_merge_hint),
                    selected = !replace,
                    onSelect = { replace = false }
                )
                ImportModeOption(
                    label = stringResource(R.string.settings_backup_mode_replace),
                    hint = stringResource(R.string.settings_backup_mode_replace_hint),
                    selected = replace,
                    onSelect = { replace = true }
                )
                if (preview.hasSettings || preview.providerCount > 0) {
                    ImportSettingsOption(
                        checked = includeSettings || replace,
                        enabled = !replace,
                        onCheckedChange = { includeSettings = it }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        BackupImportOptions(
                            mode = if (replace) BackupImportMode.REPLACE else BackupImportMode.MERGE,
                            importSettingsAndProviders = includeSettings || replace
                        )
                    )
                }
            ) {
                Text(text = stringResource(R.string.settings_backup_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.settings_action_cancel))
            }
        }
    )
}

@Composable
private fun ImportModeOption(label: String, hint: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.weight(1f).padding(start = 8.dp)) {
            Text(text = label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ImportSettingsOption(checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
        Column(modifier = Modifier.weight(1f).padding(start = 8.dp)) {
            Text(
                text = stringResource(R.string.settings_backup_include_settings),
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                text = stringResource(R.string.settings_backup_include_settings_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

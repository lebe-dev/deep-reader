package ru.tinyops.deepreader.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.ui.connect.messageRes

/** Hosts the dialogs of the standalone and server switch flows. */
@Composable
internal fun ModeSwitchDialogs(state: ModeSwitchState, onEvent: (ModeSwitchEvent) -> Unit) {
    when (state) {
        ModeSwitchState.Hidden -> Unit
        is ModeSwitchState.DisconnectOptions -> DisconnectOptionsDialog(state, onEvent)
        is ModeSwitchState.Working -> WorkingDialog(
            message = state.message,
            onCancel = { onEvent(ModeSwitchEvent.Cancel) }
        )
        is ModeSwitchState.ServerAddress -> ServerAddressDialog(state, onEvent)
        is ModeSwitchState.Credentials -> CredentialsDialog(state, onEvent)
        is ModeSwitchState.MigrationChoice -> MigrationChoiceDialog(state, onEvent)
        is ModeSwitchState.Result -> ResultDialog(state.outcome, onDismiss = { onEvent(ModeSwitchEvent.Dismiss) })
    }
}

@Composable
private fun DisconnectOptionsDialog(state: ModeSwitchState.DisconnectOptions, onEvent: (ModeSwitchEvent) -> Unit) {
    val preflight = state.preflight
    AlertDialog(
        onDismissRequest = { onEvent(ModeSwitchEvent.Cancel) },
        title = { Text(text = stringResource(R.string.settings_disconnect_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(
                        R.string.settings_disconnect_cached,
                        preflight.cachedArticlesCount,
                        preflight.totalArticlesCount
                    )
                )
                if (preflight.missingPayloadsCount > 0) {
                    if (preflight.online) {
                        SettingsSwitchRow(
                            label = stringResource(R.string.settings_disconnect_download),
                            description = stringResource(
                                R.string.settings_disconnect_download_hint,
                                preflight.missingPayloadsCount
                            ),
                            checked = state.downloadMissing,
                            onCheckedChange = { onEvent(ModeSwitchEvent.SetDownloadMissing(it)) }
                        )
                    } else {
                        SettingsHint(stringResource(R.string.settings_disconnect_offline))
                    }
                }
                if (preflight.pendingOutboxCount > 0) {
                    if (preflight.online) {
                        SettingsSwitchRow(
                            label = stringResource(R.string.settings_disconnect_sync),
                            description = stringResource(
                                R.string.settings_disconnect_sync_hint,
                                preflight.pendingOutboxCount
                            ),
                            checked = state.syncPending,
                            onCheckedChange = { onEvent(ModeSwitchEvent.SetSyncPending(it)) }
                        )
                    } else {
                        SettingsHint(stringResource(R.string.settings_disconnect_pending_offline))
                    }
                }
                SettingsHint(stringResource(R.string.settings_disconnect_notice))
            }
        },
        confirmButton = {
            TextButton(onClick = { onEvent(ModeSwitchEvent.ConfirmDisconnect) }) {
                Text(text = stringResource(R.string.settings_disconnect_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = { onEvent(ModeSwitchEvent.Cancel) }) {
                Text(text = stringResource(R.string.settings_action_cancel))
            }
        }
    )
}

@Composable
private fun WorkingDialog(message: String?, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(text = stringResource(R.string.settings_mode_switch_title)) },
        text = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.width(24.dp))
                Text(
                    text = message ?: stringResource(R.string.settings_mode_working),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onCancel) { Text(text = stringResource(R.string.settings_action_cancel)) }
        }
    )
}

@Composable
private fun ServerAddressDialog(state: ModeSwitchState.ServerAddress, onEvent: (ModeSwitchEvent) -> Unit) {
    AlertDialog(
        onDismissRequest = { onEvent(ModeSwitchEvent.Cancel) },
        title = { Text(text = stringResource(R.string.settings_connect_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text = stringResource(R.string.settings_connect_body))
                OutlinedTextField(
                    value = state.draft,
                    onValueChange = { onEvent(ModeSwitchEvent.SetServerUrl(it)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(text = stringResource(R.string.connect_server_url)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    isError = state.error != null
                )
                state.error?.let { SettingsHint(stringResource(it.messageRes)) }
            }
        },
        confirmButton = {
            Button(
                onClick = { onEvent(ModeSwitchEvent.SubmitServerUrl) },
                enabled = state.draft.isNotBlank() && !state.busy
            ) {
                if (state.busy) {
                    CircularProgressIndicator(modifier = Modifier.width(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(text = stringResource(R.string.settings_connect_continue))
            }
        },
        dismissButton = {
            TextButton(onClick = { onEvent(ModeSwitchEvent.Cancel) }) {
                Text(text = stringResource(R.string.settings_action_cancel))
            }
        }
    )
}

@Composable
private fun CredentialsDialog(state: ModeSwitchState.Credentials, onEvent: (ModeSwitchEvent) -> Unit) {
    val title = if (state.setup) {
        stringResource(R.string.settings_connect_setup_title, state.serverUrl)
    } else {
        stringResource(R.string.settings_connect_login_title, state.serverUrl)
    }
    AlertDialog(
        onDismissRequest = { onEvent(ModeSwitchEvent.Cancel) },
        title = { Text(text = title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = state.username,
                    onValueChange = { onEvent(ModeSwitchEvent.SetUsername(it)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(text = stringResource(R.string.auth_username)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
                )
                OutlinedTextField(
                    value = state.password,
                    onValueChange = { onEvent(ModeSwitchEvent.SetPassword(it)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(text = stringResource(R.string.auth_password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    )
                )
                state.error?.let { SettingsHint(stringResource(it.messageRes)) }
            }
        },
        confirmButton = {
            Button(
                onClick = { onEvent(ModeSwitchEvent.SubmitCredentials) },
                enabled = state.username.isNotBlank() && state.password.isNotBlank() && !state.busy
            ) {
                Text(
                    text = stringResource(
                        if (state.setup) R.string.setup_action else R.string.login_action
                    )
                )
            }
        },
        dismissButton = {
            TextButton(onClick = { onEvent(ModeSwitchEvent.Cancel) }) {
                Text(text = stringResource(R.string.settings_action_cancel))
            }
        }
    )
}

@Composable
private fun MigrationChoiceDialog(state: ModeSwitchState.MigrationChoice, onEvent: (ModeSwitchEvent) -> Unit) {
    var confirmingFresh by remember { mutableStateOf(false) }
    if (confirmingFresh) {
        SettingsConfirmDialog(
            title = stringResource(R.string.settings_migration_fresh_title),
            body = stringResource(R.string.settings_migration_fresh_body),
            confirmLabel = stringResource(R.string.settings_migration_fresh_confirm),
            onConfirm = { onEvent(ModeSwitchEvent.StartFresh) },
            onDismiss = { confirmingFresh = false }
        )
        return
    }
    AlertDialog(
        onDismissRequest = { onEvent(ModeSwitchEvent.Cancel) },
        title = { Text(text = stringResource(R.string.settings_migration_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text = stringResource(R.string.settings_migration_body, state.articles, state.words))
                SettingsSwitchRow(
                    label = stringResource(R.string.settings_migration_overwrite),
                    description = stringResource(R.string.settings_migration_overwrite_hint),
                    checked = state.overwriteSettings,
                    onCheckedChange = { onEvent(ModeSwitchEvent.SetOverwriteSettings(it)) }
                )
                OutlinedButton(
                    onClick = { confirmingFresh = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(text = stringResource(R.string.settings_migration_fresh))
                }
            }
        },
        confirmButton = {
            Button(onClick = { onEvent(ModeSwitchEvent.Merge) }) {
                Text(text = stringResource(R.string.settings_migration_merge))
            }
        },
        dismissButton = {
            TextButton(onClick = { onEvent(ModeSwitchEvent.Cancel) }) {
                Text(text = stringResource(R.string.settings_action_cancel))
            }
        }
    )
}

@Composable
private fun ResultDialog(outcome: ModeSwitchOutcome, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.settings_mode_switch_title)) },
        text = { OutcomeMessage(outcome) },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(text = stringResource(R.string.settings_mode_result_ok)) }
        }
    )
}

@Composable
private fun OutcomeMessage(outcome: ModeSwitchOutcome) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (outcome) {
            is ModeSwitchOutcome.SwitchedToLocal -> {
                if (outcome.articlesWithoutText > 0) {
                    Text(
                        text = stringResource(
                            R.string.settings_mode_result_local_missing,
                            outcome.articlesWithoutText
                        )
                    )
                } else {
                    Text(text = stringResource(R.string.settings_mode_result_local))
                }
            }
            is ModeSwitchOutcome.SwitchedToServer -> {
                Text(
                    text = stringResource(
                        R.string.settings_mode_result_server,
                        outcome.articles,
                        outcome.words
                    )
                )
                if (outcome.settingsFailed) {
                    SettingsHint(stringResource(R.string.settings_mode_result_settings_failed))
                }
            }
            ModeSwitchOutcome.StartedFresh -> Text(text = stringResource(R.string.settings_mode_result_fresh))
            is ModeSwitchOutcome.Incomplete -> {
                Text(text = stringResource(R.string.settings_mode_result_incomplete))
                if (outcome.articlesFailed > 0) {
                    Text(
                        text = stringResource(
                            R.string.settings_mode_result_articles_failed,
                            outcome.articlesFailed
                        )
                    )
                }
                if (outcome.vocabFailed) {
                    Text(text = stringResource(R.string.settings_mode_result_vocab_failed))
                }
            }
            ModeSwitchOutcome.Failed -> Text(text = stringResource(R.string.settings_mode_result_failed))
        }
    }
}

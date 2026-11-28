@file:Suppress("TooManyFunctions")

package ru.tinyops.deepreader.ui.settings

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.model.PasskeyInfo
import ru.tinyops.deepreader.core.serialization.TimestampUtils
import ru.tinyops.deepreader.ui.components.findActivity

/** Registered passkeys: list, register through Credential Manager, rename and revoke. */
@Composable
fun SecuritySettingsSection(modifier: Modifier = Modifier, viewModel: SecuritySettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = LocalContext.current.findActivity()
    val fallbackName = stringResource(R.string.settings_security_default_name)
    val suggestedName = Build.MODEL.orEmpty().ifBlank { fallbackName }

    var registerOpen by rememberSaveable { mutableStateOf(false) }
    var registerName by rememberSaveable { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<PasskeyInfo?>(null) }
    var renameValue by remember { mutableStateOf("") }
    var revokeTarget by remember { mutableStateOf<PasskeyInfo?>(null) }

    SettingsSectionScaffold(modifier = modifier) {
        SettingsSectionHeader(
            title = stringResource(R.string.settings_security_title),
            description = stringResource(R.string.settings_security_description)
        )
        state.notice?.let { notice ->
            SecurityNoticeBanner(notice = notice, onDismiss = viewModel::dismissNotice)
        }
        PasskeysCard(
            state = state,
            canRegister = activity != null,
            onRefresh = viewModel::refreshNow,
            onRegister = {
                registerName = suggestedName
                registerOpen = true
            },
            onRename = { passkey ->
                renameTarget = passkey
                renameValue = passkey.name
            },
            onRevoke = { passkey -> revokeTarget = passkey }
        )
    }

    if (registerOpen) {
        RegisterPasskeyDialog(
            name = registerName,
            onNameChange = { registerName = it.take(MAX_PASSKEY_NAME_LENGTH) },
            registering = state.registering,
            onConfirm = {
                val name = registerName.trim()
                if (name.isNotEmpty() && activity != null) {
                    viewModel.registerNow(activity, name)
                    registerOpen = false
                }
            },
            onDismiss = { registerOpen = false }
        )
    }

    renameTarget?.let { target ->
        RenamePasskeyDialog(
            passkey = target,
            name = renameValue,
            onNameChange = { renameValue = it.take(MAX_PASSKEY_NAME_LENGTH) },
            busy = state.busyId == target.id,
            onConfirm = {
                val name = renameValue.trim()
                if (name.isNotEmpty()) {
                    viewModel.renameNow(target.id, name)
                    renameTarget = null
                }
            },
            onDismiss = { renameTarget = null }
        )
    }

    revokeTarget?.let { target ->
        SettingsConfirmDialog(
            title = stringResource(R.string.settings_security_revoke_title, target.name),
            body = stringResource(R.string.settings_security_revoke_body),
            confirmLabel = stringResource(R.string.settings_security_action_revoke),
            onConfirm = {
                viewModel.revokeNow(target.id)
                revokeTarget = null
            },
            onDismiss = { revokeTarget = null }
        )
    }
}

@Composable
private fun PasskeysCard(
    state: SecurityUiState,
    canRegister: Boolean,
    onRefresh: () -> Unit,
    onRegister: () -> Unit,
    onRename: (PasskeyInfo) -> Unit,
    onRevoke: (PasskeyInfo) -> Unit
) {
    SettingsGroupCard(title = stringResource(R.string.settings_security_list_title)) {
        when {
            state.serverSupported == null -> SettingsHint(stringResource(R.string.settings_loading))
            state.serverSupported == false -> SettingsHint(stringResource(R.string.settings_security_not_configured))
            !state.online -> SettingsHint(stringResource(R.string.settings_security_offline))
            state.loading && !state.loaded -> SettingsHint(stringResource(R.string.settings_security_loading))
            state.loadOffline -> {
                SettingsHint(stringResource(R.string.settings_security_offline))
                OutlinedButton(onClick = onRefresh) {
                    Text(text = stringResource(R.string.settings_security_action_retry))
                }
            }
            state.loadFailed -> {
                SettingsHint(stringResource(R.string.settings_security_load_failed))
                OutlinedButton(onClick = onRefresh) {
                    Text(text = stringResource(R.string.settings_security_action_retry))
                }
            }
            else -> {
                if (state.passkeys.isEmpty()) {
                    SettingsHint(stringResource(R.string.settings_security_empty))
                } else {
                    state.passkeys.forEach { passkey ->
                        PasskeyRow(
                            passkey = passkey,
                            busy = state.busyId == passkey.id,
                            onRename = { onRename(passkey) },
                            onRevoke = { onRevoke(passkey) }
                        )
                    }
                }
                if (canRegister) {
                    Button(onClick = onRegister, enabled = !state.registering) {
                        Text(text = stringResource(R.string.settings_security_action_register))
                    }
                }
                if (state.registering) {
                    SettingsHint(stringResource(R.string.settings_security_registering))
                }
            }
        }
    }
}

@Composable
private fun PasskeyRow(passkey: PasskeyInfo, busy: Boolean, onRename: () -> Unit, onRevoke: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = passkey.name,
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = passkeyMeta(passkey),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onRename, enabled = !busy) {
                    Text(text = stringResource(R.string.settings_security_action_rename))
                }
                TextButton(onClick = onRevoke, enabled = !busy) {
                    Text(text = stringResource(R.string.settings_security_action_revoke))
                }
            }
        }
    }
}

@Composable
private fun passkeyMeta(passkey: PasskeyInfo): String {
    val added = passkeyDate(passkey.createdAt)
    val lastUsed = passkeyDate(passkey.lastUsedAt)
    val addedText = if (added != null) {
        stringResource(R.string.settings_security_added, added)
    } else {
        stringResource(R.string.settings_security_added_unknown)
    }
    val usedText = if (lastUsed != null) {
        stringResource(R.string.settings_security_last_used, lastUsed)
    } else {
        stringResource(R.string.settings_security_never_used)
    }
    return addedText + " - " + usedText
}

@Composable
private fun RegisterPasskeyDialog(
    name: String,
    onNameChange: (String) -> Unit,
    registering: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!registering) onDismiss() },
        title = { Text(text = stringResource(R.string.settings_security_register_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsHint(stringResource(R.string.settings_security_register_body))
                OutlinedTextField(
                    value = name,
                    onValueChange = onNameChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(text = stringResource(R.string.settings_security_name_label)) },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = name.isNotBlank() && !registering) {
                Text(text = stringResource(R.string.settings_security_action_continue))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !registering) {
                Text(text = stringResource(R.string.settings_action_cancel))
            }
        }
    )
}

@Composable
private fun RenamePasskeyDialog(
    passkey: PasskeyInfo,
    name: String,
    onNameChange: (String) -> Unit,
    busy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(text = stringResource(R.string.settings_security_rename_title, passkey.name)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = onNameChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(text = stringResource(R.string.settings_security_name_label)) },
                singleLine = true
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = name.isNotBlank() && !busy) {
                Text(text = stringResource(R.string.settings_action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text(text = stringResource(R.string.settings_action_cancel))
            }
        }
    )
}

@Composable
private fun SecurityNoticeBanner(notice: SecurityNotice, onDismiss: () -> Unit) {
    val problem = notice.isProblem
    Surface(
        color = if (problem) {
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
                text = securityNoticeText(notice),
                modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = if (problem) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSecondaryContainer
                }
            )
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.settings_notice_dismiss))
            }
        }
    }
}

@Composable
private fun securityNoticeText(notice: SecurityNotice): String = stringResource(
    when (notice) {
        SecurityNotice.PasskeyRegistered -> R.string.settings_security_notice_registered
        SecurityNotice.PasskeyRenamed -> R.string.settings_security_notice_renamed
        SecurityNotice.PasskeyRevoked -> R.string.settings_security_notice_revoked
        SecurityNotice.AlreadyRegistered -> R.string.settings_security_notice_duplicate
        SecurityNotice.Unsupported -> R.string.settings_security_notice_unsupported
        SecurityNotice.Configuration -> R.string.settings_security_notice_configuration
        SecurityNotice.Offline -> R.string.settings_security_notice_offline
        SecurityNotice.ActionFailed -> R.string.settings_security_notice_failed
    }
)

/** Formats an RFC3339 timestamp as a short local date, or null when absent. */
private fun passkeyDate(value: String?): String? {
    val instant = TimestampUtils.parseOrNull(value) ?: return null
    return runCatching {
        instant.atZone(ZoneId.systemDefault()).format(passkeyDateFormatter)
    }.getOrNull()
}

private val passkeyDateFormatter: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

/** Matches the server-side label bound. */
private const val MAX_PASSKEY_NAME_LENGTH = 64

@file:Suppress("TooManyFunctions")

package ru.tinyops.deepreader.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.model.ApiTokenScope
import ru.tinyops.deepreader.core.model.ApiTokenView
import ru.tinyops.deepreader.ui.components.noticeActionColors
import ru.tinyops.deepreader.ui.formatUiDate

/** Personal API tokens, feature flags, and MCP client configuration. */
@Composable
fun ApiSettingsScreen(modifier: Modifier = Modifier, viewModel: ApiSettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current

    var createOpen by rememberSaveable { mutableStateOf(false) }
    var createForm by remember { mutableStateOf(TokenFormState()) }
    var editTarget by remember { mutableStateOf<ApiTokenView?>(null) }
    var editForm by remember { mutableStateOf(TokenFormState()) }
    var revokeTarget by remember { mutableStateOf<ApiTokenView?>(null) }

    SettingsSectionScaffold(
        modifier = modifier,
        description = stringResource(R.string.settings_api_description)
    ) {
        state.notice?.let { notice ->
            ApiNoticeBanner(notice = notice, onDismiss = viewModel::dismissNotice)
        }
        FeatureStatusCard(publicApiEnabled = state.publicApiEnabled, mcpEnabled = state.mcpEnabled)
        TokensCard(
            state = state,
            onRefresh = viewModel::refreshNow,
            onCreate = {
                createForm = TokenFormState()
                createOpen = true
            },
            onEdit = { token ->
                editTarget = token
                editForm = TokenFormState(name = token.name, scope = token.scope)
            },
            onRevoke = { token -> revokeTarget = token }
        )
        McpSetupCard(
            mcpEnabled = state.mcpEnabled,
            serverOrigin = state.serverOrigin,
            onCopy = { value ->
                clipboard.setText(AnnotatedString(value))
                viewModel.notifyCopied()
            }
        )
    }

    ApiSettingsDialogs(
        state = state,
        createOpen = createOpen,
        createForm = createForm,
        onCreateFormChange = { createForm = it },
        onCreateDismiss = { createOpen = false },
        editTarget = editTarget,
        editForm = editForm,
        onEditFormChange = { editForm = it },
        onEditDismiss = { editTarget = null },
        revokeTarget = revokeTarget,
        onRevokeDismiss = { revokeTarget = null },
        onCopyToken = { token ->
            clipboard.setText(AnnotatedString(token))
            viewModel.notifyCopied()
        },
        viewModel = viewModel
    )
}

@Suppress("LongParameterList")
@Composable
private fun ApiSettingsDialogs(
    state: ApiSettingsUiState,
    createOpen: Boolean,
    createForm: TokenFormState,
    onCreateFormChange: (TokenFormState) -> Unit,
    onCreateDismiss: () -> Unit,
    editTarget: ApiTokenView?,
    editForm: TokenFormState,
    onEditFormChange: (TokenFormState) -> Unit,
    onEditDismiss: () -> Unit,
    revokeTarget: ApiTokenView?,
    onRevokeDismiss: () -> Unit,
    onCopyToken: (String) -> Unit,
    viewModel: ApiSettingsViewModel
) {
    if (createOpen) {
        TokenFormDialog(
            title = stringResource(R.string.settings_api_create_title),
            confirmLabel = stringResource(R.string.settings_api_action_create),
            form = createForm,
            onFormChange = onCreateFormChange,
            busy = state.creating,
            onConfirm = {
                val trimmed = createForm.name.trim()
                if (trimmed.isNotEmpty()) {
                    viewModel.createNow(trimmed, createForm.scope)
                    onCreateDismiss()
                }
            },
            onDismiss = onCreateDismiss
        )
    }

    state.revealedToken?.let { token ->
        TokenRevealDialog(
            token = token,
            onCopy = { onCopyToken(token) },
            onDismiss = viewModel::dismissRevealedToken
        )
    }

    editTarget?.let { target ->
        TokenFormDialog(
            title = stringResource(R.string.settings_api_edit_title, target.name),
            confirmLabel = stringResource(R.string.settings_api_action_save),
            form = editForm,
            onFormChange = onEditFormChange,
            busy = state.busyId == target.id,
            onConfirm = {
                val trimmed = editForm.name.trim()
                if (trimmed.isNotEmpty()) {
                    viewModel.updateNow(target.id, trimmed, editForm.scope)
                    onEditDismiss()
                }
            },
            onDismiss = onEditDismiss
        )
    }

    revokeTarget?.let { target ->
        SettingsConfirmDialog(
            title = stringResource(R.string.settings_api_revoke_title, target.name),
            body = stringResource(R.string.settings_api_revoke_body),
            confirmLabel = stringResource(R.string.settings_api_action_revoke),
            onConfirm = {
                viewModel.revokeNow(target.id)
                onRevokeDismiss()
            },
            onDismiss = onRevokeDismiss
        )
    }
}

private data class TokenFormState(val name: String = "", val scope: ApiTokenScope = ApiTokenScope.READ)

@Composable
private fun FeatureStatusCard(publicApiEnabled: Boolean, mcpEnabled: Boolean) {
    SettingsGroupCard(title = stringResource(R.string.settings_api_status_title)) {
        StatusRow(
            label = stringResource(R.string.settings_api_status_public_api),
            enabled = publicApiEnabled
        )
        StatusRow(
            label = stringResource(R.string.settings_api_status_mcp),
            enabled = mcpEnabled
        )
        if (!publicApiEnabled && !mcpEnabled) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.settings_api_both_disabled_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
    }
}

@Composable
private fun StatusRow(label: String, enabled: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        StatusBadge(enabled = enabled)
    }
}

@Composable
private fun StatusBadge(enabled: Boolean) {
    val container = if (enabled) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val content = if (enabled) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(color = container, shape = MaterialTheme.shapes.small) {
        Text(
            text = stringResource(
                if (enabled) R.string.settings_api_status_enabled else R.string.settings_api_status_disabled
            ),
            style = MaterialTheme.typography.labelSmall,
            color = content,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun TokensCard(
    state: ApiSettingsUiState,
    onRefresh: () -> Unit,
    onCreate: () -> Unit,
    onEdit: (ApiTokenView) -> Unit,
    onRevoke: (ApiTokenView) -> Unit
) {
    SettingsGroupCard(title = stringResource(R.string.settings_api_tokens_title)) {
        when {
            !state.online && !state.loaded -> {
                SettingsHint(stringResource(R.string.settings_api_offline))
            }
            state.loading && !state.loaded -> {
                SettingsHint(stringResource(R.string.settings_api_loading))
            }
            state.loadOffline -> {
                SettingsHint(stringResource(R.string.settings_api_offline))
                OutlinedButton(onClick = onRefresh) {
                    Text(text = stringResource(R.string.settings_api_action_retry))
                }
            }
            state.loadFailed -> {
                SettingsHint(stringResource(R.string.settings_api_load_failed))
                OutlinedButton(onClick = onRefresh) {
                    Text(text = stringResource(R.string.settings_api_action_retry))
                }
            }
            else -> {
                if (state.tokens.isEmpty()) {
                    SettingsHint(stringResource(R.string.settings_api_empty))
                } else {
                    state.tokens.forEach { token ->
                        ApiTokenRow(
                            token = token,
                            busy = state.busyId == token.id,
                            onEdit = { onEdit(token) },
                            onRevoke = { onRevoke(token) }
                        )
                    }
                }
                Button(onClick = onCreate, enabled = !state.creating && state.online) {
                    Text(text = stringResource(R.string.settings_api_action_create))
                }
            }
        }
    }
}

@Composable
private fun ApiTokenRow(token: ApiTokenView, busy: Boolean, onEdit: () -> Unit, onRevoke: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = token.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                ScopeBadge(scope = token.scope)
            }
            Text(
                text = token.prefix,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = formatTokenDates(token),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onEdit, enabled = !busy) {
                    Text(text = stringResource(R.string.settings_api_action_edit))
                }
                TextButton(onClick = onRevoke, enabled = !busy) {
                    Text(text = stringResource(R.string.settings_api_action_revoke))
                }
            }
        }
    }
}

@Composable
private fun ScopeBadge(scope: ApiTokenScope) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
        Text(
            text = stringResource(
                when (scope) {
                    ApiTokenScope.READ -> R.string.settings_api_scope_read_badge
                    ApiTokenScope.WRITE -> R.string.settings_api_scope_write_badge
                }
            ),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun formatTokenDates(token: ApiTokenView): String {
    val created = formatUiDate(token.createdAt)
        ?.let { stringResource(R.string.settings_api_created_on, it) }
        ?: stringResource(R.string.settings_api_created_unknown)
    val lastUsed = formatUiDate(token.lastUsedAt)
        ?.let { stringResource(R.string.settings_api_last_used, it) }
        ?: stringResource(R.string.settings_api_never_used)
    return "$created - $lastUsed"
}

@Composable
private fun McpSetupCard(mcpEnabled: Boolean, serverOrigin: String, onCopy: (String) -> Unit) {
    val endpoint = remember(serverOrigin) { mcpEndpointUrl(serverOrigin) }
    val snippet = remember(serverOrigin) { mcpConfigJson(serverOrigin) }

    SettingsGroupCard(title = stringResource(R.string.settings_api_mcp_title)) {
        StatusRow(
            label = stringResource(R.string.settings_api_status_mcp),
            enabled = mcpEnabled
        )
        SettingsLabel(stringResource(R.string.settings_api_mcp_endpoint_label))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = endpoint,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(onClick = { onCopy(endpoint) }) {
                Text(text = stringResource(R.string.settings_api_action_copy))
            }
        }
        SettingsLabel(stringResource(R.string.settings_api_mcp_snippet_label))
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = snippet,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(12.dp)
            )
        }
        SettingsHint(stringResource(R.string.settings_api_mcp_hint))
        OutlinedButton(onClick = { onCopy(snippet) }) {
            Text(text = stringResource(R.string.settings_api_action_copy))
        }
    }
}

@Composable
private fun TokenFormDialog(
    title: String,
    confirmLabel: String,
    form: TokenFormState,
    onFormChange: (TokenFormState) -> Unit,
    busy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = form.name,
                    onValueChange = { value -> onFormChange(form.copy(name = value.take(MAX_TOKEN_NAME_LENGTH))) },
                    label = { Text(text = stringResource(R.string.settings_api_name_label)) },
                    placeholder = { Text(text = stringResource(R.string.settings_api_name_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                SettingsLabel(stringResource(R.string.settings_api_scope_label))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = form.scope == ApiTokenScope.READ,
                        onClick = { onFormChange(form.copy(scope = ApiTokenScope.READ)) },
                        label = { Text(text = stringResource(R.string.settings_api_scope_read)) }
                    )
                    FilterChip(
                        selected = form.scope == ApiTokenScope.WRITE,
                        onClick = { onFormChange(form.copy(scope = ApiTokenScope.WRITE)) },
                        label = { Text(text = stringResource(R.string.settings_api_scope_write)) }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !busy && form.name.trim().isNotEmpty()) {
                Text(text = confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.settings_api_action_cancel))
            }
        }
    )
}

@Composable
private fun TokenRevealDialog(token: String, onCopy: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.settings_api_reveal_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.settings_api_reveal_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = token,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onCopy) {
                Text(text = stringResource(R.string.settings_api_action_copy))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.settings_api_action_done))
            }
        }
    )
}

@Composable
private fun ApiNoticeBanner(notice: ApiSettingsNotice, onDismiss: () -> Unit) {
    val isProblem = notice.isProblem
    Surface(
        color = if (isProblem) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        shape = MaterialTheme.shapes.medium
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = apiNoticeText(notice),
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
private fun apiNoticeText(notice: ApiSettingsNotice): String = when (notice) {
    ApiSettingsNotice.TokenCreated -> stringResource(R.string.settings_api_notice_created)
    ApiSettingsNotice.TokenUpdated -> stringResource(R.string.settings_api_notice_updated)
    ApiSettingsNotice.TokenRevoked -> stringResource(R.string.settings_api_notice_revoked)
    ApiSettingsNotice.Copied -> stringResource(R.string.settings_api_notice_copied)
    ApiSettingsNotice.Offline -> stringResource(R.string.settings_api_notice_offline)
    ApiSettingsNotice.ActionFailed -> stringResource(R.string.settings_api_notice_failed)
}

private const val MAX_TOKEN_NAME_LENGTH = 64

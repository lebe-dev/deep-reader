package ru.tinyops.deepreader.ui.reader

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.model.PublishStatus
import ru.tinyops.deepreader.core.publish.PublishUtils
import ru.tinyops.deepreader.ui.components.ExpressiveLoadingIndicator
import ru.tinyops.deepreader.ui.theme.LocalDeepReaderColors

/**
 * Publishes the article and manages its public link.
 *
 * A published link is shown with its expiry, and can be copied, shared, or
 * revoked. Publishing again mints a new link, which is the only way to change
 * the lifetime of a link that already exists.
 */
@Composable
fun PublishDialog(onDismiss: () -> Unit, modifier: Modifier = Modifier, viewModel: PublishViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var confirmRevoke by remember { mutableStateOf(false) }
    LaunchedEffect(viewModel) { viewModel.refresh() }
    Dialog(onDismissRequest = { if (!state.busy) onDismiss() }) {
        Surface(
            modifier = modifier.widthIn(max = DIALOG_MAX_WIDTH),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp)
            ) {
                val published = state.publication != null
                Text(
                    text = stringResource(if (published) R.string.publish_title_active else R.string.publish_title),
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = stringResource(
                        if (published) R.string.publish_description_active else R.string.publish_description
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
                Spacer(Modifier.height(16.dp))
                val publication = state.publication
                when {
                    state.loading -> LoadingRow()
                    state.offline -> OfflineBody(onRetry = viewModel::retry, onClose = onDismiss)
                    publication != null -> PublishedBody(
                        publication = publication,
                        busy = state.busy,
                        notice = state.notice,
                        onPublishAgain = viewModel::publish,
                        onRevoke = { confirmRevoke = true },
                        onClose = onDismiss
                    )

                    else -> PublishForm(
                        state = state,
                        onTitleChange = viewModel::onTitleChange,
                        onDescriptionChange = viewModel::onDescriptionChange,
                        onTtlChange = viewModel::onTtlChange,
                        onPublish = viewModel::publish,
                        onDismiss = onDismiss
                    )
                }
            }
        }
    }
    if (confirmRevoke) {
        RevokeDialog(
            onConfirm = {
                confirmRevoke = false
                viewModel.revoke()
            },
            onDismiss = { confirmRevoke = false }
        )
    }
}

@Composable
private fun LoadingRow() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ExpressiveLoadingIndicator(size = 18.dp)
        Text(
            text = stringResource(R.string.publish_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun OfflineBody(onRetry: () -> Unit, onClose: () -> Unit) {
    Text(
        text = stringResource(R.string.publish_error_offline),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        horizontalArrangement = Arrangement.End
    ) {
        TextButton(onClick = onClose) {
            Text(stringResource(R.string.publish_action_close))
        }
        TextButton(onClick = onRetry) {
            Text(stringResource(R.string.publish_action_retry))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PublishForm(
    state: PublishUiState,
    onTitleChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onTtlChange: (String) -> Unit,
    onPublish: () -> Unit,
    onDismiss: () -> Unit
) {
    OutlinedTextField(
        value = state.title,
        onValueChange = onTitleChange,
        label = { Text(stringResource(R.string.publish_label_title)) },
        singleLine = true,
        enabled = !state.busy,
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = state.description,
        onValueChange = onDescriptionChange,
        label = { Text(stringResource(R.string.publish_label_description)) },
        minLines = 3,
        maxLines = 5,
        enabled = !state.busy,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
    )
    Text(
        text = stringResource(R.string.publish_description_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp)
    )
    LifetimeField(state = state, onTtlChange = onTtlChange)
    Text(
        text = stringResource(R.string.publish_lifetime_default),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp)
    )
    NoticeLine(notice = state.notice, modifier = Modifier.padding(top = 12.dp))
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
    ) {
        TextButton(onClick = onDismiss, enabled = !state.busy) {
            Text(stringResource(R.string.publish_action_cancel))
        }
        Button(onClick = onPublish, enabled = !state.busy) {
            if (state.busy) {
                ExpressiveLoadingIndicator(size = 16.dp, color = MaterialTheme.colorScheme.onPrimary)
                Spacer(Modifier.width(8.dp))
            }
            Text(stringResource(R.string.publish_action_publish))
        }
    }
}

@Composable
private fun LifetimeField(state: PublishUiState, onTtlChange: (String) -> Unit) {
    val ttl = state.ttlHours
    val valid = ttl != null && PublishUtils.isValidTtl(ttl)
    OutlinedTextField(
        value = state.ttlText,
        onValueChange = onTtlChange,
        label = { Text(stringResource(R.string.publish_label_lifetime)) },
        singleLine = true,
        enabled = !state.busy,
        isError = !valid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        supportingText = {
            val hint = when {
                !valid -> stringResource(R.string.publish_lifetime_invalid, PublishUtils.MAX_TTL_HOURS)
                ttl == null || ttl == 0 -> stringResource(R.string.publish_lifetime_never)
                else -> stringResource(R.string.publish_lifetime_expires, PublishUtils.formatTtl(ttl))
            }
            Text(
                text = hint,
                color = if (valid) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                }
            )
        },
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PublishedBody(
    publication: PublishStatus,
    busy: Boolean,
    notice: PublishNotice?,
    onPublishAgain: () -> Unit,
    onRevoke: () -> Unit,
    onClose: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val chooserTitle = stringResource(R.string.publish_share_chooser)
    var copied by remember(publication.url) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_FEEDBACK_MS)
            copied = false
        }
    }
    val hasUrl = publication.url.isNotBlank()

    PublishedLink(publication = publication)
    NoticeLine(notice = notice, modifier = Modifier.padding(top = 12.dp))
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilledTonalButton(
            onClick = {
                clipboard.setText(AnnotatedString(publication.url))
                copied = true
            },
            enabled = hasUrl && !busy
        ) {
            Text(stringResource(if (copied) R.string.publish_action_copied else R.string.publish_action_copy))
        }
        FilledTonalButton(
            onClick = { shareLink(context, publication.url, chooserTitle) },
            enabled = hasUrl && !busy
        ) {
            Text(stringResource(R.string.publish_action_share))
        }
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
    ) {
        TextButton(onClick = onClose, enabled = !busy) {
            Text(stringResource(R.string.publish_action_close))
        }
        TextButton(onClick = onPublishAgain, enabled = !busy) {
            Text(stringResource(R.string.publish_action_publish_again))
        }
        TextButton(onClick = onRevoke, enabled = !busy) {
            Text(
                text = stringResource(R.string.publish_action_revoke),
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun PublishedLink(publication: PublishStatus) {
    val expiry = PublishUtils.formatExpiry(publication.expiresAt)
    Text(
        text = stringResource(R.string.publish_link_label),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
    ) {
        SelectionContainer {
            Text(
                text = publication.url,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(12.dp)
            )
        }
    }
    Text(
        text = expiry ?: stringResource(R.string.publish_expiry_never),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp)
    )
    if (expiry != null) {
        Text(
            text = stringResource(R.string.publish_expiry_republish),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun NoticeLine(notice: PublishNotice?, modifier: Modifier = Modifier) {
    val text = when (notice) {
        null -> return
        PublishNotice.Published -> stringResource(R.string.publish_notice_published)
        PublishNotice.Revoked -> stringResource(R.string.publish_notice_revoked)
        PublishNotice.Offline -> stringResource(R.string.publish_error_offline)
        PublishNotice.TitleRequired -> stringResource(R.string.publish_error_title)
        PublishNotice.InvalidTtl -> stringResource(R.string.publish_lifetime_invalid, PublishUtils.MAX_TTL_HOURS)
        PublishNotice.LifetimeNotApplied -> stringResource(R.string.publish_error_lifetime)
        PublishNotice.PublishFailed -> stringResource(R.string.publish_error_failed)
        PublishNotice.RevokeFailed -> stringResource(R.string.publish_error_revoke)
        PublishNotice.StatusFailed -> stringResource(R.string.publish_error_status)
    }
    val failure = notice != PublishNotice.Published && notice != PublishNotice.Revoked
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (failure) {
            MaterialTheme.colorScheme.error
        } else {
            LocalDeepReaderColors.current.readerAccent
        },
        modifier = modifier
    )
}

@Composable
private fun RevokeDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.publish_revoke_title)) },
        text = { Text(stringResource(R.string.publish_revoke_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = stringResource(R.string.publish_action_revoke),
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.publish_action_cancel))
            }
        }
    )
}

private fun shareLink(context: Context, url: String, chooserTitle: String) {
    if (url.isBlank()) return
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, url)
    }
    runCatching { context.startActivity(Intent.createChooser(send, chooserTitle)) }
}

private val DIALOG_MAX_WIDTH = 520.dp
private const val COPIED_FEEDBACK_MS = 1500L

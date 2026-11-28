package ru.tinyops.deepreader.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.model.RawResponse
import ru.tinyops.deepreader.ui.components.ExpressiveLoadingIndicator

/**
 * Shows the verbatim model output behind an enrichment failure.
 *
 * The body is fetched when the dialog opens because the raw response is never
 * synced to the device. [load] reports whether the device is offline so the
 * dialog can explain why nothing arrived.
 */
@Composable
fun RawResponseDialog(articleId: String, load: suspend (String) -> RawResponseResult, onDismiss: () -> Unit) {
    var result by remember(articleId) { mutableStateOf<RawResponseResult?>(null) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(articleId) { result = load(articleId) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_LABEL_MILLIS)
            copied = false
        }
    }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                Text(
                    text = stringResource(R.string.raw_response_title),
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = stringResource(R.string.raw_response_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 16.dp)
                )
                RawBody(result = result)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val ready = result as? RawResponseResult.Ready
                    val clipboard = LocalClipboardManager.current
                    if (ready != null) {
                        val copyText = ready.response.raw.ifBlank { ready.response.error }
                        if (copyText.isNotBlank()) {
                            OutlinedButton(
                                onClick = {
                                    val safeCopy = copyText.take(MAX_CLIPBOARD_CHARS)
                                    if (runCatching { clipboard.setText(AnnotatedString(safeCopy)) }.isSuccess) {
                                        copied = true
                                    }
                                }
                            ) {
                                CopyGlyph(modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    stringResource(
                                        if (copied) R.string.raw_response_copied_short else R.string.raw_response_copy
                                    )
                                )
                            }
                        }
                    }
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.raw_response_close))
                    }
                }
            }
        }
    }
}

@Composable
private fun RawBody(result: RawResponseResult?) {
    val bodyModifier = Modifier
        .fillMaxWidth()
        .heightIn(max = 380.dp)
        .verticalScroll(rememberScrollState())
    when (result) {
        null -> LoadingRow()
        RawResponseResult.Offline -> Text(
            text = stringResource(R.string.raw_response_offline),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        is RawResponseResult.Failed -> Text(
            text = result.message.ifBlank { stringResource(R.string.raw_response_failed) },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error
        )
        is RawResponseResult.Ready -> RawContent(response = result.response, bodyModifier = bodyModifier)
    }
}

@Composable
private fun RawContent(response: RawResponse, bodyModifier: Modifier) {
    Column(modifier = bodyModifier) {
        if (response.error.isNotBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            ) {
                Text(
                    text = response.error,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
        if (response.raw.isBlank()) {
            Text(
                text = stringResource(R.string.raw_response_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            val preview = if (response.raw.length > MAX_PREVIEW_CHARS) {
                response.raw.take(MAX_PREVIEW_CHARS) + "\n\n...[truncated]"
            } else {
                response.raw
            }
            SelectionContainer {
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 560.dp)
                )
            }
        }
    }
}

@Composable
private fun LoadingRow() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ExpressiveLoadingIndicator(size = 18.dp)
        Text(
            text = stringResource(R.string.raw_response_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private const val COPIED_LABEL_MILLIS = 2000L
private const val MAX_PREVIEW_CHARS = 64_000
private const val MAX_CLIPBOARD_CHARS = 256_000

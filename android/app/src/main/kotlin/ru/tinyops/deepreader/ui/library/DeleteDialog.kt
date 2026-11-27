package ru.tinyops.deepreader.ui.library

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import ru.tinyops.deepreader.R

/** Confirms before the optimistic delete leaves the outbox queue. */
@Composable
fun DeleteDialog(articleTitle: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.article_delete_title)) },
        text = {
            Text(
                stringResource(
                    R.string.article_delete_body,
                    articleTitle.ifBlank { stringResource(R.string.article_untitled) }
                )
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = stringResource(R.string.article_delete_confirm),
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.article_delete_cancel))
            }
        }
    )
}

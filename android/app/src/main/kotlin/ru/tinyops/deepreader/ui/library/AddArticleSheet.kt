package ru.tinyops.deepreader.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.ui.components.MarkdownBudgetLevel
import ru.tinyops.deepreader.ui.components.MarkdownBudgetStatus

/** Which input the add sheet is showing. */
enum class AddArticleMode {
    URL,
    TEXT
}

/**
 * Bottom sheet for adding an article URL or pasted text.
 *
 * Both modes queue the write through the repository, so adding works offline.
 * The sheet reports the remaining markdown.new budget because the URL path uses
 * it on the server.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddArticleSheet(
    mode: AddArticleMode,
    budget: MarkdownBudgetStatus,
    onDismiss: () -> Unit,
    onSubmitUrl: (String) -> Unit,
    onSubmitText: (text: String, title: String, url: String) -> Unit
) {
    var url by rememberSaveable(mode) { mutableStateOf("") }
    var text by rememberSaveable(mode) { mutableStateOf("") }
    var title by rememberSaveable(mode) { mutableStateOf("") }
    var sourceUrl by rememberSaveable(mode) { mutableStateOf("") }
    var error by rememberSaveable(mode) { mutableStateOf<AddArticleError?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun submit() {
        val failure = if (mode == AddArticleMode.URL) {
            urlError(url)
        } else {
            validateTextInput(text, sourceUrl)
        }
        error = failure
        if (failure != null) return
        if (mode == AddArticleMode.URL) {
            onSubmitUrl(url.trim())
        } else {
            onSubmitText(text.trim(), title.trim(), sourceUrl.trim())
        }
        onDismiss()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp)
        ) {
            AddSheetHeader(mode = mode)
            if (mode == AddArticleMode.URL) {
                UrlFields(
                    url = url,
                    error = error,
                    onUrlChange = {
                        url = it
                        if (error != null) error = urlError(it)
                    },
                    onDone = { submit() }
                )
            } else {
                TextFields(
                    title = title,
                    sourceUrl = sourceUrl,
                    text = text,
                    error = error,
                    onTitleChange = { title = it },
                    onSourceUrlChange = {
                        sourceUrl = it
                        if (error != null) error = validateTextInput(text, it)
                    },
                    onTextChange = {
                        text = it
                        if (error != null) error = validateTextInput(it, sourceUrl)
                    }
                )
            }
            error?.let { failure ->
                Text(
                    text = stringResource(failure.messageRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            if (mode == AddArticleMode.URL && budget.enabled) {
                BudgetLine(budget = budget)
            }
            AddSheetFooter(
                canSubmit = canSubmit(mode, url, text),
                onCancel = onDismiss,
                onSubmit = { submit() }
            )
        }
    }
}

@Composable
private fun AddSheetHeader(mode: AddArticleMode) {
    val titleRes = if (mode == AddArticleMode.URL) R.string.add_article_title else R.string.add_text_title
    val descriptionRes = if (mode == AddArticleMode.URL) {
        R.string.add_article_description
    } else {
        R.string.add_text_description
    }
    Text(text = stringResource(titleRes), style = MaterialTheme.typography.headlineSmall)
    Text(
        text = stringResource(descriptionRes),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp, bottom = 16.dp)
    )
}

@Composable
private fun UrlFields(url: String, error: AddArticleError?, onUrlChange: (String) -> Unit, onDone: () -> Unit) {
    OutlinedTextField(
        value = url,
        onValueChange = onUrlChange,
        label = { Text(stringResource(R.string.add_article_url_label)) },
        placeholder = { Text(stringResource(R.string.add_article_url_placeholder)) },
        singleLine = true,
        isError = error != null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun TextFields(
    title: String,
    sourceUrl: String,
    text: String,
    error: AddArticleError?,
    onTitleChange: (String) -> Unit,
    onSourceUrlChange: (String) -> Unit,
    onTextChange: (String) -> Unit
) {
    OutlinedTextField(
        value = title,
        onValueChange = onTitleChange,
        label = { Text(stringResource(R.string.add_text_title_label)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = sourceUrl,
        onValueChange = onSourceUrlChange,
        label = { Text(stringResource(R.string.add_text_url_label)) },
        singleLine = true,
        isError = error == AddArticleError.InvalidUrl || error == AddArticleError.InvalidScheme,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
    )
    OutlinedTextField(
        value = text,
        onValueChange = onTextChange,
        label = { Text(stringResource(R.string.add_text_body_label)) },
        placeholder = { Text(stringResource(R.string.add_text_body_placeholder)) },
        minLines = 6,
        maxLines = 10,
        isError = error == AddArticleError.TextRequired,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
    )
}

@Composable
private fun AddSheetFooter(canSubmit: Boolean, onCancel: () -> Unit, onSubmit: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(onClick = onCancel) {
            Text(stringResource(R.string.add_cancel))
        }
        Button(onClick = onSubmit, enabled = canSubmit, modifier = Modifier.padding(start = 8.dp)) {
            PlusGlyph(modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.add_action))
        }
    }
}

@Composable
private fun BudgetLine(budget: MarkdownBudgetStatus) {
    if (budget.level == MarkdownBudgetLevel.EXHAUSTED) {
        Text(
            text = stringResource(R.string.markdown_budget_sheet_exhausted, budget.dailyLimit),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 12.dp)
        )
        return
    }
    Text(
        text = pluralStringResource(
            R.plurals.markdown_budget_sheet_remaining,
            budget.remaining,
            budget.remaining,
            budget.unitsRemaining,
            budget.dailyLimit
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp)
    )
}

/** Validation failures of the add sheet. */
internal enum class AddArticleError(val messageRes: Int) {
    UrlRequired(R.string.add_error_url_required),
    InvalidUrl(R.string.add_error_url_invalid),
    InvalidScheme(R.string.add_error_url_scheme),
    TextRequired(R.string.add_error_text_required)
}

/** Whether the submit button can run with the current input. */
internal fun canSubmit(mode: AddArticleMode, url: String, text: String): Boolean =
    if (mode == AddArticleMode.URL) url.isNotBlank() else text.isNotBlank()

/** Validates the text mode fields; returns the first problem or null. */
internal fun validateTextInput(text: String, sourceUrl: String): AddArticleError? {
    if (text.isBlank()) return AddArticleError.TextRequired
    if (sourceUrl.isNotBlank()) return urlError(sourceUrl)
    return null
}

/** Validates a URL field with the same rules the server applies. */
internal fun urlError(value: String): AddArticleError? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return AddArticleError.UrlRequired
    if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return AddArticleError.InvalidUrl
    val scheme = trimmed.substringBefore("://", missingDelimiterValue = "")
    if (scheme.isEmpty() || trimmed == scheme) return AddArticleError.InvalidUrl
    if (!scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true)) {
        return AddArticleError.InvalidScheme
    }
    val parsed = trimmed.toHttpUrlOrNull() ?: return AddArticleError.InvalidUrl
    if (parsed.host.isBlank()) return AddArticleError.InvalidUrl
    return null
}

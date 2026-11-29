@file:Suppress("TooManyFunctions", "LongParameterList")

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
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.transcript.YouTubeUrl
import ru.tinyops.deepreader.core.transcript.YouTubeUrlError
import ru.tinyops.deepreader.core.transcript.YouTubeUrlResult
import ru.tinyops.deepreader.ui.components.ExpressiveButtonGroup
import ru.tinyops.deepreader.ui.components.MarkdownBudgetLevel
import ru.tinyops.deepreader.ui.components.MarkdownBudgetStatus

/** Which input the add sheet is showing. */
enum class AddArticleMode {
    URL,
    TEXT,
    YOUTUBE
}

/**
 * Bottom sheet for adding an article URL, pasted text, or a YouTube video.
 *
 * Every mode queues the write through the repository, so adding works offline;
 * a YouTube link starts an on-device transcription job instead. The mode switch
 * at the top keeps a single entry point in the library header. The sheet
 * reports the remaining markdown.new budget because only the URL path uses it
 * on the server.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddArticleSheet(
    initialMode: AddArticleMode = AddArticleMode.URL,
    budget: MarkdownBudgetStatus,
    onDismiss: () -> Unit,
    onSubmitUrl: (String) -> Unit,
    onSubmitText: (text: String, title: String, url: String) -> Unit,
    isAudioConfigured: Boolean = true,
    onSubmitYouTube: (String) -> Unit = {},
    onOpenAudioSettings: () -> Unit = {}
) {
    var currentMode by rememberSaveable(initialMode) { mutableStateOf(initialMode) }
    var url by rememberSaveable(initialMode) { mutableStateOf("") }
    var text by rememberSaveable(initialMode) { mutableStateOf("") }
    var title by rememberSaveable(initialMode) { mutableStateOf("") }
    var sourceUrl by rememberSaveable(initialMode) { mutableStateOf("") }
    var error by rememberSaveable(initialMode) { mutableStateOf<AddArticleError?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun submit() {
        val failure = addSheetError(currentMode, url = url, text = text, sourceUrl = sourceUrl)
        error = failure
        if (failure != null) return
        when (currentMode) {
            AddArticleMode.URL -> onSubmitUrl(url.trim())
            AddArticleMode.TEXT -> onSubmitText(text.trim(), title.trim(), sourceUrl.trim())
            AddArticleMode.YOUTUBE -> {
                if (!isAudioConfigured) return
                onSubmitYouTube(url.trim())
            }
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
            AddSheetModeSwitch(
                mode = currentMode,
                onSelect = {
                    currentMode = it
                    error = null
                }
            )
            AddSheetHeader(mode = currentMode)
            AddSheetFields(
                mode = currentMode,
                url = url,
                text = text,
                title = title,
                sourceUrl = sourceUrl,
                error = error,
                isAudioConfigured = isAudioConfigured,
                onUrlChange = { value ->
                    url = value
                    if (error != null) error = addSheetError(currentMode, value, text, sourceUrl)
                },
                onTitleChange = { title = it },
                onSourceUrlChange = { value ->
                    sourceUrl = value
                    if (error != null) error = addSheetError(currentMode, url, text, value)
                },
                onTextChange = { value ->
                    text = value
                    if (error != null) error = addSheetError(currentMode, url, value, sourceUrl)
                },
                onDone = { submit() },
                onUseYouTube = {
                    currentMode = AddArticleMode.YOUTUBE
                    error = null
                },
                onOpenAudioSettings = onOpenAudioSettings
            )
            error?.let { failure ->
                Text(
                    text = stringResource(failure.messageRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            if (currentMode == AddArticleMode.URL && budget.enabled) {
                BudgetLine(budget = budget)
            }
            AddSheetFooter(
                canSubmit = canSubmit(currentMode, url, text, isAudioConfigured),
                onCancel = onDismiss,
                onSubmit = { submit() }
            )
        }
    }
}

/** The mode-specific input fields of the sheet. */
@Composable
private fun AddSheetFields(
    mode: AddArticleMode,
    url: String,
    text: String,
    title: String,
    sourceUrl: String,
    error: AddArticleError?,
    isAudioConfigured: Boolean,
    onUrlChange: (String) -> Unit,
    onTitleChange: (String) -> Unit,
    onSourceUrlChange: (String) -> Unit,
    onTextChange: (String) -> Unit,
    onDone: () -> Unit,
    onUseYouTube: () -> Unit,
    onOpenAudioSettings: () -> Unit
) {
    when (mode) {
        AddArticleMode.URL -> {
            LinkField(
                url = url,
                error = error,
                labelRes = R.string.add_article_url_label,
                placeholderRes = R.string.add_article_url_placeholder,
                onUrlChange = onUrlChange,
                onDone = onDone
            )
            if (detectsYouTubeLink(url)) {
                YouTubeHintChip(onUseYouTube = onUseYouTube)
            }
        }
        AddArticleMode.TEXT -> TextFields(
            title = title,
            sourceUrl = sourceUrl,
            text = text,
            error = error,
            onTitleChange = onTitleChange,
            onSourceUrlChange = onSourceUrlChange,
            onTextChange = onTextChange
        )
        AddArticleMode.YOUTUBE -> {
            LinkField(
                url = url,
                error = error,
                labelRes = R.string.add_youtube_url_label,
                placeholderRes = R.string.add_youtube_url_placeholder,
                onUrlChange = onUrlChange,
                onDone = onDone
            )
            if (!isAudioConfigured) {
                AudioConfigNotice(onOpenAudioSettings = onOpenAudioSettings)
            }
        }
    }
}

/** Segmented switch between the link, text, and video inputs. */
@Composable
private fun AddSheetModeSwitch(mode: AddArticleMode, onSelect: (AddArticleMode) -> Unit) {
    val options = AddArticleMode.entries
    val labels = options.map { option ->
        val labelRes = when (option) {
            AddArticleMode.URL -> R.string.add_mode_link
            AddArticleMode.TEXT -> R.string.add_mode_text
            AddArticleMode.YOUTUBE -> R.string.add_mode_video
        }
        stringResource(labelRes)
    }
    ExpressiveButtonGroup(
        options = labels,
        selectedIndex = options.indexOf(mode),
        onSelect = { index -> onSelect(options[index]) },
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 16.dp)
    )
}

@Composable
private fun AddSheetHeader(mode: AddArticleMode) {
    val titleRes = when (mode) {
        AddArticleMode.URL -> R.string.add_article_title
        AddArticleMode.TEXT -> R.string.add_text_title
        AddArticleMode.YOUTUBE -> R.string.add_youtube_title
    }
    val descriptionRes = when (mode) {
        AddArticleMode.URL -> R.string.add_article_description
        AddArticleMode.TEXT -> R.string.add_text_description
        AddArticleMode.YOUTUBE -> R.string.add_youtube_description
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
private fun LinkField(
    url: String,
    error: AddArticleError?,
    labelRes: Int,
    placeholderRes: Int,
    onUrlChange: (String) -> Unit,
    onDone: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }
    OutlinedTextField(
        value = url,
        onValueChange = onUrlChange,
        label = { Text(stringResource(labelRes)) },
        placeholder = { Text(stringResource(placeholderRes)) },
        singleLine = true,
        isError = error != null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
    )
}

/** Non-blocking hint that switches a pasted YouTube link to transcription. */
@Composable
private fun YouTubeHintChip(onUseYouTube: () -> Unit) {
    AssistChip(
        onClick = onUseYouTube,
        label = { Text(stringResource(R.string.add_youtube_detected)) },
        leadingIcon = { VideoPlayGlyph(modifier = Modifier.size(16.dp)) },
        modifier = Modifier.padding(top = 8.dp)
    )
}

/** Inline notice that a transcription provider is missing, with a settings action. */
@Composable
private fun AudioConfigNotice(onOpenAudioSettings: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = stringResource(R.string.add_youtube_not_configured),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            TextButton(onClick = onOpenAudioSettings) {
                Text(stringResource(R.string.add_youtube_open_settings))
            }
        }
    }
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
    TextRequired(R.string.add_error_text_required),
    YouTubeRequired(R.string.add_youtube_error_required),
    YouTubeHost(R.string.add_youtube_error_host),
    YouTubeNoVideo(R.string.add_youtube_error_no_video),
    YouTubeInvalid(R.string.add_youtube_error_invalid)
}

/** Whether the submit button can run with the current input. */
internal fun canSubmit(mode: AddArticleMode, url: String, text: String, isAudioConfigured: Boolean = true): Boolean =
    when (mode) {
        AddArticleMode.URL -> url.isNotBlank()
        AddArticleMode.TEXT -> text.isNotBlank()
        AddArticleMode.YOUTUBE -> isAudioConfigured && url.isNotBlank()
    }

/** The validation failure of the current mode, or null when the input can be submitted. */
internal fun addSheetError(mode: AddArticleMode, url: String, text: String, sourceUrl: String): AddArticleError? =
    when (mode) {
        AddArticleMode.URL -> urlError(url)
        AddArticleMode.TEXT -> validateTextInput(text = text, sourceUrl = sourceUrl)
        AddArticleMode.YOUTUBE -> youTubeUrlError(url)
    }

/** Whether the typed text already points at a single YouTube video. */
internal fun detectsYouTubeLink(value: String): Boolean = YouTubeUrl.parse(value) != null

/** Validates a YouTube link field; returns null when a transcription can start. */
internal fun youTubeUrlError(value: String): AddArticleError? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return AddArticleError.YouTubeRequired
    return when (val result = YouTubeUrl.validate(trimmed)) {
        is YouTubeUrlResult.Valid -> null
        is YouTubeUrlResult.Invalid -> when (result.error) {
            YouTubeUrlError.NOT_HTTP_URL, YouTubeUrlError.INVALID_VIDEO_ID -> AddArticleError.YouTubeInvalid
            YouTubeUrlError.NOT_YOUTUBE_HOST -> AddArticleError.YouTubeHost
            YouTubeUrlError.MISSING_VIDEO_ID -> AddArticleError.YouTubeNoVideo
        }
    }
}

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

@file:Suppress("TooManyFunctions")

package ru.tinyops.deepreader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.model.ChatMessage
import ru.tinyops.deepreader.core.model.ChatRole
import ru.tinyops.deepreader.core.model.RequestLimits

/** Interactive Q&A bottom sheet for the open article. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArticleChatSheet(
    articleTitle: String,
    pendingQuote: String?,
    languageTag: String,
    onDismissQuote: () -> Unit,
    onDismiss: () -> Unit,
    viewModel: ArticleChatViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val title = stringResource(R.string.reader_chat_title)
    var draft by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(state.restoreDraft) {
        val restored = state.restoreDraft ?: return@LaunchedEffect
        if (draft.isBlank()) draft = restored
        viewModel.consumeRestoredDraft()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.semantics { paneTitle = title }
    ) {
        ArticleChatSheetContent(
            title = title,
            articleTitle = articleTitle,
            state = state,
            draft = draft,
            pendingQuote = pendingQuote,
            languageTag = languageTag,
            onDraftChange = { draft = it.take(RequestLimits.MAX_CHAT_QUESTION_LEN) },
            onSend = { text ->
                val question = text ?: draft
                draft = ""
                viewModel.sendQuestion(question, pendingQuote, onQuoteConsumed = onDismissQuote)
            },
            onStop = viewModel::stopStreaming,
            onClear = viewModel::clearChat,
            onDismissQuote = onDismissQuote
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun ArticleChatSheetContent(
    title: String,
    articleTitle: String,
    state: ArticleChatUiState,
    draft: String,
    pendingQuote: String?,
    languageTag: String,
    onDraftChange: (String) -> Unit,
    onSend: (String?) -> Unit,
    onStop: () -> Unit,
    onClear: () -> Unit,
    onDismissQuote: () -> Unit
) {
    val listState = rememberLazyListState()
    val totalItems = state.messages.size + if (state.pendingUserTurn != null) 2 else 0

    LaunchedEffect(totalItems, state.streamingAnswer.length) {
        if (totalItems > 0) {
            listState.scrollToItem(totalItems - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 360.dp, max = 640.dp)
            .navigationBarsPadding()
            .imePadding()
    ) {
        ChatSheetHeader(
            title = title,
            subtitle = state.latestModel ?: articleTitle,
            canClear = state.messages.isNotEmpty() && !state.isStreaming,
            onClear = onClear
        )
        HorizontalDivider()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.messages.isEmpty() && state.pendingUserTurn == null) {
                item(key = "empty") {
                    ChatEmptyState(
                        hasQuote = !pendingQuote.isNullOrBlank(),
                        enabled = state.canAsk,
                        onSelectSuggestion = { onSend(it) }
                    )
                }
            }
            items(items = state.messages, key = { it.id }) { msg ->
                ChatMessageRow(message = msg, languageTag = languageTag)
            }
            state.pendingUserTurn?.let { turn ->
                item(key = "pending_user") {
                    UserBubble(question = turn.question, quote = turn.quote)
                }
                item(key = "pending_assistant") {
                    StreamingAssistantBubble(answer = state.streamingAnswer, languageTag = languageTag)
                }
            }
            state.error?.let { err ->
                item(key = "error") {
                    ChatErrorBanner(message = err)
                }
            }
        }
        HorizontalDivider()
        ChatInputBar(
            state = state,
            draft = draft,
            pendingQuote = pendingQuote,
            onDraftChange = onDraftChange,
            onDismissQuote = onDismissQuote,
            onSend = { onSend(null) },
            onStop = onStop
        )
    }
}

@Composable
private fun ChatSheetHeader(title: String, subtitle: String, canClear: Boolean, onClear: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (canClear) {
            TextButton(onClick = onClear) {
                Text(
                    text = stringResource(R.string.reader_chat_clear),
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatEmptyState(hasQuote: Boolean, enabled: Boolean, onSelectSuggestion: (String) -> Unit) {
    val suggestions = if (hasQuote) {
        listOf(
            stringResource(R.string.reader_chat_suggestion_sentence),
            stringResource(R.string.reader_chat_suggestion_grammar)
        )
    } else {
        listOf(
            stringResource(R.string.reader_chat_suggestion_argument),
            stringResource(R.string.reader_chat_suggestion_takeaways)
        )
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.reader_chat_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (enabled) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                suggestions.forEach { text ->
                    SuggestionChipPill(text = text, onClick = { onSelectSuggestion(text) })
                }
            }
        }
    }
}

@Composable
private fun SuggestionChipPill(text: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Surface(
        modifier = Modifier
            .clip(shape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = shape
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun ChatMessageRow(message: ChatMessage, languageTag: String) {
    if (message.role == ChatRole.USER) {
        UserBubble(question = message.content, quote = message.quote)
    } else {
        AssistantBubble(content = message.content, languageTag = languageTag)
    }
}

@Composable
private fun UserBubble(question: String, quote: String) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (quote.isNotBlank()) {
            QuotePreviewBlock(text = quote, modifier = Modifier.fillMaxWidth(0.88f))
        }
        Surface(
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)
        ) {
            SelectionContainer {
                Text(
                    text = question,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }
    }
}

@Composable
private fun AssistantBubble(content: String, languageTag: String) {
    val shape = RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp)
    val codeBackground = MaterialTheme.colorScheme.surfaceVariant
    Surface(
        modifier = Modifier
            .fillMaxWidth(0.95f)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        shape = shape
    ) {
        SelectionContainer {
            Text(
                text = localizedAnnotatedMarkdown(content, languageTag, codeBackground),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
            )
        }
    }
}

@Composable
private fun StreamingAssistantBubble(answer: String, languageTag: String) {
    if (answer.isNotBlank()) {
        AssistantBubble(content = answer, languageTag = languageTag)
    } else {
        val shape = RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp)
        Surface(
            modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            shape = shape
        ) {
            Text(
                text = stringResource(R.string.reader_chat_thinking),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun QuotePreviewBlock(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .height(IntrinsicSize.Min)
            .background(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                shape = RoundedCornerShape(8.dp)
            )
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Box(
            modifier = Modifier
                .width(2.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.primary)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            fontStyle = FontStyle.Italic,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ChatErrorBanner(message: String) {
    val shape = RoundedCornerShape(10.dp)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f), shape),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = shape
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun ChatInputBar(
    state: ArticleChatUiState,
    draft: String,
    pendingQuote: String?,
    onDraftChange: (String) -> Unit,
    onDismissQuote: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit
) {
    val sendLabel = stringResource(R.string.reader_chat_send)
    val stopLabel = stringResource(R.string.reader_chat_stop)
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!pendingQuote.isNullOrBlank()) {
            PendingQuoteChip(quote = pendingQuote, onDismiss = onDismissQuote)
        }
        ChatConnectionNotice(state = state)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChange,
                enabled = state.canAsk,
                placeholder = {
                    val res = if (state.online) {
                        R.string.reader_chat_placeholder
                    } else {
                        R.string.reader_chat_placeholder_offline
                    }
                    Text(text = stringResource(res))
                },
                maxLines = 4,
                modifier = Modifier.weight(1f)
            )
            if (state.isStreaming) {
                FilledIconButton(
                    onClick = onStop,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    ),
                    modifier = Modifier.size(48.dp).semantics { contentDescription = stopLabel }
                ) {
                    StopGlyph(modifier = Modifier.size(18.dp))
                }
            } else {
                FilledIconButton(
                    onClick = onSend,
                    enabled = state.canAsk && draft.isNotBlank(),
                    modifier = Modifier.size(48.dp).semantics { contentDescription = sendLabel }
                ) {
                    ArrowUpGlyph(modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun PendingQuoteChip(quote: String, onDismiss: () -> Unit) {
    val removeLabel = stringResource(R.string.reader_chat_remove_quote)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                shape = RoundedCornerShape(10.dp)
            )
            .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = quote,
            style = MaterialTheme.typography.bodySmall,
            fontStyle = FontStyle.Italic,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.size(32.dp).semantics { contentDescription = removeLabel }
        ) {
            CloseGlyph(modifier = Modifier.size(14.dp))
        }
    }
}

@Composable
private fun ChatConnectionNotice(state: ArticleChatUiState) {
    val hintRes = when {
        !state.online -> R.string.reader_chat_offline_hint
        state.localMode && !state.hasActiveLocalProvider -> R.string.reader_chat_no_provider_hint
        else -> null
    }
    if (hintRes != null) {
        Text(
            text = stringResource(hintRes),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private val INLINE_MARKDOWN_REGEX = Regex("(`[^`]+`|\\*\\*[^*]+\\*\\*|\\*[^*\\n]+\\*)")

private fun localizedAnnotatedMarkdown(
    source: String,
    languageTag: String,
    codeBackground: androidx.compose.ui.graphics.Color
): AnnotatedString {
    val base = buildAnnotatedString {
        val cleaned = source.replace("\r\n", "\n").trim()
        var inCodeFence = false
        val lines = cleaned.split('\n')
        lines.forEachIndexed { index, rawLine ->
            if (rawLine.trimStart().startsWith("```")) {
                inCodeFence = !inCodeFence
                return@forEachIndexed
            }
            if (inCodeFence) {
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground)) {
                    append(rawLine)
                }
            } else {
                val heading = rawLine.replace(HEADING_PREFIX_REGEX, "")
                val isHeading = heading.length != rawLine.length
                val normalized = heading.replace(BULLET_PREFIX_REGEX, "\u2022 ")
                if (isHeading) {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                        appendInlineMarkdown(normalized, codeBackground)
                    }
                } else {
                    appendInlineMarkdown(normalized, codeBackground)
                }
            }
            if (index < lines.lastIndex) append('\n')
        }
    }
    return localizedAnnotatedString(base, languageTag)
}

private fun AnnotatedString.Builder.appendInlineMarkdown(
    line: String,
    codeBackground: androidx.compose.ui.graphics.Color
) {
    var cursor = 0
    for (match in INLINE_MARKDOWN_REGEX.findAll(line)) {
        if (match.range.first > cursor) {
            append(line.substring(cursor, match.range.first))
        }
        val token = match.value
        when {
            token.startsWith("`") && token.endsWith("`") -> {
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground)) {
                    append(token.substring(1, token.length - 1))
                }
            }
            token.startsWith("**") && token.endsWith("**") -> {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                    append(token.substring(2, token.length - 2))
                }
            }
            token.startsWith("*") && token.endsWith("*") -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    append(token.substring(1, token.length - 1))
                }
            }
            else -> append(token)
        }
        cursor = match.range.last + 1
    }
    if (cursor < line.length) {
        append(line.substring(cursor))
    }
}

private fun localizedAnnotatedString(base: AnnotatedString, languageTag: String): AnnotatedString {
    val localizedPrefix = localizedText("", languageTag)
    if (localizedPrefix.spanStyles.isEmpty()) return base
    return buildAnnotatedString {
        localizedPrefix.spanStyles.firstOrNull()?.let { range ->
            pushStyle(range.item)
            append(base)
            pop()
        } ?: append(base)
    }
}

private val HEADING_PREFIX_REGEX = Regex("^#{1,4}\\s+")
private val BULLET_PREFIX_REGEX = Regex("^\\s*[-*]\\s+")

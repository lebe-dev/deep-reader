package ru.tinyops.deepreader.ui.words

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.PhraseType
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.vocab.pendingTranslationShortLabel
import ru.tinyops.deepreader.ui.theme.LocalDeepReaderColors
import ru.tinyops.deepreader.ui.theme.LocalReducedMotion
import ru.tinyops.deepreader.ui.theme.motionPolicy

/**
 * One saved word or phrase.
 *
 * The collapsed line carries the word, its translation, a badge, and the lookup
 * count. Expanding it reveals the context quote, observed forms, and the link
 * to the source article.
 */
@Suppress("LongParameterList")
@Composable
fun WordRow(
    row: WordRowUi,
    query: String,
    language: String,
    online: Boolean,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
    onOpenArticle: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val expandLabel = stringResource(if (row.expanded) R.string.words_collapse else R.string.words_expand)
    val stateLabel = stringResource(
        if (row.expanded) R.string.words_state_expanded else R.string.words_state_collapsed
    )
    val policy = motionPolicy(LocalReducedMotion.current)
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = expandLabel, onClick = onToggle)
                .heightIn(min = 56.dp)
                .padding(horizontal = 4.dp, vertical = 8.dp)
                .semantics { stateDescription = stateLabel },
            verticalAlignment = Alignment.CenterVertically
        ) {
            val rotation by animateFloatAsState(
                targetValue = if (row.expanded) 0f else -90f,
                animationSpec = if (policy.expandAnimations) spring() else snap(),
                label = "wordRowChevron"
            )
            ChevronGlyph(Modifier.size(16.dp).rotate(rotation))
            Spacer(Modifier.width(10.dp))
            WordRowSummary(
                entry = row.entry,
                count = row.count,
                pending = row.pending,
                query = query,
                language = language,
                online = online,
                modifier = Modifier.weight(1f)
            )
        }
        AnimatedVisibility(
            visible = row.expanded,
            enter = if (policy.expandAnimations) expandVertically() + fadeIn() else EnterTransition.None,
            exit = if (policy.expandAnimations) shrinkVertically() + fadeOut() else ExitTransition.None
        ) {
            WordRowDetails(
                row = row,
                onDelete = onDelete,
                onOpenArticle = onOpenArticle
            )
        }
    }
}

@Composable
private fun WordRowSummary(
    entry: VocabEntry,
    count: Int,
    pending: Boolean,
    query: String,
    language: String,
    online: Boolean,
    modifier: Modifier = Modifier
) {
    val highlight = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val badge = badgeLabel(entry)
    val countDescription = if (pending) {
        pluralStringResource(R.plurals.words_lookup_count_pending, count, count, count - entry.count)
    } else {
        pluralStringResource(R.plurals.words_lookup_count, count, count)
    }
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = highlighted(entry.lemma, query, highlight),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (badge.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    TypeBadge(text = badge)
                }
            }
            Spacer(Modifier.height(2.dp))
            if (entry.latestTranslation.isBlank()) {
                // A manually saved term is stored before its translation
                // exists; the outbox fetches one on the next sync.
                Text(
                    text = pendingTranslationShortLabel(online),
                    style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                    color = muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                Text(
                    text = translated(
                        text = entry.latestTranslation,
                        query = query,
                        language = language,
                        highlight = highlight
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = stringResource(R.string.words_count_value, count),
            style = MaterialTheme.typography.labelMedium,
            color = muted,
            modifier = Modifier.clearAndSetSemantics { contentDescription = countDescription }
        )
    }
}

@Composable
private fun WordRowDetails(row: WordRowUi, onDelete: () -> Unit, onOpenArticle: (String) -> Unit) {
    val entry = row.entry
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val deleteLabel = stringResource(R.string.words_delete_description, entry.lemma)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 30.dp, end = 4.dp, bottom = 8.dp)
    ) {
        if (entry.latestContext.isNotBlank()) {
            ContextQuote(text = entry.latestContext)
            Spacer(Modifier.height(8.dp))
        }
        if (row.surfaceForms.isNotEmpty()) {
            Text(
                text = stringResource(R.string.words_seen_as, row.surfaceForms.joinToString(", ")),
                style = MaterialTheme.typography.labelSmall,
                color = muted
            )
            Spacer(Modifier.height(6.dp))
        }
        SourceLine(row = row, onOpenArticle = onOpenArticle)
        TextButton(
            onClick = onDelete,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.semantics { contentDescription = deleteLabel }
        ) {
            Text(text = stringResource(R.string.words_delete))
        }
    }
}

/** The stored context is labelled with its source here and only here. */
@Composable
private fun ContextQuote(text: String) {
    Row(
        modifier = Modifier
            .height(IntrinsicSize.Min)
            .padding(vertical = 4.dp)
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .width(2.dp)
                .background(MaterialTheme.colorScheme.outlineVariant)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = stringResource(R.string.words_context_quote, text),
            style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SourceLine(row: WordRowUi, onOpenArticle: (String) -> Unit) {
    val entry = row.entry
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val capturedAt = formatCapturedAt(entry.lastSeen)
    val openLabel = stringResource(
        R.string.words_open_article_description,
        entry.latestArticleTitle.ifBlank { entry.lemma }
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            if (entry.latestArticleTitle.isNotBlank()) {
                Text(
                    text = entry.latestArticleTitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (capturedAt.isNotEmpty()) {
                Text(
                    text = capturedAt,
                    style = MaterialTheme.typography.labelSmall,
                    color = muted
                )
            }
        }
        if (row.articleAvailable) {
            Text(
                text = stringResource(R.string.words_open_article),
                style = MaterialTheme.typography.labelLarge,
                color = LocalDeepReaderColors.current.readerAccent,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clickable(onClickLabel = openLabel) {
                        onOpenArticle(entry.latestArticleId)
                    }
                    .padding(horizontal = 8.dp, vertical = 8.dp)
            )
        }
    }
}

@Composable
private fun TypeBadge(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(4.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun badgeLabel(entry: VocabEntry): String = if (entry.kind == LookupKind.PHRASE) {
    when (entry.latestPhraseType) {
        PhraseType.IDIOM -> stringResource(R.string.words_phrase_idiom)
        PhraseType.PHRASAL_VERB -> stringResource(R.string.words_phrase_phrasal_verb)
        PhraseType.TERM -> stringResource(R.string.words_phrase_term)
        else -> stringResource(R.string.words_phrase_default)
    }
} else {
    entry.latestCefrLevel.orEmpty()
}

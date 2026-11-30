package ru.tinyops.deepreader.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticleStatus

@Composable
internal fun ArticleMenu(
    expanded: Boolean,
    article: ArticleMeta,
    isRead: Boolean,
    progressPercent: Int,
    actions: ArticleCardActions,
    menuActions: ArticleMenuActions
) {
    DropdownMenu(expanded = expanded, onDismissRequest = menuActions.onDismiss) {
        DropdownMenuItem(
            text = {
                Text(stringResource(if (article.pinned) R.string.article_unpin else R.string.article_pin))
            },
            leadingIcon = { PinGlyph(modifier = Modifier.size(18.dp), filled = article.pinned) },
            onClick = {
                menuActions.onDismiss()
                actions.onTogglePin(article.id, !article.pinned)
            }
        )
        if (article.status == ArticleStatus.ENRICHED) {
            DropdownMenuItem(
                text = {
                    Text(stringResource(if (isRead) R.string.article_mark_unread else R.string.article_mark_read))
                },
                leadingIcon = {
                    if (isRead) {
                        CircleGlyph(modifier = Modifier.size(18.dp))
                    } else {
                        CheckGlyph(modifier = Modifier.size(18.dp))
                    }
                },
                onClick = {
                    menuActions.onDismiss()
                    actions.onSetRead(article.id, !isRead)
                }
            )
            if (progressPercent > 0) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.article_reset_progress)) },
                    leadingIcon = { RefreshGlyph(modifier = Modifier.size(18.dp)) },
                    onClick = {
                        menuActions.onDismiss()
                        actions.onResetProgress(article.id)
                    }
                )
            }
        }
        if (article.summary.isNotBlank()) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.article_view_summary)) },
                leadingIcon = { FileTextGlyph(modifier = Modifier.size(18.dp)) },
                onClick = menuActions.onViewSummary
            )
        }
        HorizontalDivider()
        DropdownMenuItem(
            text = {
                Text(
                    text = stringResource(R.string.article_delete),
                    color = MaterialTheme.colorScheme.error
                )
            },
            leadingIcon = {
                TrashGlyph(modifier = Modifier.size(18.dp), color = MaterialTheme.colorScheme.error)
            },
            onClick = menuActions.onDelete
        )
    }
}

@Composable
internal fun StatusBadge(status: String, progressStage: String, modifier: Modifier = Modifier) {
    val failed = status in FailedStatuses
    val container = if (failed) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val content = if (failed) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(color = container, shape = RoundedCornerShape(6.dp), modifier = modifier) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (status in ProcessingStatuses) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
            Text(
                text = progressStage.ifBlank { statusLabel(status) },
                style = MaterialTheme.typography.labelSmall,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun FailureBox(article: ArticleMeta, canViewRaw: Boolean, onRetry: () -> Unit, onViewRaw: () -> Unit) {
    // Actions on the error container take the paired "on" color: the default
    // TextButton color is the brand primary, which is unreadable on the dark
    // palette's error container.
    val actionColors = ButtonDefaults.textButtonColors(
        contentColor = MaterialTheme.colorScheme.onErrorContainer
    )
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
    ) {
        Column(modifier = Modifier.padding(start = 12.dp, top = 8.dp, end = 8.dp, bottom = 4.dp)) {
            Text(
                text = failureMessage(article.status),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (canViewRaw) {
                    TextButton(onClick = onViewRaw, colors = actionColors) {
                        FileTextGlyph(modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.raw_response_title))
                    }
                }
                TextButton(onClick = onRetry, colors = actionColors) {
                    RefreshGlyph(modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.article_retry))
                }
            }
        }
    }
}

@Composable
private fun statusLabel(status: String): String = stringResource(
    when (status) {
        ArticleStatus.QUEUED -> R.string.article_status_queued
        ArticleStatus.FETCHING -> R.string.article_status_fetching
        ArticleStatus.FETCHED -> R.string.article_status_fetched
        ArticleStatus.ENRICHING -> R.string.article_status_enriching
        ArticleStatus.ENRICHED -> R.string.article_status_ready
        ArticleStatus.FETCH_FAILED -> R.string.article_status_fetch_failed
        ArticleStatus.ENRICH_FAILED -> R.string.article_status_process_failed
        ArticleStatus.BLOCKED -> R.string.article_status_blocked
        else -> R.string.article_status_queued
    }
)

@Composable
private fun failureMessage(status: String): String = stringResource(
    when (status) {
        ArticleStatus.FETCH_FAILED -> R.string.article_failed_fetch
        ArticleStatus.BLOCKED -> R.string.article_failed_blocked
        else -> R.string.article_failed_process
    }
)

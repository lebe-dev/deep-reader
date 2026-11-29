package ru.tinyops.deepreader.ui.library

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.library.isAudio
import ru.tinyops.deepreader.core.library.isDiscussion
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.ui.components.CoverageBadge
import ru.tinyops.deepreader.ui.theme.LocalDeepReaderColors
import ru.tinyops.deepreader.ui.theme.LocalReducedMotion
import ru.tinyops.deepreader.ui.theme.motionPolicy

/**
 * One library entry.
 *
 * A processing card animates a gradient border unless the system asks for
 * reduced motion, a pinned card sits on a slightly darker fill, and a failed
 * card explains the failure and offers a retry. The body opens the reader once
 * the article is enriched or a raw cached body exists, and an enriched card
 * without a cached body shows a download hint.
 */
@Composable
fun ArticleCard(
    item: LibraryItem,
    actions: ArticleCardActions,
    loadRawResponse: suspend (String) -> RawResponseResult,
    modifier: Modifier = Modifier
) {
    val article = item.article
    val isRead = item.isRead
    val progressPercent = item.progressPercent
    val isProcessing = article.status in ProcessingStatuses
    val isFailed = article.status in FailedStatuses
    val isEnriched = article.status == ArticleStatus.ENRICHED
    val canOpen = isEnriched || item.canReadRaw
    val shape = RoundedCornerShape(16.dp)
    val colors = MaterialTheme.colorScheme
    val borderModifier = when {
        isProcessing -> Modifier.processingBorder(shape)
        article.pinned -> Modifier.border(1.dp, colors.primary.copy(alpha = 0.4f), shape)
        else -> Modifier.border(1.dp, colors.outlineVariant, shape)
    }
    val dialogs = remember { CardDialogs() }
    Column(
        modifier = modifier
            .clip(shape)
            .background(cardBackground(colors.surfaceContainerLow, pinned = article.pinned))
            .then(borderModifier)
            .clickable(enabled = canOpen) { actions.onOpen(article.id) }
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        ArticleHeader(
            article = article,
            isRead = isRead,
            progressPercent = progressPercent,
            actions = actions,
            dialogs = dialogs
        )
        if (isFailed) {
            FailureBox(
                article = article,
                canViewRaw = article.status == ArticleStatus.ENRICH_FAILED,
                onRetry = { actions.onRetry(article.id) },
                onViewRaw = { dialogs.raw = true }
            )
        }
        ArticleMetaRow(
            article = article,
            isEnriched = isEnriched,
            isCachedOffline = item.isCachedOffline
        )
        if (!isRead && progressPercent in 1..99) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val label = stringResource(R.string.article_reading_progress)
                LinearProgressIndicator(
                    progress = { progressPercent / 100f },
                    modifier = Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .semantics { contentDescription = label },
                    color = colors.primary.copy(alpha = 0.6f),
                    trackColor = colors.surfaceVariant
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.article_reading_progress_value, progressPercent),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant
                )
            }
        }
    }
    ArticleDialogs(
        article = article,
        dialogs = dialogs,
        actions = actions,
        loadRawResponse = loadRawResponse
    )
}

@Composable
private fun ArticleHeader(
    article: ArticleMeta,
    isRead: Boolean,
    progressPercent: Int,
    actions: ArticleCardActions,
    dialogs: CardDialogs
) {
    var menuOpen by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.Top) {
        if (article.pinned) {
            PinnedControl(onUnpin = { actions.onTogglePin(article.id, false) }, tint = colors.primary)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = article.title.ifBlank { stringResource(R.string.article_untitled) },
                style = MaterialTheme.typography.titleMedium,
                color = if (isRead) colors.onSurfaceVariant else colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (article.author.isNotBlank()) {
                Text(
                    text = article.author,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (article.status != ArticleStatus.ENRICHED) {
            StatusBadge(
                status = article.status,
                progressStage = article.progressStage,
                modifier = Modifier.widthIn(max = 168.dp)
            )
            Spacer(Modifier.width(4.dp))
        }
        Box {
            val actionsDescription = stringResource(R.string.article_actions)
            IconButton(
                onClick = { menuOpen = true },
                modifier = Modifier.semantics { contentDescription = actionsDescription }
            ) {
                MoreVerticalGlyph(modifier = Modifier.size(20.dp), color = colors.onSurfaceVariant)
            }
            ArticleMenu(
                expanded = menuOpen,
                article = article,
                isRead = isRead,
                progressPercent = progressPercent,
                actions = actions,
                menuActions = ArticleMenuActions(
                    onDismiss = { menuOpen = false },
                    onViewSummary = {
                        menuOpen = false
                        dialogs.summary = true
                    },
                    onDelete = {
                        menuOpen = false
                        dialogs.delete = true
                    }
                )
            )
        }
    }
}

/** A compact unpin control that sits flush with the first line of the title. */
@Composable
private fun PinnedControl(onUnpin: () -> Unit, tint: Color) {
    val description = stringResource(R.string.article_unpin_short)
    Box(
        modifier = Modifier
            .padding(top = 2.dp, end = 2.dp)
            .size(20.dp)
            .clip(CircleShape)
            .clickable(onClick = onUnpin)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        PinGlyph(modifier = Modifier.size(13.dp), color = tint, filled = true)
    }
}

@Composable
private fun ArticleMetaRow(article: ArticleMeta, isEnriched: Boolean, isCachedOffline: Boolean) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isEnriched) {
            CoverageBadge(coverage = article.enrichmentCoverage)
        }
        if (isEnriched) Spacer(Modifier.width(8.dp))
        if (isEnriched && !isCachedOffline) {
            val notCachedDescription = stringResource(R.string.article_not_cached_offline)
            Box(modifier = Modifier.semantics { contentDescription = notCachedDescription }) {
                CloudOffGlyph(modifier = Modifier.size(16.dp), color = colors.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
        }
        if (article.publicUrl.isNotBlank()) {
            val publicPageDescription = stringResource(R.string.article_open_public_page)
            IconButton(
                onClick = { context.openUri(article.publicUrl) },
                modifier = Modifier.semantics { contentDescription = publicPageDescription }
            ) {
                GlobeGlyph(modifier = Modifier.size(16.dp), color = colors.onSurfaceVariant)
            }
        }
        if (isDiscussion(article)) {
            val discussionDescription = stringResource(R.string.article_comment_thread)
            Box(modifier = Modifier.semantics { contentDescription = discussionDescription }) {
                MessagesGlyph(modifier = Modifier.size(16.dp), color = colors.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
        }
        if (isAudio(article)) {
            val audioDescription = stringResource(R.string.article_audio_transcript)
            Box(modifier = Modifier.semantics { contentDescription = audioDescription }) {
                HeadphonesGlyph(modifier = Modifier.size(16.dp), color = colors.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
        }
        if (article.sourceDomain.isNotBlank()) {
            SourceDomain(domain = article.sourceDomain, sourceUrl = article.sourceUrl)
        }
        Spacer(Modifier.weight(1f))
        Text(
            text = formatArticleDate(article.createdAt),
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant
        )
    }
}

@Composable
private fun ArticleDialogs(
    article: ArticleMeta,
    dialogs: CardDialogs,
    actions: ArticleCardActions,
    loadRawResponse: suspend (String) -> RawResponseResult
) {
    if (dialogs.summary) {
        SummaryDialog(summary = article.summary, onDismiss = { dialogs.summary = false })
    }
    if (dialogs.delete) {
        DeleteDialog(
            articleTitle = article.title,
            onConfirm = {
                dialogs.delete = false
                actions.onDelete(article.id)
            },
            onDismiss = { dialogs.delete = false }
        )
    }
    if (dialogs.raw) {
        RawResponseDialog(
            articleId = article.id,
            load = loadRawResponse,
            onDismiss = { dialogs.raw = false }
        )
    }
}

/**
 * The card fill: pinned entries are darkened by a fixed amount so they read as
 * a separate group without leaving the palette.
 */
internal fun cardBackground(base: Color, pinned: Boolean): Color {
    if (!pinned) return base
    val amount = if (base.luminance() > 0.5f) PINNED_DARKEN_LIGHT else PINNED_DARKEN_DARK
    return lerp(base, Color.Black, amount)
}

@Composable
internal fun Modifier.processingBorder(shape: RoundedCornerShape): Modifier {
    val colors = LocalDeepReaderColors.current
    val gradient = listOf(colors.processingShimmerStart, colors.processingShimmerEnd)
    if (!motionPolicy(LocalReducedMotion.current).shimmer) {
        return border(2.dp, Brush.linearGradient(gradient), shape)
    }
    val transition = rememberInfiniteTransition(label = "processing")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 2400, easing = LinearEasing)),
        label = "processing-phase"
    )
    val start = Offset(phase * SWEEP_WIDTH, 0f)
    val brush = Brush.linearGradient(
        colors = gradient,
        start = start,
        end = Offset(start.x + SWEEP_WIDTH, SWEEP_WIDTH)
    )
    return border(2.dp, brush, shape)
}

private class CardDialogs {
    var summary by mutableStateOf(false)
    var delete by mutableStateOf(false)
    var raw by mutableStateOf(false)
}

internal val ProcessingStatuses = setOf(
    ArticleStatus.QUEUED,
    ArticleStatus.TOPUP_QUEUED,
    ArticleStatus.FETCHING,
    ArticleStatus.FETCHED,
    ArticleStatus.ENRICHING
)

internal val FailedStatuses = setOf(
    ArticleStatus.FETCH_FAILED,
    ArticleStatus.ENRICH_FAILED,
    ArticleStatus.BLOCKED
)

/** How much of the light palettes' fill a pinned card keeps after darkening. */
private const val PINNED_DARKEN_LIGHT = 0.06f

/** Dark palettes need a larger step to stay visible. */
private const val PINNED_DARKEN_DARK = 0.18f

private const val SWEEP_WIDTH = 1200f

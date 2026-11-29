@file:Suppress("TooManyFunctions", "LongParameterList")

package ru.tinyops.deepreader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.reader.InlineSegment
import ru.tinyops.deepreader.ui.navigation.CheckGlyph
import ru.tinyops.deepreader.ui.theme.LocalDeepReaderColors

/** Space below a body block. */
private val BlockSpacing = 12.dp

/** Extra space above a heading. */
private val HeadingSpacing = 20.dp

/** Title, byline, source, coverage, and the model that produced the enrichment. */
@Composable
internal fun ArticleHeaderBlock(item: ArticleHeaderItem, onOpenUrl: ((String) -> Unit)?) {
    val header = item.header
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Text(
            text = header.title.ifBlank { stringResource(R.string.reader_title) },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(8.dp))
        ArticleByline(header = header, muted = muted, onOpenUrl = onOpenUrl)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArticleByline(header: ReaderHeader, muted: Color, onOpenUrl: ((String) -> Unit)?) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        if (header.author.isNotBlank()) {
            Text(text = header.author, style = MaterialTheme.typography.labelLarge, color = muted)
            Text(text = "\u00b7", style = MaterialTheme.typography.labelLarge, color = muted)
        }
        if (header.sourceDomain.isNotBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(enabled = header.sourceUrl.isNotBlank() && onOpenUrl != null) {
                        onOpenUrl?.invoke(header.sourceUrl)
                    }
            ) {
                Text(text = header.sourceDomain, style = MaterialTheme.typography.labelLarge, color = muted)
                Spacer(Modifier.width(3.dp))
                ExternalGlyph(modifier = Modifier.size(10.dp), tint = muted)
            }
        }
        if (header.publicUrl.isNotBlank() && onOpenUrl != null) {
            val publicPage = stringResource(R.string.reader_public_page)
            IconButton(
                onClick = { onOpenUrl(header.publicUrl) },
                modifier = Modifier.semantics { contentDescription = publicPage }
            ) {
                GlobeGlyph(modifier = Modifier.size(14.dp), tint = muted)
            }
        }
        header.coverage?.let { CoverageLabel(coverage = it) }
        if (header.model.isNotBlank()) {
            Text(text = "\u00b7", style = MaterialTheme.typography.labelLarge, color = muted)
            Text(
                text = header.model,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = muted
            )
        }
        if (header.isRead) {
            Text(
                text = stringResource(R.string.reader_read_badge),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.secondaryContainer)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
    }
}

/** Enrichment coverage, private to the reader so the shared badge stays a library concern. */
@Composable
private fun CoverageLabel(coverage: Double) {
    val percent = (coverage * 100).roundToInt().coerceIn(0, 100)
    Text(
        text = stringResource(R.string.reader_coverage, percent),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** The dismissible explanation of the reading marks. */
@Composable
internal fun LegendHintBlock(onDismiss: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val dismissDescription = stringResource(R.string.reader_legend_dismiss)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = BlockSpacing)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
            .padding(start = 12.dp, top = 8.dp, end = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.reader_legend_marks),
                style = MaterialTheme.typography.labelLarge,
                color = muted
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = stringResource(R.string.reader_legend_body),
                style = MaterialTheme.typography.labelSmall,
                color = muted
            )
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.semantics { contentDescription = dismissDescription }
        ) {
            CloseGlyph(modifier = Modifier.size(12.dp), tint = muted)
        }
    }
}

/** The table of contents of an audio transcript, one row per chapter. */
@Composable
internal fun ReaderOutlineBlock(item: ReaderOutlineItem, onJump: (String) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = BlockSpacing)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
            .padding(vertical = 4.dp)
    ) {
        Text(
            text = stringResource(R.string.reader_outline_title),
            style = MaterialTheme.typography.labelLarge,
            color = muted,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp)
        )
        item.entries.forEach { entry ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onJump(entry.targetKey) }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                entry.timestamp?.let { timestamp ->
                    Text(
                        text = timestamp,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = muted,
                        modifier = Modifier.width(56.dp)
                    )
                }
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

/** The collapsible summary card. */
@Composable
internal fun SummaryCardBlock(summary: String, expanded: Boolean, onToggle: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = BlockSpacing)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
    ) {
        TextButton(onClick = onToggle, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.reader_summary),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            ChevronGlyph(
                expanded = expanded,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (expanded) {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
            )
        }
    }
}

/** A Markdown heading scaled from the body size. */
@Composable
internal fun HeadingBlockContent(
    item: HeadingItem,
    model: TokenTextModel?,
    bodyStyle: TextStyle,
    env: TokenTextEnv,
    highlight: TokenHighlight?
) {
    val factor = when (item.level) {
        1 -> 1.6f
        2 -> 1.35f
        3 -> 1.18f
        else -> 1.05f
    }
    val style = bodyStyle.copy(
        fontSize = bodyStyle.fontSize * factor,
        lineHeight = bodyStyle.fontSize * factor * 1.3f,
        fontWeight = FontWeight.SemiBold
    )
    val textColor = quoteColor(item.quote)
    Box(modifier = Modifier.fillMaxWidth().padding(top = HeadingSpacing, bottom = 6.dp)) {
        if (model != null) {
            QuoteRailWrapper(quote = item.quote) {
                TokenText(model = model, textStyle = style, color = textColor, highlight = highlight, env = env)
            }
        }
    }
}

/** A paragraph of prose. */
@Composable
internal fun ParagraphBlockContent(
    model: TokenTextModel?,
    quote: QuoteMeta,
    bodyStyle: TextStyle,
    env: TokenTextEnv,
    highlight: TokenHighlight?
) {
    if (model == null) return
    Box(modifier = Modifier.fillMaxWidth().padding(bottom = BlockSpacing)) {
        QuoteRailWrapper(quote = quote) {
            TokenText(
                model = model,
                textStyle = quoteStyle(quote, bodyStyle),
                color = quoteColor(quote),
                highlight = highlight,
                env = env
            )
        }
    }
}

/** One list item with its bullet or ordinal in the gutter. */
@Composable
internal fun ListItemBlockContent(
    item: ListItemBlock,
    model: TokenTextModel?,
    bodyStyle: TextStyle,
    env: TokenTextEnv,
    highlight: TokenHighlight?
) {
    if (model == null) return
    Box(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        QuoteRailWrapper(quote = item.quote) {
            Row {
                Text(
                    text = if (item.ordered) "${item.ordinal}." else "\u2022",
                    style = bodyStyle.copy(
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    modifier = Modifier.width(if (item.ordered) 28.dp else 18.dp)
                )
                TokenText(
                    model = model,
                    textStyle = quoteStyle(item.quote, bodyStyle),
                    color = quoteColor(item.quote),
                    highlight = highlight,
                    env = env
                )
            }
        }
    }
}

/** A fenced code block, verbatim and non-interactive. */
@Composable
internal fun CodeBlockContent(item: CodeBlockItem, bodyStyle: TextStyle) {
    Box(modifier = Modifier.fillMaxWidth().padding(bottom = BlockSpacing)) {
        QuoteRailWrapper(quote = item.quote) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(12.dp)
            ) {
                Text(
                    text = item.text,
                    style = bodyStyle.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = bodyStyle.fontSize * 0.9f,
                        lineHeight = bodyStyle.fontSize * 1.5f
                    ),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                )
            }
        }
    }
}

/** A GFM table with bordered cells. */
@Composable
internal fun TableBlockContent(
    item: TableBlockItem,
    models: Map<String, TokenTextModel>,
    bodyStyle: TextStyle,
    env: TokenTextEnv,
    highlight: TokenHighlight?
) {
    val border = MaterialTheme.colorScheme.outlineVariant
    val cellStyle = bodyStyle.copy(fontSize = bodyStyle.fontSize * 0.95f)
    Box(modifier = Modifier.fillMaxWidth().padding(bottom = BlockSpacing)) {
        QuoteRailWrapper(quote = item.quote) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .border(1.dp, border, RoundedCornerShape(6.dp))
            ) {
                TableRow(
                    cells = item.header,
                    row = 0,
                    header = true,
                    item = item,
                    models = models,
                    style = cellStyle,
                    env = env,
                    highlight = highlight
                )
                item.rows.forEachIndexed { index, cells ->
                    TableRow(
                        cells = cells,
                        row = index + 1,
                        header = false,
                        item = item,
                        models = models,
                        style = cellStyle,
                        env = env,
                        highlight = highlight
                    )
                }
            }
        }
    }
}

@Composable
private fun TableRow(
    cells: List<List<InlineSegment>>,
    row: Int,
    header: Boolean,
    item: TableBlockItem,
    models: Map<String, TokenTextModel>,
    style: TextStyle,
    env: TokenTextEnv,
    highlight: TokenHighlight?
) {
    val border = MaterialTheme.colorScheme.outlineVariant
    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        cells.forEachIndexed { cell, inline ->
            val model = models[item.cellKey(row, cell)]
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .border(0.5.dp, border)
                    .background(
                        if (header) {
                            MaterialTheme.colorScheme.surfaceVariant
                        } else {
                            Color.Transparent
                        }
                    )
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                if (model != null) {
                    TokenText(
                        model = model,
                        textStyle = if (header) style.copy(fontWeight = FontWeight.SemiBold) else style,
                        highlight = highlight,
                        env = env
                    )
                }
            }
        }
    }
}

/** An article image, tapped to open it full size, with an offline fallback card. */
@Composable
internal fun ImageBlockContent(item: ImageBlockItem, online: Boolean, onImageTap: ((ReaderImageTap) -> Unit)?) {
    var retryKey by remember(item.url) { mutableIntStateOf(0) }
    var failed by remember(item.url) { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth().padding(bottom = BlockSpacing)) {
        QuoteRailWrapper(quote = item.quote) {
            if (failed) {
                ImageUnavailableCard(
                    alt = item.alt,
                    online = online,
                    onRetry = {
                        failed = false
                        retryKey++
                    }
                )
            } else {
                AsyncImage(
                    model = articleImageRequest(item.url, retryKey),
                    contentDescription = item.alt.ifBlank { stringResource(R.string.reader_article_image) },
                    contentScale = ContentScale.FillWidth,
                    onState = { state -> if (state is AsyncImagePainter.State.Error) failed = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = onImageTap != null) {
                            val tap = onImageTap
                            if (tap != null) tap(ReaderImageTap(item.url, item.alt))
                        }
                )
            }
        }
    }
}

/** Memoized request whose retry key restarts a failed load without dropping the disk cache entry. */
@Composable
internal fun articleImageRequest(url: String, retryKey: Int): ImageRequest {
    val context = LocalContext.current
    return remember(url, retryKey) {
        ImageRequest.Builder(context)
            .data(url)
            .memoryCacheKeyExtra(RETRY_KEY_EXTRA, retryKey.toString())
            .build()
    }
}

@Composable
private fun ImageUnavailableCard(alt: String, online: Boolean, onRetry: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val label = alt.ifBlank { stringResource(R.string.reader_image_unavailable) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ImageOffGlyph(modifier = Modifier.size(24.dp), tint = muted)
        Spacer(Modifier.height(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = muted,
            textAlign = TextAlign.Center
        )
        if (alt.isNotBlank()) {
            Text(
                text = stringResource(R.string.reader_image_unavailable),
                style = MaterialTheme.typography.labelSmall,
                color = muted,
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onRetry, enabled = online) {
            Text(text = stringResource(R.string.reader_image_retry))
        }
    }
}

/** A thematic break. */
@Composable
internal fun HorizontalRuleContent(item: HorizontalRuleItem) {
    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        QuoteRailWrapper(quote = item.quote) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant)
            )
        }
    }
}

/**
 * The author line of a comment with its fold control, reply count, and copy
 * button. The author line always stays visible, folded or not.
 */
@Composable
internal fun CommentHeaderBlock(
    item: CommentHeaderItem,
    model: TokenTextModel?,
    bodyStyle: TextStyle,
    env: TokenTextEnv,
    highlight: TokenHighlight?,
    onToggleCollapse: ((Int) -> Unit)?
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val style = bodyStyle.copy(fontSize = bodyStyle.fontSize * 0.95f, fontWeight = FontWeight.SemiBold)
    Box(modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp)) {
        QuoteRailWrapper(quote = QuoteMeta(item.depth, QuoteStyle.COMMENT)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                if (item.foldable) {
                    val expanded = !item.folded
                    val description = stringResource(
                        if (item.folded) R.string.reader_expand_thread else R.string.reader_collapse_thread
                    )
                    IconButton(
                        onClick = { onToggleCollapse?.invoke(item.foldKey) },
                        modifier = Modifier.semantics { contentDescription = description }
                    ) {
                        ChevronGlyph(
                            expanded = expanded,
                            modifier = Modifier.size(14.dp),
                            tint = muted
                        )
                    }
                }
                if (model != null) {
                    Box(modifier = Modifier.weight(1f).padding(end = 4.dp)) {
                        TokenText(
                            model = model,
                            textStyle = style,
                            color = muted,
                            highlight = highlight,
                            env = env
                        )
                    }
                }
                if (item.folded && item.replies > 0) {
                    TextButton(onClick = { onToggleCollapse?.invoke(item.foldKey) }) {
                        Text(
                            text = pluralStringResource(
                                R.plurals.reader_reply_count,
                                item.replies,
                                item.replies
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = muted
                        )
                    }
                }
                CopyCommentButton(text = item.copyText)
            }
        }
    }
}

/** Copies one comment's own text, confirming itself with a check mark. */
@Composable
private fun CopyCommentButton(text: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(text) { mutableStateOf(false) }
    val description = stringResource(R.string.reader_copy_comment)
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPY_FEEDBACK_MS)
            copied = false
        }
    }
    IconButton(
        onClick = {
            clipboard.setText(AnnotatedString(text))
            copied = true
        },
        modifier = Modifier.semantics { contentDescription = description }
    ) {
        if (copied) {
            CheckGlyph(modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
        } else {
            CopyGlyph(modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The Glossary section label. */
@Composable
internal fun GlossaryHeaderBlock() {
    Text(
        text = stringResource(R.string.reader_glossary),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(top = 28.dp, bottom = 12.dp)
    )
}

/** One glossary term and its definition, spoken in the target language. */
@Composable
internal fun GlossaryRowBlock(item: GlossaryRowItem, languageTag: String) {
    val definition = remember(item.definition, languageTag) { localizedText(item.definition, languageTag) }
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Text(text = item.term, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
        Text(
            text = definition,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Mark as read and back to top. */
@Composable
internal fun EndOfArticleBlock(isRead: Boolean, onMarkRead: () -> Unit, onBackToTop: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 28.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
    ) {
        if (!isRead) {
            OutlinedButton(onClick = onMarkRead) {
                Text(text = stringResource(R.string.reader_mark_read))
            }
        }
        Button(onClick = onBackToTop) {
            Text(text = stringResource(R.string.reader_back_to_top))
        }
    }
}

/** Indents a block that sits inside quotes or a comment branch and draws its rail. */
@Composable
internal fun QuoteRailWrapper(quote: QuoteMeta, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (quote.depth <= 0) {
        Box(modifier = modifier.fillMaxWidth()) { content() }
        return
    }
    val rail = LocalDeepReaderColors.current.quoteRail
    val visualDepth = (quote.depth - 1).coerceAtMost(MAX_VISUAL_QUOTE_DEPTH)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = RailIndent * visualDepth)
            .height(IntrinsicSize.Min)
    ) {
        Box(modifier = Modifier.fillMaxHeight().width(2.dp).background(rail))
        Spacer(modifier = Modifier.width(RailIndent))
        Box(modifier = Modifier.weight(1f)) { content() }
    }
}

@Composable
private fun quoteColor(quote: QuoteMeta): Color = if (quote.style == QuoteStyle.QUOTATION) {
    MaterialTheme.colorScheme.onSurfaceVariant
} else {
    MaterialTheme.colorScheme.onBackground
}

private fun quoteStyle(quote: QuoteMeta, bodyStyle: TextStyle): TextStyle =
    if (quote.style == QuoteStyle.QUOTATION) bodyStyle.copy(fontStyle = FontStyle.Italic) else bodyStyle

private const val COPY_FEEDBACK_MS = 1500L
private const val MAX_VISUAL_QUOTE_DEPTH = 6
private const val RETRY_KEY_EXTRA = "article_image_retry"
private val RailIndent = 12.dp

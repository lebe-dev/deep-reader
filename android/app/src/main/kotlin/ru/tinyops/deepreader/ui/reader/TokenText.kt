package ru.tinyops.deepreader.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.ui.navigation.CheckGlyph

/**
 * Interactive reader text: words that report taps and long-presses, marks drawn
 * below them, and links that open when tapped.
 *
 * The annotated text itself is built off the main thread by the screen; this
 * composable only adds the transient selection highlight and the underline layer.
 */
@Composable
fun TokenText(
    model: TokenTextModel,
    textStyle: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    highlight: TokenHighlight? = null,
    env: TokenTextEnv = TokenTextEnv(
        options = TokenTextOptions(
            styles = TokenTextStyles.of(ReaderPalette.LIGHT),
            palette = ReaderPalette.LIGHT
        ),
        actions = TokenTextActions()
    )
) {
    val styles = env.options.styles
    val text = remember(model, highlight, styles) { withHighlight(model, highlight, styles.highlight) }
    val copyLinkState = rememberUpdatedState(env.actions.onCopyLink)
    val inlineContent = copyInlineContent(model, env.options.copiedUrl) { url ->
        copyLinkState.value?.invoke(url)
    }
    val resolvedColor = if (color == Color.Unspecified) MaterialTheme.colorScheme.onBackground else color
    val haptics = LocalHapticFeedback.current
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var markedCursor by remember(model) { mutableIntStateOf(-1) }
    val nextMarkedLabel = stringResource(R.string.reader_next_marked_word)
    val previousMarkedLabel = stringResource(R.string.reader_previous_marked_word)
    // Taps must not lose a gesture when a callback identity changes, so the
    // detector stays installed for a model and reads the latest state instead.
    val options by rememberUpdatedState(env.options)
    val actions by rememberUpdatedState(env.actions)

    fun stepMarkedWord(direction: Int): Boolean {
        val marked = model.annotatedTokens
        if (marked.isEmpty()) return false
        markedCursor = (markedCursor + direction).mod(marked.size)
        val tap = tokenTap(model, layout, origin, marked[markedCursor]) ?: return false
        val onTap = actions.onTokenTap ?: return false
        onTap(tap)
        return true
    }

    BasicText(
        text = text,
        modifier = modifier
            .onGloballyPositioned { origin = it.positionInRoot() }
            .semantics {
                if (model.annotatedTokens.isNotEmpty() && env.actions.onTokenTap != null) {
                    customActions = listOf(
                        CustomAccessibilityAction(nextMarkedLabel) { stepMarkedWord(1) },
                        CustomAccessibilityAction(previousMarkedLabel) { stepMarkedWord(-1) }
                    )
                }
            }
            .drawBehind {
                if (!options.showMarks) return@drawBehind
                val result = layout ?: return@drawBehind
                drawUnderlines(result, model.underlines, options.palette)
            }
            .pointerInput(model) {
                detectTokenGestures(
                    model = model,
                    layout = { layout },
                    origin = { origin },
                    actions = { actions },
                    haptics = haptics
                )
            },
        style = textStyle.copy(color = resolvedColor),
        inlineContent = inlineContent,
        onTextLayout = { layout = it }
    )
}

/** The tap payload of one token, or null when the layout does not cover it. */
private fun tokenTap(model: TokenTextModel, layout: TextLayoutResult?, origin: Offset, tokenIndex: Int): TokenTap? {
    val anchor = tokenTapRect(model, layout, origin, tokenIndex) ?: return null
    return TokenTap(tokenIndex, anchor)
}

/** The root rectangle of one token, or null when the layout does not cover it. */
private fun tokenTapRect(model: TokenTextModel, layout: TextLayoutResult?, origin: Offset, tokenIndex: Int): Rect? {
    val result = layout ?: return null
    val token = model.tokens.firstOrNull { it.tokenIndex == tokenIndex } ?: return null
    if (token.start >= result.layoutInput.text.length) return null
    val box = result.getBoundingBox(token.start)
    return Rect(origin + box.topLeft, box.size)
}

/** Maps taps and long-presses to links and words, then reports them with their screen anchor. */
private suspend fun PointerInputScope.detectTokenGestures(
    model: TokenTextModel,
    layout: () -> TextLayoutResult?,
    origin: () -> Offset,
    actions: () -> TokenTextActions,
    haptics: HapticFeedback
) {
    fun anchorFor(tokenIndex: Int): Rect? = tokenTapRect(model, layout(), origin(), tokenIndex)

    fun targetAt(position: Offset): ReaderTapTarget? {
        val result = layout() ?: return null
        return resolveTapTarget(model, result.getOffsetForPosition(position))
    }

    detectTapGestures(
        onTap = { position ->
            when (val target = targetAt(position)) {
                is ReaderTapTarget.LinkTarget -> actions().onLinkTap?.invoke(target.url)
                is ReaderTapTarget.TokenTarget -> {
                    val anchor = anchorFor(target.tokenIndex)
                    if (anchor != null) actions().onTokenTap?.invoke(TokenTap(target.tokenIndex, anchor))
                }
                null -> Unit
            }
        },
        onLongPress = { position ->
            val target = targetAt(position)
            if (target is ReaderTapTarget.TokenTarget) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                val anchor = anchorFor(target.tokenIndex)
                if (anchor != null) actions().onTokenLongPress?.invoke(TokenTap(target.tokenIndex, anchor))
            }
        }
    )
}

/** One quiet copy control per link, shown as a check mark right after copying. */
@Composable
private fun copyInlineContent(
    model: TokenTextModel,
    copiedUrl: String?,
    onCopyLink: ((String) -> Unit)?
): Map<String, InlineTextContent> {
    if (model.links.none { it.hasCopy }) return emptyMap()
    val placeholder = Placeholder(
        width = 24.sp,
        height = 24.sp,
        placeholderVerticalAlign = PlaceholderVerticalAlign.Center
    )
    return model.links.mapIndexedNotNull { index, link ->
        if (!link.hasCopy) {
            null
        } else {
            copyContentId(index) to InlineTextContent(placeholder) {
                CopyLinkControl(copied = link.url == copiedUrl, onClick = { onCopyLink?.invoke(link.url) })
            }
        }
    }.toMap()
}

@Composable
private fun CopyLinkControl(copied: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tint = if (copied) colors.primary else colors.onSurfaceVariant
    val description = stringResource(R.string.reader_copy_link)
    Box(
        modifier = Modifier
            .size(24.dp)
            .clip(RoundedCornerShape(4.dp))
            .clickable(onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        if (copied) {
            CheckGlyph(modifier = Modifier.size(10.dp), tint = tint)
        } else {
            CopyGlyph(modifier = Modifier.size(9.dp), tint = tint)
        }
    }
}

/** Draws every underline run, following each line the run wraps onto. */
private fun DrawScope.drawUnderlines(
    layout: TextLayoutResult,
    underlines: List<UnderlineSpan>,
    palette: ReaderPalette
) {
    if (underlines.isEmpty() || layout.lineCount == 0) return
    for (underline in underlines) drawUnderline(layout, underline, palette)
}

private fun DrawScope.drawUnderline(layout: TextLayoutResult, underline: UnderlineSpan, palette: ReaderPalette) {
    val length = layout.layoutInput.text.length
    if (length == 0 || underline.end <= underline.start) return
    val start = underline.start.coerceIn(0, length - 1)
    val end = underline.end.coerceIn(start + 1, length)
    val solid = underline.style == UnderlineStyle.SOLID_PHRASE
    val color = when (underline.style) {
        UnderlineStyle.DOTTED_DIFFICULT -> palette.underlineDifficult
        UnderlineStyle.SOLID_PHRASE -> palette.underlinePhrase
        UnderlineStyle.DOTTED_VOCAB -> palette.underlineVocab
    }
    val effect = if (solid) null else PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 1.5.dp.toPx()))
    val stroke = 1.dp.toPx()
    val startLine = layout.getLineForOffset(start)
    val endLine = layout.getLineForOffset(end - 1)
    for (line in startLine..endLine) {
        val left = if (line == startLine) layout.getBoundingBox(start).left else layout.getLineLeft(line)
        val right = if (line == endLine) layout.getBoundingBox(end - 1).right else layout.getLineRight(line)
        if (right <= left) continue
        val y = layout.getLineBaseline(line) + UNDERLINE_OFFSET_DP.dp.toPx()
        drawLine(
            color = color,
            start = Offset(left, y),
            end = Offset(right, y),
            strokeWidth = stroke,
            pathEffect = effect
        )
    }
}

private const val UNDERLINE_OFFSET_DP = 2

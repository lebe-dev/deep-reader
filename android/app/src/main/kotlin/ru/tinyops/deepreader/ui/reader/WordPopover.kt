@file:Suppress("LongParameterList")

package ru.tinyops.deepreader.ui.reader

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.model.PhraseType
import ru.tinyops.deepreader.core.reader.PopoverContent

/** The floating translation card shown for a tapped word or phrase. */
@Composable
internal fun WordPopover(
    popover: ReaderPopover,
    anchor: Rect,
    origin: Offset,
    online: Boolean,
    languageTag: String,
    modifier: Modifier = Modifier,
    localMode: Boolean = false,
    hasActiveLocalProvider: Boolean = true
) {
    val providerHint = providerHintVisible(localMode, hasActiveLocalProvider)
    ReaderAnchoredCard(
        anchor = anchor,
        origin = origin,
        maxWidth = POPOVER_MAX_WIDTH,
        paneTitle = stringResource(R.string.reader_popover_label),
        requestFocus = true,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        when (val content = popover.content) {
            is PopoverContent.Phrase -> PhrasePopoverContent(content, online, languageTag, providerHint)
            is PopoverContent.Word -> WordPopoverContent(content, online, languageTag, providerHint)
        }
    }
}

/** Standalone installs without a provider explain why a saved term stays untranslated. */
internal fun providerHintVisible(localMode: Boolean, hasActiveLocalProvider: Boolean): Boolean =
    localMode && !hasActiveLocalProvider

@Composable
private fun PhrasePopoverContent(
    content: PopoverContent.Phrase,
    online: Boolean,
    languageTag: String,
    providerHint: Boolean
) {
    Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (content.phraseType.isNotBlank()) {
            PopoverBadge(text = phraseTypeLabel(content.phraseType), tinted = true)
        }
        Text(
            text = content.original,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold
        )
        TranslationLine(content.translationOrDefinition, online, languageTag, providerHint)
        if (content.fromVocab) {
            PopoverBadge(text = stringResource(R.string.reader_popover_my_words))
            SeenCount(content.seenCount)
        }
    }
}

@Composable
private fun WordPopoverContent(
    content: PopoverContent.Word,
    online: Boolean,
    languageTag: String,
    providerHint: Boolean
) {
    Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = content.original,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (content.cefrLevel.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                PopoverBadge(text = content.cefrLevel)
            }
        }
        if (content.lemma.isNotBlank() && content.lemma != content.original) {
            Text(
                text = content.lemma,
                style = MaterialTheme.typography.labelMedium,
                fontStyle = FontStyle.Italic,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        TranslationLine(content.translation, online, languageTag, providerHint)
        if (content.fromGlossary) {
            PopoverBadge(text = stringResource(R.string.reader_popover_glossary), tinted = true)
        }
        if (content.fromVocab) {
            PopoverBadge(text = stringResource(R.string.reader_popover_my_words))
            SeenCount(content.seenCount)
        }
    }
}

/** The translation, or the pending copy that says what is happening next. */
@Composable
private fun TranslationLine(translation: String, online: Boolean, languageTag: String, providerHint: Boolean) {
    if (translation.isNotBlank()) {
        Text(
            text = localizedText(translation, languageTag),
            style = MaterialTheme.typography.bodyMedium
        )
    } else {
        val label = when {
            providerHint -> stringResource(R.string.reader_popover_provider_hint)
            online -> stringResource(R.string.reader_popover_translating)
            else -> stringResource(R.string.reader_popover_offline_pending)
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontStyle = FontStyle.Italic,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SeenCount(count: Int?) {
    if (count == null || count <= 0) return
    Text(
        text = pluralStringResource(R.plurals.reader_popover_seen, count, count),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** A small tag for the level, the phrase type, or the entry's origin. */
@Composable
private fun PopoverBadge(text: String, tinted: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = if (tinted) colors.tertiaryContainer else colors.secondaryContainer,
        contentColor = if (tinted) colors.onTertiaryContainer else colors.onSecondaryContainer
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

/**
 * Places a card just below the anchor, or above it when the bottom edge is
 * close, clamped to the viewport width.
 *
 * [anchor] and [origin] are root coordinates of the token and of the overlay
 * host; the difference is where the card lands inside the host.
 */
@Composable
internal fun ReaderAnchoredCard(
    anchor: Rect,
    origin: Offset,
    maxWidth: Dp,
    modifier: Modifier = Modifier,
    paneTitle: String? = null,
    requestFocus: Boolean = false,
    content: @Composable () -> Unit
) {
    var cardSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(requestFocus, anchor) {
        if (requestFocus) runCatching { focusRequester.requestFocus() }
    }
    val focusModifier = if (requestFocus) {
        Modifier.focusRequester(focusRequester).focusable()
    } else {
        Modifier
    }
    val semanticsModifier = if (paneTitle != null) {
        Modifier.semantics {
            this.paneTitle = paneTitle
            isTraversalGroup = true
        }
    } else {
        Modifier
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val margin = with(density) { CARD_MARGIN.roundToPx() }
        val viewportWidth = constraints.maxWidth
        val viewportHeight = constraints.maxHeight
        val maxCardWidth = with(density) { maxWidth.roundToPx() }
        val cardWidth = cardSize.width.takeIf { it > 0 }?.coerceAtMost(maxCardWidth) ?: maxCardWidth
        val rawX = anchor.left.roundToInt() - origin.x.roundToInt()
        val x = rawX.coerceIn(margin, (viewportWidth - cardWidth - margin).coerceAtLeast(margin))
        val below = anchor.bottom.roundToInt() - origin.y.roundToInt() + margin
        val above = anchor.top.roundToInt() - origin.y.roundToInt() - margin - cardSize.height
        val maxY = (viewportHeight - cardSize.height - margin).coerceAtLeast(margin)
        val fitsBelow = below + cardSize.height <= viewportHeight - margin
        val y = (if (fitsBelow || above < margin) below else above).coerceIn(margin, maxY)

        Surface(
            modifier = modifier
                .then(focusModifier)
                .then(semanticsModifier)
                .offset { IntOffset(x, y) }
                .width(maxWidth)
                .onSizeChanged { cardSize = it },
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp,
            shadowElevation = 8.dp,
            content = content
        )
    }
}

/** The short label of a phrase type. */
@Composable
internal fun phraseTypeLabel(type: String): String = when (type) {
    PhraseType.IDIOM -> stringResource(R.string.reader_phrase_type_idiom)
    PhraseType.PHRASAL_VERB -> stringResource(R.string.reader_phrase_type_phrasal_verb)
    PhraseType.TERM -> stringResource(R.string.reader_phrase_type_term)
    else -> type
}

private val POPOVER_MAX_WIDTH = 288.dp
private val CARD_MARGIN = 8.dp

package ru.tinyops.deepreader.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.library.readingProgressPercent
import ru.tinyops.deepreader.ui.theme.LocalReducedMotion
import ru.tinyops.deepreader.ui.theme.motionPolicy

/**
 * Percentage the reader left off at, or null while the resume control is not
 * worth showing.
 *
 * The control appears once the viewport falls [RESUME_MIN_PERCENT] points behind
 * the furthest position reached, so a small scroll back keeps the top bar calm.
 */
internal fun readerResumePercent(anchor: Int, current: Int, tokenCount: Int): Int? {
    if (anchor <= 0 || tokenCount <= 0) return null
    val reached = readingProgressPercent(anchor, tokenCount)
    val behind = reached - readingProgressPercent(current, tokenCount)
    return if (behind >= RESUME_MIN_PERCENT) reached else null
}

/** Whether the list has scrolled far enough past its top to offer a way back. */
internal fun readerScrolledPastTop(firstVisibleIndex: Int, firstVisibleOffset: Int, thresholdPx: Int): Boolean =
    firstVisibleIndex > 0 || firstVisibleOffset > thresholdPx

/** Compact top-bar control that jumps back to the position reading stopped at. */
@Composable
internal fun ReaderResumeButton(percent: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.reader_resume_reading, percent)
    val shape = CircleShape
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(shape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .clip(shape)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ResumeGlyph(modifier = Modifier.size(10.dp), tint = MaterialTheme.colorScheme.primary)
            Text(
                text = stringResource(R.string.reader_resume_percent, percent),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Small floating control that returns the article to its first block. */
@Composable
internal fun ReaderBackToTopButton(visible: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.reader_back_to_top)
    val animated = motionPolicy(LocalReducedMotion.current).expandAnimations
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = if (animated) fadeIn() + scaleIn(initialScale = 0.85f) else EnterTransition.None,
        exit = if (animated) fadeOut() + scaleOut(targetScale = 0.85f) else ExitTransition.None
    ) {
        SmallFloatingActionButton(
            onClick = onClick,
            modifier = Modifier.semantics { contentDescription = description },
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
        ) {
            ArrowUpGlyph(modifier = Modifier.size(16.dp))
        }
    }
}

/** Points of progress the viewport must fall behind to offer the resume jump. */
internal const val RESUME_MIN_PERCENT = 3

/** Scroll distance past the top of the article that reveals the back-to-top control. */
internal const val BACK_TO_TOP_THRESHOLD_DP = 200

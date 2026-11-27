package ru.tinyops.deepreader.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.model.MarkdownBudget

/** How loudly the markdown.new budget banner should speak. */
enum class MarkdownBudgetLevel {
    /** Nothing to show: the budget is disabled, unlimited, or comfortably above the threshold. */
    HIDDEN,

    /** Remaining conversions are at or below the warn threshold. */
    WARNING,

    /** No conversions are left. */
    EXHAUSTED
}

/**
 * Resolved markdown.new budget state for the banner and the add sheet.
 *
 * [enabled] reports whether the server applies a daily quota at all. A threshold
 * of 0 keeps the quota active for the sheet but turns the banner off.
 */
data class MarkdownBudgetStatus(
    val level: MarkdownBudgetLevel,
    val enabled: Boolean,
    val remaining: Int,
    val unitsRemaining: Int,
    val dailyLimit: Int
)

/** Applies the warn threshold to the last synced budget snapshot. */
fun markdownBudgetStatus(budget: MarkdownBudget?, threshold: Int): MarkdownBudgetStatus {
    val remaining = budget?.articlesRemaining ?: 0
    val unitsRemaining = budget?.unitsRemaining ?: 0
    val dailyLimit = budget?.dailyLimit ?: 0
    val enabled = budget != null && budget.enabled && dailyLimit > 0
    val level = when {
        !enabled || threshold <= 0 -> MarkdownBudgetLevel.HIDDEN
        remaining <= 0 -> MarkdownBudgetLevel.EXHAUSTED
        remaining <= threshold -> MarkdownBudgetLevel.WARNING
        else -> MarkdownBudgetLevel.HIDDEN
    }
    return MarkdownBudgetStatus(
        level = level,
        enabled = enabled,
        remaining = remaining,
        unitsRemaining = unitsRemaining,
        dailyLimit = dailyLimit
    )
}

/**
 * Prominent banner for a low or exhausted markdown.new daily quota.
 *
 * The warning uses the theme tertiary container and the exhausted state uses the
 * error container, so every palette keeps a readable contrast pair. [onDismiss]
 * is null when the caller does not allow hiding the banner.
 */
@Composable
fun MarkdownBudgetBanner(status: MarkdownBudgetStatus, modifier: Modifier = Modifier, onDismiss: (() -> Unit)? = null) {
    if (status.level == MarkdownBudgetLevel.HIDDEN) return
    val exhausted = status.level == MarkdownBudgetLevel.EXHAUSTED
    val container = if (exhausted) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.tertiaryContainer
    }
    val content = if (exhausted) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onTertiaryContainer
    }
    val message = if (exhausted) {
        stringResource(R.string.markdown_budget_exhausted, status.dailyLimit)
    } else {
        pluralStringResource(
            R.plurals.markdown_budget_remaining,
            status.remaining,
            status.remaining,
            status.unitsRemaining,
            status.dailyLimit
        )
    }
    val dismissLabel = stringResource(R.string.markdown_budget_dismiss)
    Row(
        modifier = modifier
            .background(color = container, shape = RoundedCornerShape(14.dp))
            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = message
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (exhausted) {
            WarningGlyph(color = content, modifier = Modifier.size(18.dp))
        } else {
            SparkleGlyph(color = content, modifier = Modifier.size(18.dp))
        }
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = content,
            modifier = Modifier.weight(1f)
        )
        if (onDismiss != null) {
            IconButton(onClick = onDismiss) {
                CloseGlyph(
                    color = content,
                    modifier = Modifier
                        .size(16.dp)
                        .semantics { contentDescription = dismissLabel }
                )
            }
        }
    }
}

@Composable
private fun WarningGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.1f
        val triangle = Path().apply {
            moveTo(size.width * 0.5f, size.height * 0.12f)
            lineTo(size.width * 0.94f, size.height * 0.86f)
            lineTo(size.width * 0.06f, size.height * 0.86f)
            close()
        }
        drawPath(triangle, color, style = Stroke(width = stroke))
        drawLine(
            color = color,
            start = Offset(size.width * 0.5f, size.height * 0.4f),
            end = Offset(size.width * 0.5f, size.height * 0.62f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawCircle(color, radius = stroke * 0.6f, center = Offset(size.width * 0.5f, size.height * 0.74f))
    }
}

@Composable
private fun SparkleGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        val outer = size.minDimension * 0.46f
        val inner = size.minDimension * 0.14f
        val spark = Path().apply {
            moveTo(center.x, center.y - outer)
            lineTo(center.x + inner, center.y - inner)
            lineTo(center.x + outer, center.y)
            lineTo(center.x + inner, center.y + inner)
            lineTo(center.x, center.y + outer)
            lineTo(center.x - inner, center.y + inner)
            lineTo(center.x - outer, center.y)
            lineTo(center.x - inner, center.y - inner)
            close()
        }
        drawPath(spark, color)
    }
}

@Composable
private fun CloseGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.12f
        drawLine(
            color = color,
            start = Offset(size.width * 0.2f, size.height * 0.2f),
            end = Offset(size.width * 0.8f, size.height * 0.8f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.8f, size.height * 0.2f),
            end = Offset(size.width * 0.2f, size.height * 0.8f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

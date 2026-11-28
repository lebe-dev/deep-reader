package ru.tinyops.deepreader.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R

/** Coverage below this fraction means part of the text was left untranslated. */
const val COVERAGE_WARN_THRESHOLD: Double = 0.9

/** Rendered form of an enrichment coverage fraction. */
data class CoverageDisplay(
    /** Rounded percentage in [0, 100]. */
    val percent: Int,
    /** True when coverage is below [COVERAGE_WARN_THRESHOLD]. */
    val low: Boolean
)

/**
 * Derives the badge display for a coverage fraction in [0, 1].
 *
 * A non-finite fraction (an older cached payload without the field) is treated
 * as fully enriched so legacy data never shows a spurious warning.
 */
fun coverageDisplay(coverage: Double): CoverageDisplay {
    if (!coverage.isFinite()) return CoverageDisplay(percent = 100, low = false)
    val clamped = coverage.coerceIn(0.0, 1.0)
    return CoverageDisplay(
        percent = Math.round(clamped * 100).toInt(),
        low = coverage < COVERAGE_WARN_THRESHOLD
    )
}

/**
 * Compact enrichment coverage badge shared by the library card and the reader
 * header. [showLabel] appends the word "enriched" for the reader header.
 */
@Composable
fun CoverageBadge(coverage: Double, modifier: Modifier = Modifier, showLabel: Boolean = false) {
    val display = coverageDisplay(coverage)
    val content = if (display.low) MaterialTheme.colorScheme.tertiaryContainer else Color.Transparent
    val contentColor = if (display.low) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val description = if (display.low) {
        stringResource(R.string.coverage_badge_low, display.percent)
    } else {
        stringResource(R.string.coverage_badge_full)
    }
    val label = stringResource(R.string.coverage_badge_label, display.percent)
    Row(
        modifier = modifier
            .background(color = content, shape = RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (display.low) {
            WarningGlyph(color = contentColor, modifier = Modifier.size(12.dp))
        } else {
            SparkleGlyph(color = contentColor, modifier = Modifier.size(12.dp))
        }
        Text(
            text = if (showLabel) label else stringResource(R.string.coverage_badge_percent, display.percent),
            style = MaterialTheme.typography.labelSmall,
            color = contentColor
        )
    }
}

@Composable
private fun WarningGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.12f
        val triangle = Path().apply {
            moveTo(size.width * 0.5f, size.height * 0.12f)
            lineTo(size.width * 0.94f, size.height * 0.86f)
            lineTo(size.width * 0.06f, size.height * 0.86f)
            close()
        }
        drawPath(triangle, color, style = Stroke(width = stroke))
        drawLine(
            color = color,
            start = Offset(size.width * 0.5f, size.height * 0.42f),
            end = Offset(size.width * 0.5f, size.height * 0.64f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawCircle(color, radius = stroke * 0.7f, center = Offset(size.width * 0.5f, size.height * 0.74f))
    }
}

@Composable
private fun SparkleGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        val outer = size.minDimension * 0.46f
        val inner = size.minDimension * 0.15f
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

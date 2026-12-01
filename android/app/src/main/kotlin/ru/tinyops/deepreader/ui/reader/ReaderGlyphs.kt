@file:Suppress("TooManyFunctions")

package ru.tinyops.deepreader.ui.reader

import androidx.compose.foundation.Canvas
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke

// Reader chrome and controls are drawn from primitives, matching the rest of
// the app, so the reader needs no icon pack.

/** Back navigation arrow. */
@Composable
internal fun BackGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.1f
        val width = size.width
        val height = size.height
        drawLine(
            color = tint,
            start = Offset(width * 0.2f, height * 0.5f),
            end = Offset(width * 0.84f, height * 0.5f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(width * 0.2f, height * 0.5f),
            end = Offset(width * 0.46f, height * 0.24f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(width * 0.2f, height * 0.5f),
            end = Offset(width * 0.46f, height * 0.76f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** Fold chevron of a comment branch; it points right while the branch is folded. */
@Composable
internal fun ChevronGlyph(expanded: Boolean, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.11f
        val width = size.width
        val height = size.height
        if (expanded) {
            drawLine(
                color = tint,
                start = Offset(width * 0.28f, height * 0.38f),
                end = Offset(width * 0.5f, height * 0.62f),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
            drawLine(
                color = tint,
                start = Offset(width * 0.5f, height * 0.62f),
                end = Offset(width * 0.72f, height * 0.38f),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
        } else {
            drawLine(
                color = tint,
                start = Offset(width * 0.38f, height * 0.28f),
                end = Offset(width * 0.62f, height * 0.5f),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
            drawLine(
                color = tint,
                start = Offset(width * 0.62f, height * 0.5f),
                end = Offset(width * 0.38f, height * 0.72f),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
        }
    }
}

/** Two offset sheets: the copy control. */
@Composable
internal fun CopyGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.09f
        val width = size.width
        val height = size.height
        drawRoundRect(
            color = tint,
            topLeft = Offset(width * 0.08f, height * 0.04f),
            size = Size(width * 0.62f, height * 0.62f),
            cornerRadius = CornerRadius(width * 0.08f),
            style = Stroke(stroke)
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(width * 0.3f, height * 0.3f),
            size = Size(width * 0.62f, height * 0.62f),
            cornerRadius = CornerRadius(width * 0.08f),
            style = Stroke(stroke)
        )
    }
}

/** Dismiss: a cross. */
@Composable
internal fun CloseGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.11f
        val width = size.width
        val height = size.height
        val inset = 0.26f
        drawLine(
            color = tint,
            start = Offset(width * inset, height * inset),
            end = Offset(width * (1f - inset), height * (1f - inset)),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(width * (1f - inset), height * inset),
            end = Offset(width * inset, height * (1f - inset)),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** Vertical ellipsis: the article options menu. */
@Composable
internal fun EllipsisGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val radius = size.minDimension * 0.09f
        repeat(3) { row ->
            drawCircle(
                color = tint,
                radius = radius,
                center = Offset(size.width * 0.5f, size.height * (0.25f + row * 0.25f))
            )
        }
    }
}

/** Theme switcher: a half-filled contrast circle. */
@Composable
internal fun ThemeGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.09f
        val diameter = size.minDimension - stroke
        val inset = stroke * 0.5f
        drawCircle(
            color = tint,
            radius = diameter * 0.5f,
            center = Offset(size.width * 0.5f, size.height * 0.5f),
            style = Stroke(stroke)
        )
        drawArc(
            color = tint,
            startAngle = -90f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = Offset(inset, inset),
            size = Size(diameter, diameter)
        )
    }
}

/** Selection checkmark for active menu items. */
@Composable
internal fun CheckGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.11f
        val width = size.width
        val height = size.height
        drawLine(
            color = tint,
            start = Offset(width * 0.2f, height * 0.52f),
            end = Offset(width * 0.42f, height * 0.74f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(width * 0.42f, height * 0.74f),
            end = Offset(width * 0.82f, height * 0.28f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** The public page of a published article. */
@Composable
internal fun GlobeGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.09f
        val radius = size.minDimension * 0.42f
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        drawCircle(tint, radius = radius, center = center, style = Stroke(stroke))
        drawLine(
            color = tint,
            start = Offset(center.x - radius, center.y),
            end = Offset(center.x + radius, center.y),
            strokeWidth = stroke
        )
        drawOval(
            color = tint,
            topLeft = Offset(center.x - radius * 0.45f, center.y - radius),
            size = Size(radius * 0.9f, radius * 2f),
            style = Stroke(stroke)
        )
    }
}

/** The source link marker: leaving the article for its original page. */
@Composable
internal fun ExternalGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.11f
        val width = size.width
        val height = size.height
        drawLine(
            color = tint,
            start = Offset(width * 0.24f, height * 0.76f),
            end = Offset(width * 0.76f, height * 0.24f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(width * 0.46f, height * 0.24f),
            end = Offset(width * 0.76f, height * 0.24f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(width * 0.76f, height * 0.24f),
            end = Offset(width * 0.76f, height * 0.54f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** An image that could not be loaded. */
@Composable
internal fun ImagePlaceholderGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.05f
        drawRect(
            color = tint,
            topLeft = Offset(size.width * 0.1f, size.height * 0.2f),
            size = Size(size.width * 0.8f, size.height * 0.6f),
            style = Stroke(stroke, join = StrokeJoin.Round)
        )
        drawCircle(
            color = tint,
            radius = size.minDimension * 0.07f,
            center = Offset(size.width * 0.3f, size.height * 0.36f)
        )
        drawLine(
            color = tint,
            start = Offset(size.width * 0.16f, size.height * 0.74f),
            end = Offset(size.width * 0.42f, size.height * 0.46f),
            strokeWidth = stroke
        )
        drawLine(
            color = tint,
            start = Offset(size.width * 0.42f, size.height * 0.46f),
            end = Offset(size.width * 0.84f, size.height * 0.74f),
            strokeWidth = stroke
        )
    }
}

/** An image that cannot be shown, crossed out. */
@Composable
internal fun ImageOffGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.07f
        drawRoundRect(
            color = tint,
            topLeft = Offset(size.width * 0.12f, size.height * 0.2f),
            size = Size(size.width * 0.76f, size.height * 0.6f),
            cornerRadius = CornerRadius(size.minDimension * 0.08f),
            style = Stroke(stroke, join = StrokeJoin.Round)
        )
        drawLine(
            color = tint,
            start = Offset(size.width * 0.18f, size.height * 0.84f),
            end = Offset(size.width * 0.82f, size.height * 0.16f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** Speech bubble icon for opening the article Q&A sheet. */
@Composable
internal fun ChatGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.1f
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.16f, h * 0.24f)
            lineTo(w * 0.84f, h * 0.24f)
            lineTo(w * 0.84f, h * 0.68f)
            lineTo(w * 0.42f, h * 0.68f)
            lineTo(w * 0.22f, h * 0.84f)
            lineTo(w * 0.22f, h * 0.68f)
            lineTo(w * 0.16f, h * 0.68f)
            close()
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

/** Upward arrow: sending a question, or returning to the top of the article. */
@Composable
internal fun ArrowUpGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.11f
        val w = size.width
        val h = size.height
        drawLine(
            color = tint,
            start = Offset(w * 0.5f, h * 0.8f),
            end = Offset(w * 0.5f, h * 0.2f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.24f, h * 0.46f),
            end = Offset(w * 0.5f, h * 0.2f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.76f, h * 0.46f),
            end = Offset(w * 0.5f, h * 0.2f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** Downward arrow onto a line: jumping into the text at the saved position. */
@Composable
internal fun ResumeGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.13f
        val w = size.width
        val h = size.height
        drawLine(
            color = tint,
            start = Offset(w * 0.5f, h * 0.16f),
            end = Offset(w * 0.5f, h * 0.68f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.26f, h * 0.46f),
            end = Offset(w * 0.5f, h * 0.7f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.74f, h * 0.46f),
            end = Offset(w * 0.5f, h * 0.7f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.22f, h * 0.88f),
            end = Offset(w * 0.78f, h * 0.88f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** Filled square icon for stopping an active stream. */
@Composable
internal fun StopGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val side = size.minDimension * 0.5f
        val offset = (size.minDimension - side) / 2f
        drawRoundRect(
            color = tint,
            topLeft = Offset(offset, offset),
            size = Size(side, side),
            cornerRadius = CornerRadius(size.minDimension * 0.08f)
        )
    }
}

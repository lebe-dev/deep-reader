package ru.tinyops.deepreader.ui.library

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

// Library glyphs are drawn from primitives, matching the navigation glyphs, so
// the app does not depend on an icon pack.

@Composable
internal fun PlusGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.12f
        drawLine(
            color = color,
            start = Offset(size.width * 0.5f, size.height * 0.18f),
            end = Offset(size.width * 0.5f, size.height * 0.82f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.18f, size.height * 0.5f),
            end = Offset(size.width * 0.82f, size.height * 0.5f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
internal fun ChevronDownGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.12f
        val middle = Offset(size.width * 0.5f, size.height * 0.66f)
        drawLine(
            color = color,
            start = Offset(size.width * 0.18f, size.height * 0.36f),
            end = middle,
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = middle,
            end = Offset(size.width * 0.82f, size.height * 0.36f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
internal fun GlobeGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.1f
        val radius = size.minDimension * 0.4f
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        drawCircle(color = color, radius = radius, center = center, style = Stroke(stroke))
        drawLine(
            color = color,
            start = Offset(center.x - radius, center.y),
            end = Offset(center.x + radius, center.y),
            strokeWidth = stroke
        )
        drawOval(
            color = color,
            topLeft = Offset(center.x - radius * 0.5f, center.y - radius),
            size = Size(radius, radius * 2f),
            style = Stroke(stroke)
        )
    }
}

@Composable
internal fun ExternalLinkGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.11f
        val box = Path().apply {
            moveTo(size.width * 0.12f, size.height * 0.34f)
            lineTo(size.width * 0.12f, size.height * 0.88f)
            lineTo(size.width * 0.66f, size.height * 0.88f)
            lineTo(size.width * 0.66f, size.height * 0.7f)
        }
        drawPath(box, color, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawLine(
            color = color,
            start = Offset(size.width * 0.46f, size.height * 0.54f),
            end = Offset(size.width * 0.9f, size.height * 0.1f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.62f, size.height * 0.1f),
            end = Offset(size.width * 0.9f, size.height * 0.1f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.9f, size.height * 0.1f),
            end = Offset(size.width * 0.9f, size.height * 0.38f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
internal fun MoreVerticalGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val radius = size.minDimension * 0.09f
        repeat(3) { index ->
            drawCircle(
                color = color,
                radius = radius,
                center = Offset(size.width * 0.5f, size.height * (0.22f + index * 0.28f))
            )
        }
    }
}

@Composable
internal fun PinGlyph(
    modifier: Modifier = Modifier,
    color: Color = LocalContentColor.current,
    filled: Boolean = false
) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.1f
        val head = Offset(size.width * 0.5f, size.height * 0.34f)
        val radius = size.minDimension * 0.2f
        if (filled) {
            drawCircle(color = color, radius = radius, center = head)
        } else {
            drawCircle(color = color, radius = radius, center = head, style = Stroke(stroke))
        }
        drawLine(
            color = color,
            start = Offset(size.width * 0.28f, size.height * 0.56f),
            end = Offset(size.width * 0.72f, size.height * 0.56f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.5f, size.height * 0.56f),
            end = Offset(size.width * 0.5f, size.height * 0.9f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
internal fun RefreshGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.1f
        val inset = size.minDimension * 0.18f
        val diameter = size.minDimension - inset * 2f
        val radius = diameter * 0.5f
        drawArc(
            color = color,
            startAngle = 45f,
            sweepAngle = 270f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = Size(diameter, diameter),
            style = Stroke(stroke, cap = StrokeCap.Round)
        )
        // Tip sits at 315 degrees (-45 degrees), matching the clockwise end of the arc.
        val diag = radius * 0.7071f
        val tipX = size.width * 0.5f + diag
        val tipY = size.height * 0.5f - diag
        val wing = size.minDimension * 0.2f
        val arrow = Path().apply {
            moveTo(tipX - wing, tipY)
            lineTo(tipX, tipY)
            lineTo(tipX, tipY - wing)
        }
        drawPath(
            path = arrow,
            color = color,
            style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
internal fun TrashGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.1f
        drawLine(
            color = color,
            start = Offset(size.width * 0.14f, size.height * 0.24f),
            end = Offset(size.width * 0.86f, size.height * 0.24f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.38f, size.height * 0.24f),
            end = Offset(size.width * 0.38f, size.height * 0.1f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.62f, size.height * 0.24f),
            end = Offset(size.width * 0.62f, size.height * 0.1f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        val can = Path().apply {
            moveTo(size.width * 0.22f, size.height * 0.24f)
            lineTo(size.width * 0.28f, size.height * 0.9f)
            lineTo(size.width * 0.72f, size.height * 0.9f)
            lineTo(size.width * 0.78f, size.height * 0.24f)
        }
        drawPath(can, color, style = Stroke(width = stroke, join = StrokeJoin.Round))
        repeat(2) { index ->
            val x = size.width * (0.42f + index * 0.16f)
            drawLine(
                color = color,
                start = Offset(x, size.height * 0.4f),
                end = Offset(x, size.height * 0.74f),
                strokeWidth = stroke * 0.8f,
                cap = StrokeCap.Round
            )
        }
    }
}

/** Headphones with two ear cups: a transcribed audio article. */
@Composable
internal fun HeadphonesGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.1f
        val inset = size.minDimension * 0.16f
        drawArc(
            color = color,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = Size(size.width - inset * 2f, size.height - inset * 2f),
            style = Stroke(stroke, cap = StrokeCap.Round)
        )
        val cupStroke = stroke * 1.8f
        drawLine(
            color = color,
            start = Offset(inset, size.height * 0.5f),
            end = Offset(inset, size.height * 0.72f),
            strokeWidth = cupStroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(size.width - inset, size.height * 0.5f),
            end = Offset(size.width - inset, size.height * 0.72f),
            strokeWidth = cupStroke,
            cap = StrokeCap.Round
        )
    }
}

/** A video frame with a play triangle: adds a YouTube video. */
@Composable
internal fun VideoPlayGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.09f
        drawRoundRect(
            color = color,
            topLeft = Offset(size.width * 0.08f, size.height * 0.16f),
            size = Size(size.width * 0.84f, size.height * 0.68f),
            cornerRadius = CornerRadius(size.minDimension * 0.18f),
            style = Stroke(stroke)
        )
        val triangle = Path().apply {
            moveTo(size.width * 0.42f, size.height * 0.34f)
            lineTo(size.width * 0.68f, size.height * 0.5f)
            lineTo(size.width * 0.42f, size.height * 0.66f)
            close()
        }
        drawPath(triangle, color)
    }
}

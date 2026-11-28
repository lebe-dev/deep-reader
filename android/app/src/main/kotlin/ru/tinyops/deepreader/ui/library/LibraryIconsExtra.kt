package ru.tinyops.deepreader.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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
internal fun MessagesGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.09f
        val bubble = Path().apply {
            moveTo(size.width * 0.12f, size.height * 0.18f)
            lineTo(size.width * 0.88f, size.height * 0.18f)
            lineTo(size.width * 0.88f, size.height * 0.66f)
            lineTo(size.width * 0.44f, size.height * 0.66f)
            lineTo(size.width * 0.28f, size.height * 0.84f)
            lineTo(size.width * 0.28f, size.height * 0.66f)
            lineTo(size.width * 0.12f, size.height * 0.66f)
            close()
        }
        drawPath(bubble, color, style = Stroke(width = stroke, join = StrokeJoin.Round))
        repeat(3) { index ->
            val x = size.width * (0.3f + index * 0.2f)
            drawCircle(color, radius = stroke * 0.8f, center = Offset(x, size.height * 0.4f))
        }
    }
}

@Composable
internal fun FileTextGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.09f
        val page = Path().apply {
            moveTo(size.width * 0.2f, size.height * 0.1f)
            lineTo(size.width * 0.62f, size.height * 0.1f)
            lineTo(size.width * 0.8f, size.height * 0.3f)
            lineTo(size.width * 0.8f, size.height * 0.9f)
            lineTo(size.width * 0.2f, size.height * 0.9f)
            close()
        }
        drawPath(page, color, style = Stroke(width = stroke, join = StrokeJoin.Round))
        repeat(3) { index ->
            val y = size.height * (0.42f + index * 0.16f)
            drawLine(
                color = color,
                start = Offset(size.width * 0.32f, y),
                end = Offset(size.width * 0.68f, y),
                strokeWidth = stroke * 0.8f,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
internal fun WifiOffGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.1f
        repeat(3) { index ->
            val inset = size.minDimension * (0.1f + index * 0.16f)
            drawArc(
                color = color,
                startAngle = 215f,
                sweepAngle = 110f,
                useCenter = false,
                topLeft = Offset(inset, inset * 0.6f),
                size = Size(size.width - inset * 2f, size.height - inset),
                style = Stroke(stroke, cap = StrokeCap.Round)
            )
        }
        drawCircle(color, radius = stroke * 0.8f, center = Offset(size.width * 0.5f, size.height * 0.86f))
        drawLine(
            color = color,
            start = Offset(size.width * 0.12f, size.height * 0.12f),
            end = Offset(size.width * 0.88f, size.height * 0.88f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
internal fun CheckGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.12f
        drawLine(
            color = color,
            start = Offset(size.width * 0.16f, size.height * 0.54f),
            end = Offset(size.width * 0.42f, size.height * 0.78f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.42f, size.height * 0.78f),
            end = Offset(size.width * 0.84f, size.height * 0.24f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
internal fun CircleGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        drawCircle(
            color = color,
            radius = size.minDimension * 0.32f,
            center = Offset(size.width * 0.5f, size.height * 0.5f),
            style = Stroke(size.minDimension * 0.1f)
        )
    }
}

@Composable
internal fun BookGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.08f
        val pages = Path().apply {
            moveTo(size.width * 0.5f, size.height * 0.24f)
            cubicTo(
                size.width * 0.4f,
                size.height * 0.12f,
                size.width * 0.22f,
                size.height * 0.14f,
                size.width * 0.1f,
                size.height * 0.2f
            )
            lineTo(size.width * 0.1f, size.height * 0.8f)
            cubicTo(
                size.width * 0.22f,
                size.height * 0.74f,
                size.width * 0.4f,
                size.height * 0.72f,
                size.width * 0.5f,
                size.height * 0.84f
            )
            cubicTo(
                size.width * 0.6f,
                size.height * 0.72f,
                size.width * 0.78f,
                size.height * 0.74f,
                size.width * 0.9f,
                size.height * 0.8f
            )
            lineTo(size.width * 0.9f, size.height * 0.2f)
            cubicTo(
                size.width * 0.78f,
                size.height * 0.14f,
                size.width * 0.6f,
                size.height * 0.12f,
                size.width * 0.5f,
                size.height * 0.24f
            )
        }
        drawPath(pages, color, style = Stroke(width = stroke, join = StrokeJoin.Round))
    }
}

@Composable
internal fun CopyGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.09f
        drawRect(
            color = color,
            topLeft = Offset(size.width * 0.3f, size.height * 0.1f),
            size = Size(size.width * 0.6f, size.height * 0.6f),
            style = Stroke(stroke)
        )
        drawRect(
            color = color,
            topLeft = Offset(size.width * 0.1f, size.height * 0.3f),
            size = Size(size.width * 0.6f, size.height * 0.6f),
            style = Stroke(stroke)
        )
    }
}

@Composable
internal fun CloseGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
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

/** A cloud with a slash: the body is only on the server. */
@Composable
internal fun CloudOffGlyph(modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.08f
        val cloud = Path().apply {
            moveTo(size.width * 0.28f, size.height * 0.76f)
            lineTo(size.width * 0.78f, size.height * 0.76f)
            cubicTo(
                size.width * 0.94f,
                size.height * 0.76f,
                size.width * 0.96f,
                size.height * 0.5f,
                size.width * 0.78f,
                size.height * 0.48f
            )
            cubicTo(
                size.width * 0.74f,
                size.height * 0.24f,
                size.width * 0.4f,
                size.height * 0.2f,
                size.width * 0.3f,
                size.height * 0.4f
            )
            cubicTo(
                size.width * 0.12f,
                size.height * 0.4f,
                size.width * 0.1f,
                size.height * 0.76f,
                size.width * 0.28f,
                size.height * 0.76f
            )
            close()
        }
        drawPath(cloud, color, style = Stroke(width = stroke, join = StrokeJoin.Round))
        drawLine(
            color = color,
            start = Offset(size.width * 0.14f, size.height * 0.14f),
            end = Offset(size.width * 0.86f, size.height * 0.86f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

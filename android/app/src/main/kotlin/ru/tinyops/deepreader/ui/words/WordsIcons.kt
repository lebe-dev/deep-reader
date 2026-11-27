package ru.tinyops.deepreader.ui.words

import androidx.compose.foundation.Canvas
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke

// Glyphs are drawn from primitives so the words screen needs no icon pack.

@Composable
internal fun SearchGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.09f
        val radius = size.minDimension * 0.31f
        val center = Offset(size.width * 0.43f, size.height * 0.43f)
        drawCircle(tint, radius = radius, center = center, style = Stroke(stroke))
        drawLine(
            color = tint,
            start = center + Offset(radius * 0.72f, radius * 0.72f),
            end = Offset(size.width * 0.86f, size.height * 0.86f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
internal fun ClearGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.1f
        drawLine(
            color = tint,
            start = Offset(size.width * 0.25f, size.height * 0.25f),
            end = Offset(size.width * 0.75f, size.height * 0.75f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(size.width * 0.75f, size.height * 0.25f),
            end = Offset(size.width * 0.25f, size.height * 0.75f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
internal fun SortGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.09f
        val left = size.width * 0.32f
        val right = size.width * 0.68f
        drawLine(
            color = tint,
            start = Offset(left, size.height * 0.2f),
            end = Offset(left, size.height * 0.8f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(left - size.width * 0.15f, size.height * 0.35f),
            end = Offset(left, size.height * 0.2f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(left + size.width * 0.15f, size.height * 0.35f),
            end = Offset(left, size.height * 0.2f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(right, size.height * 0.2f),
            end = Offset(right, size.height * 0.8f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(right - size.width * 0.15f, size.height * 0.65f),
            end = Offset(right, size.height * 0.8f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(right + size.width * 0.15f, size.height * 0.65f),
            end = Offset(right, size.height * 0.8f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
internal fun ChevronGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.12f
        val middle = Offset(size.width * 0.5f, size.height * 0.64f)
        drawLine(
            color = tint,
            start = Offset(size.width * 0.18f, size.height * 0.36f),
            end = middle,
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = middle,
            end = Offset(size.width * 0.82f, size.height * 0.36f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

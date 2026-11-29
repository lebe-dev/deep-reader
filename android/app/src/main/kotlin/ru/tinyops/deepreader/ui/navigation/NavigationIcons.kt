package ru.tinyops.deepreader.ui.navigation

import androidx.compose.foundation.Canvas
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.cos
import kotlin.math.sin

// Navigation glyphs are drawn from primitives so the app does not need an
// icon pack. Feature screens can still use any icon set they prefer.

/** The Deep Reader app mark: an open book. */
@Composable
fun AppMark(modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.primary) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.09f
        val width = size.width
        val height = size.height
        val pages = Path().apply {
            moveTo(width * 0.5f, height * 0.2f)
            cubicTo(width * 0.4f, height * 0.1f, width * 0.22f, height * 0.12f, width * 0.1f, height * 0.18f)
            lineTo(width * 0.1f, height * 0.82f)
            cubicTo(width * 0.22f, height * 0.76f, width * 0.4f, height * 0.74f, width * 0.5f, height * 0.86f)
            cubicTo(width * 0.6f, height * 0.74f, width * 0.78f, height * 0.76f, width * 0.9f, height * 0.82f)
            lineTo(width * 0.9f, height * 0.18f)
            cubicTo(width * 0.78f, height * 0.12f, width * 0.6f, height * 0.1f, width * 0.5f, height * 0.2f)
        }
        drawPath(pages, tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawLine(
            color = tint,
            start = Offset(width * 0.5f, height * 0.2f),
            end = Offset(width * 0.5f, height * 0.86f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** Library tab: a list of articles. */
@Composable
fun LibraryGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.09f
        val radius = stroke * 0.85f
        repeat(3) { row ->
            val y = size.height * (0.25f + row * 0.25f)
            drawCircle(tint, radius = radius, center = Offset(size.width * 0.16f, y))
            drawLine(
                color = tint,
                start = Offset(size.width * 0.32f, y),
                end = Offset(size.width * 0.88f, y),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
        }
    }
}

/** Words tab: a bookmark. */
@Composable
fun WordsGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.09f
        val width = size.width
        val height = size.height
        val bookmark = Path().apply {
            moveTo(width * 0.24f, height * 0.14f)
            lineTo(width * 0.76f, height * 0.14f)
            lineTo(width * 0.76f, height * 0.86f)
            lineTo(width * 0.5f, height * 0.66f)
            lineTo(width * 0.24f, height * 0.86f)
            close()
        }
        drawPath(bookmark, tint, style = Stroke(width = stroke, join = StrokeJoin.Round))
    }
}

/** Settings tab: a cog with teeth around a hub. */
@Composable
fun SettingsGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.08f
        val center = Offset(size.width / 2f, size.height / 2f)
        val tip = size.minDimension / 2f - stroke / 2f
        val root = tip * 0.72f
        val hub = tip * 0.34f
        val step = 2.0 * Math.PI / COG_TEETH

        fun polar(angle: Double, radius: Float): Offset = Offset(
            center.x + (cos(angle) * radius).toFloat(),
            center.y + (sin(angle) * radius).toFloat()
        )

        val outline = Path()
        repeat(COG_TEETH) { tooth ->
            val base = tooth * step
            val corner = polar(base + step * 0.18, root)
            if (tooth == 0) outline.moveTo(corner.x, corner.y) else outline.lineTo(corner.x, corner.y)
            listOf(
                polar(base + step * 0.28, tip),
                polar(base + step * 0.72, tip),
                polar(base + step * 0.82, root)
            ).forEach { point -> outline.lineTo(point.x, point.y) }
        }
        outline.close()
        drawPath(outline, tint, style = Stroke(width = stroke, join = StrokeJoin.Round))
        drawCircle(tint, radius = hub, center = center, style = Stroke(stroke))
    }
}

private const val COG_TEETH = 8

/** Theme switcher: a half-filled circle. */
@Composable
fun ThemeGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.09f
        val radius = size.minDimension / 2f - stroke
        val topLeft = Offset(center.x - radius, center.y - radius)
        drawCircle(tint, radius = radius, center = center, style = Stroke(stroke))
        drawArc(
            color = tint,
            startAngle = -90f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = topLeft,
            size = Size(radius * 2f, radius * 2f)
        )
    }
}

/** Back arrow used by detail pages. */
@Composable
fun BackGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.09f
        val width = size.width
        val height = size.height
        drawLine(
            color = tint,
            start = Offset(width * 0.2f, height * 0.5f),
            end = Offset(width * 0.82f, height * 0.5f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(width * 0.2f, height * 0.5f),
            end = Offset(width * 0.44f, height * 0.26f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(width * 0.2f, height * 0.5f),
            end = Offset(width * 0.44f, height * 0.74f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** Trailing marker of a row that opens another page. */
@Composable
fun ChevronGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.1f
        val width = size.width
        val height = size.height
        drawLine(
            color = tint,
            start = Offset(width * 0.36f, height * 0.22f),
            end = Offset(width * 0.64f, height * 0.5f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(width * 0.64f, height * 0.5f),
            end = Offset(width * 0.36f, height * 0.78f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** Trailing mark of the selected theme entry. */
@Composable
fun CheckGlyph(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.1f
        val width = size.width
        val height = size.height
        drawLine(
            color = tint,
            start = Offset(width * 0.16f, height * 0.54f),
            end = Offset(width * 0.42f, height * 0.78f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(width * 0.42f, height * 0.78f),
            end = Offset(width * 0.84f, height * 0.24f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@file:Suppress("MatchingDeclarationName")

package ru.tinyops.deepreader.ui.motioncues

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.tinyops.deepreader.ui.theme.DeepReaderPalette
import ru.tinyops.deepreader.ui.theme.ThemeVariant

/** Dual-tone fill and outer ring colors for peripheral motion cue dots. */
data class MotionCueDotColors(
    val fill: Color,
    val stroke: Color
)

/** Maps each app theme variant to high-contrast dual-tone dot colors. */
fun motionCueDotColors(theme: ThemeVariant): MotionCueDotColors = when (theme) {
    ThemeVariant.LIGHT -> MotionCueDotColors(
        fill = Color(DeepReaderPalette.LIGHT_ON_BACKGROUND),
        stroke = Color(DeepReaderPalette.LIGHT_BACKGROUND)
    )
    ThemeVariant.SEPIA -> MotionCueDotColors(
        fill = Color(DeepReaderPalette.SEPIA_ON_BACKGROUND),
        stroke = Color(DeepReaderPalette.SEPIA_SURFACE)
    )
    ThemeVariant.DARK -> MotionCueDotColors(
        fill = Color(DeepReaderPalette.DARK_ON_BACKGROUND),
        stroke = Color(DeepReaderPalette.DARK_BACKGROUND)
    )
    ThemeVariant.SKY_CASTLE -> MotionCueDotColors(
        fill = Color(DeepReaderPalette.SKY_CASTLE_ON_BACKGROUND),
        stroke = Color(DeepReaderPalette.SKY_CASTLE_BACKGROUND)
    )
}

/**
 * Non-touch-intercepting overlay rendering six peripheral edge dots synchronized to
 * vehicle motion. Intentionally ignores LocalReducedMotion.
 */
@Composable
fun VehicleMotionCuesOverlay(controller: MotionCuesController, theme: ThemeVariant, modifier: Modifier = Modifier) {
    val uiState by controller.uiState.collectAsStateWithLifecycle()
    val targetAlpha = if (uiState.visible) PEAK_ALPHA else 0f
    val fadeDurationMs = if (uiState.visible) FADE_IN_DURATION_MS else FADE_OUT_DURATION_MS
    val animatedAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = fadeDurationMs),
        label = "vehicleMotionCuesAlpha"
    )

    if (animatedAlpha <= 0f) {
        return
    }

    val colors = remember(theme) { motionCueDotColors(theme) }
    var frameTickNanos by remember { mutableLongStateOf(0L) }

    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { timestampNanos ->
                controller.advanceFrame(timestampNanos)
                frameTickNanos = timestampNanos
            }
        }
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars)
    ) {
        // Read inside draw scope so sensor/frame updates never trigger recomposition.
        @Suppress("UNUSED_EXPRESSION")
        frameTickNanos
        val offset = controller.readOffset()
        drawEdgeCueDots(
            colors = colors,
            baseAlpha = animatedAlpha,
            offsetX = offset.x,
            offsetY = offset.y
        )
    }
}

private fun DrawScope.drawEdgeCueDots(colors: MotionCueDotColors, baseAlpha: Float, offsetX: Float, offsetY: Float) {
    val topClearancePx = TOP_CLEARANCE.toPx()
    val bottomClearancePx = BOTTOM_CLEARANCE.toPx()
    val usableHeight = size.height - topClearancePx - bottomClearancePx
    if (usableHeight <= 0f) return

    val edgeInsetPx = EDGE_INSET.toPx()
    val maxHorizontalShiftPx = MAX_HORIZONTAL_OFFSET.toPx()
    val dotRadiusPx = DOT_RADIUS.toPx()
    val strokeWidthPx = DOT_STROKE_WIDTH.toPx()

    val spacing = usableHeight / DOTS_PER_COLUMN
    val fadeZone = spacing * EDGE_FADE_FRACTION
    val shiftX = offsetX * maxHorizontalShiftPx
    val shiftY = offsetY * spacing

    val leftX = edgeInsetPx + shiftX
    val rightX = size.width - edgeInsetPx + shiftX

    for (index in 0 until DOTS_PER_COLUMN) {
        val rawY = spacing * (index + 0.5f) + shiftY
        val wrappedY = positiveMod(rawY, usableHeight)
        val edgeDistance = minOf(wrappedY, usableHeight - wrappedY)
        val edgeAlphaFactor = smoothEdgeFade(edgeDistance, fadeZone)
        val dotAlpha = (baseAlpha * edgeAlphaFactor).coerceIn(0f, 1f)
        if (dotAlpha <= 0f) continue

        val centerY = topClearancePx + wrappedY
        drawDualToneDot(
            center = Offset(leftX, centerY),
            radius = dotRadiusPx,
            strokeWidth = strokeWidthPx,
            colors = colors,
            alpha = dotAlpha
        )
        drawDualToneDot(
            center = Offset(rightX, centerY),
            radius = dotRadiusPx,
            strokeWidth = strokeWidthPx,
            colors = colors,
            alpha = dotAlpha
        )
    }
}

private fun DrawScope.drawDualToneDot(
    center: Offset,
    radius: Float,
    strokeWidth: Float,
    colors: MotionCueDotColors,
    alpha: Float
) {
    drawCircle(
        color = colors.fill.copy(alpha = alpha),
        radius = radius,
        center = center
    )
    drawCircle(
        color = colors.stroke.copy(alpha = alpha),
        radius = radius,
        center = center,
        style = Stroke(width = strokeWidth)
    )
}

private fun positiveMod(value: Float, period: Float): Float {
    val result = value % period
    return if (result < 0f) result + period else result
}

private fun smoothEdgeFade(distance: Float, fadeZone: Float): Float {
    if (fadeZone <= 0f || distance >= fadeZone) return 1f
    val t = (distance / fadeZone).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private const val DOTS_PER_COLUMN = 3
private const val PEAK_ALPHA = 0.8f
private const val FADE_IN_DURATION_MS = 350
private const val FADE_OUT_DURATION_MS = 700
private const val EDGE_FADE_FRACTION = 0.25f

private val DOT_RADIUS = 4.25.dp
private val DOT_STROKE_WIDTH = 1.5.dp
private val EDGE_INSET = 12.dp
private val TOP_CLEARANCE = 32.dp
private val BOTTOM_CLEARANCE = 32.dp
private val MAX_HORIZONTAL_OFFSET = 20.dp

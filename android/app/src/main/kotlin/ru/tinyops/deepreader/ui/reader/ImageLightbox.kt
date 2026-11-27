package ru.tinyops.deepreader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import kotlin.math.abs
import ru.tinyops.deepreader.R

/** Full-screen viewer with pinch, double-tap, and pan. */
@Composable
internal fun ImageLightbox(image: ReaderImageTap?, onDismiss: () -> Unit) {
    if (image == null) return
    val label = image.alt.ifBlank { stringResource(R.string.reader_lightbox_label) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .semantics { paneTitle = label }
                .pointerInput(Unit) { detectTapGestures(onTap = { onDismiss() }) }
        ) {
            ZoomableImage(
                url = image.url,
                description = label,
                zoomInLabel = stringResource(R.string.reader_zoom_in),
                zoomOutLabel = stringResource(R.string.reader_zoom_out),
                resetLabel = stringResource(R.string.reader_zoom_reset)
            )
            CloseControl(onDismiss = onDismiss, modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding())
            if (image.alt.isNotBlank()) {
                Text(
                    text = image.alt,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(24.dp)
                )
            }
        }
    }
}

@Composable
private fun ZoomableImage(
    url: String,
    description: String,
    zoomInLabel: String,
    zoomOutLabel: String,
    resetLabel: String
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    fun applyScale(target: Float) {
        scale = target.coerceIn(MIN_SCALE, MAX_SCALE)
        if (abs(scale - MIN_SCALE) < SCALE_EPSILON) offset = Offset.Zero
    }
    AsyncImage(
        model = url,
        contentDescription = description,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer(
                scaleX = scale,
                scaleY = scale,
                translationX = offset.x,
                translationY = offset.y
            )
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction(zoomInLabel) {
                        applyScale(scale * ZOOM_STEP)
                        true
                    },
                    CustomAccessibilityAction(zoomOutLabel) {
                        applyScale(scale / ZOOM_STEP)
                        true
                    },
                    CustomAccessibilityAction(resetLabel) {
                        applyScale(MIN_SCALE)
                        true
                    }
                )
            }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
                    offset = if (abs(scale - MIN_SCALE) < SCALE_EPSILON) Offset.Zero else offset + pan
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > MIN_SCALE) {
                            scale = MIN_SCALE
                            offset = Offset.Zero
                        } else {
                            scale = DOUBLE_TAP_SCALE
                        }
                    }
                )
            }
    )
}

@Composable
private fun CloseControl(onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.reader_lightbox_close)
    IconButton(
        onClick = onDismiss,
        modifier = modifier.padding(12.dp).semantics { contentDescription = description }
    ) {
        CloseGlyph(modifier = Modifier.width(20.dp).height(20.dp), tint = Color.White)
    }
}

private const val MIN_SCALE = 1f
private const val MAX_SCALE = 6f
private const val DOUBLE_TAP_SCALE = 2.5f
private const val ZOOM_STEP = 1.5f
private const val SCALE_EPSILON = 0.01f

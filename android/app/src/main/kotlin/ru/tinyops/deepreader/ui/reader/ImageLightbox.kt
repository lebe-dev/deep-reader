package ru.tinyops.deepreader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import kotlin.math.abs
import ru.tinyops.deepreader.R

/** Full-screen viewer with pinch, double-tap, and pan, plus an offline fallback. */
@Composable
internal fun ImageLightbox(image: ReaderImageTap?, online: Boolean, onDismiss: () -> Unit) {
    if (image == null) return
    val label = image.alt.ifBlank { stringResource(R.string.reader_lightbox_label) }
    var failed by remember(image.url) { mutableStateOf(false) }
    var retryKey by remember(image.url) { mutableIntStateOf(0) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .semantics { paneTitle = label }
        ) {
            if (failed) {
                ImageUnavailableOverlay(
                    online = online,
                    onRetry = {
                        failed = false
                        retryKey++
                    },
                    modifier = Modifier.align(Alignment.Center)
                )
            } else {
                ZoomableImage(
                    url = image.url,
                    description = label,
                    retryKey = retryKey,
                    labels = ZoomLabels(
                        zoomIn = stringResource(R.string.reader_zoom_in),
                        zoomOut = stringResource(R.string.reader_zoom_out),
                        reset = stringResource(R.string.reader_zoom_reset)
                    ),
                    onError = { failed = true },
                    onDismiss = onDismiss
                )
            }
            CloseControl(onDismiss = onDismiss, modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding())
            if (image.alt.isNotBlank()) {
                Text(
                    text = image.alt,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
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
    retryKey: Int,
    labels: ZoomLabels,
    onError: () -> Unit,
    onDismiss: () -> Unit
) {
    var scale by remember(url) { mutableFloatStateOf(1f) }
    var offset by remember(url) { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    fun clampOffset(candidate: Offset, currentScale: Float): Offset {
        if (abs(currentScale - MIN_SCALE) < SCALE_EPSILON) return Offset.Zero
        val maxX = ((currentScale - 1f) * size.width) / 2f
        val maxY = ((currentScale - 1f) * size.height) / 2f
        return Offset(
            x = candidate.x.coerceIn(-maxX, maxX),
            y = candidate.y.coerceIn(-maxY, maxY)
        )
    }

    fun applyScale(target: Float) {
        scale = target.coerceIn(MIN_SCALE, MAX_SCALE)
        offset = clampOffset(offset, scale)
    }
    AsyncImage(
        model = articleImageRequest(url, retryKey),
        contentDescription = description,
        contentScale = ContentScale.Fit,
        onState = { state -> if (state is AsyncImagePainter.State.Error) onError() },
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .graphicsLayer(
                scaleX = scale,
                scaleY = scale,
                translationX = offset.x,
                translationY = offset.y
            )
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction(labels.zoomIn) {
                        applyScale(scale * ZOOM_STEP)
                        true
                    },
                    CustomAccessibilityAction(labels.zoomOut) {
                        applyScale(scale / ZOOM_STEP)
                        true
                    },
                    CustomAccessibilityAction(labels.reset) {
                        applyScale(MIN_SCALE)
                        true
                    }
                )
            }
            .pointerInput(url) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
                    offset = clampOffset(offset + pan, scale)
                }
            }
            .pointerInput(url) {
                detectTapGestures(
                    onTap = {
                        if (abs(scale - MIN_SCALE) < SCALE_EPSILON) onDismiss()
                    },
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

/** Shown in place of an image that cannot be loaded or is not cached. */
@Composable
private fun ImageUnavailableOverlay(online: Boolean, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ImageOffGlyph(modifier = Modifier.size(32.dp), tint = Color.White.copy(alpha = 0.7f))
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.reader_image_unavailable),
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.85f),
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = onRetry,
            enabled = online,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
        ) {
            Text(text = stringResource(R.string.reader_image_retry))
        }
    }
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

/** Accessibility labels of the zoom actions. */
private data class ZoomLabels(val zoomIn: String, val zoomOut: String, val reset: String)

private const val MIN_SCALE = 1f
private const val MAX_SCALE = 6f
private const val DOUBLE_TAP_SCALE = 2.5f
private const val ZOOM_STEP = 1.5f
private const val SCALE_EPSILON = 0.01f

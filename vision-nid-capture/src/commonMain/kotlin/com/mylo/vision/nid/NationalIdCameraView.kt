package com.mylo.vision.nid

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.mylo.vision.documents.DocumentHint
import com.mylo.vision.documents.LiveDocumentState
import kotlin.math.max
import kotlin.math.min

/**
 * Camera preview for one national ID capture step, with live card detection and an outline that
 * follows the card's real corners. Drop-in replacement for a plain camera view: the host screen keeps
 * its own chrome (title, close, shutter button, card placeholder) on top.
 *
 * Inputs mirror a two-step "front, then back" screen:
 * @param side the side this step expects; changing it re-arms detection without restarting the camera.
 * @param active false pauses detection and auto-capture (e.g. while the host shows "capture complete"
 *   or a capture is being handled); the preview keeps running.
 * @param showDetectionOverlay draw the card outline.
 * @param isPortrait UI orientation (used on iOS; Android follows the display rotation).
 *
 * Outputs (main thread), for the shutter ([NationalIdCaptureController.capture]) and auto-capture alike:
 * @param onDocumentDetected a card is (no longer) in view.
 * @param onCaptureStarted a capture began (play the shutter sound, show progress).
 * @param onCaptured the cropped, perspective-corrected card ([NationalIdCapture.image] is an [ImageBitmap]).
 * @param onCaptureFailed the capture could not produce an image.
 * @param onCameraError the camera could not start (permission missing, no camera...).
 *
 * The CAMERA permission must be granted before this is shown (Android); iOS asks on first use.
 */
@Composable
public fun NationalIdCameraView(
    side: NationalIdSide,
    controller: NationalIdCaptureController,
    modifier: Modifier = Modifier.fillMaxSize(),
    options: NationalIdCaptureOptions = NationalIdCaptureOptions(),
    active: Boolean = true,
    showDetectionOverlay: Boolean = true,
    isPortrait: Boolean = true,
    detectedColor: Color = Color(0xFF34C759),
    searchingColor: Color = Color.White.copy(alpha = 0.85f),
    onDocumentDetected: (Boolean) -> Unit = {},
    onCaptureStarted: () -> Unit = {},
    onCaptured: (NationalIdCapture) -> Unit = {},
    onCaptureFailed: (NationalIdCaptureResult.Failure) -> Unit = {},
    onCameraError: (String) -> Unit = {},
) {
    val detectedCb by rememberUpdatedState(onDocumentDetected)
    val startedCb by rememberUpdatedState(onCaptureStarted)
    val capturedCb by rememberUpdatedState(onCaptured)
    val failedCb by rememberUpdatedState(onCaptureFailed)
    val cameraErrorCb by rememberUpdatedState(onCameraError)

    SideEffect {
        controller.listener = NidCaptureListener(
            onDocumentDetected = { detectedCb(it) },
            onCaptureStarted = { startedCb() },
            onCaptured = { capturedCb(it) },
            onCaptureFailed = { failedCb(it) },
        )
        controller.configure(side, options, active)
    }

    Box(modifier) {
        NidCameraPreview(
            controller = controller,
            isPortrait = isPortrait,
            modifier = Modifier.fillMaxSize(),
            onCameraError = { cameraErrorCb(it) },
        )
        if (showDetectionOverlay) {
            val live by controller.liveState.collectAsState()
            CardOutline(live, detectedColor, searchingColor, Modifier.fillMaxSize())
        }
    }
}

/**
 * Outline of the detected card, mapped from the analysis frame to an aspect-fill preview.
 * Corners are eased between frames so the outline glides instead of jittering.
 */
@Composable
public fun CardOutline(
    state: LiveDocumentState?,
    detectedColor: Color,
    searchingColor: Color,
    modifier: Modifier = Modifier,
) {
    var shown by remember { mutableStateOf<List<Offset>?>(null) }
    val target = state?.takeIf { it.isDetected && it.corners.size == 4 }
    LaunchedEffect(target) {
        val t = target?.corners?.map { Offset(it.x, it.y) }
        val prev = shown
        shown = when {
            t == null -> prev // keep the last outline while it fades out
            prev == null -> t
            else -> prev.zip(t) { p, q -> p + (q - p) * 0.6f }
        }
    }
    val good = target != null && target.isComplete && target.hint != DocumentHint.WRONG_SIDE
    val alpha by animateFloatAsState(if (target != null) 1f else 0f, tween(180), label = "outlineAlpha")
    val color = if (good) detectedColor else searchingColor
    val frameW = state?.frameWidth ?: 0
    val frameH = state?.frameHeight ?: 0
    val corners = shown

    Canvas(modifier) {
        if (corners == null || alpha <= 0.01f || frameW <= 0 || frameH <= 0) return@Canvas
        val scale = max(size.width / frameW, size.height / frameH)
        val dx = (size.width - frameW * scale) / 2f
        val dy = (size.height - frameH * scale) / 2f
        val pts = corners.map { Offset(dx + it.x * frameW * scale, dy + it.y * frameH * scale) }
        val path = roundedQuad(pts, radius = 14.dp.toPx())
        drawPath(path, color.copy(alpha = 0.16f * alpha))
        drawPath(path, color.copy(alpha = alpha), style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

private fun roundedQuad(p: List<Offset>, radius: Float): Path = Path().apply {
    val n = p.size
    for (i in 0 until n) {
        val prev = p[(i + n - 1) % n]; val cur = p[i]; val next = p[(i + 1) % n]
        val r = min(radius, min((cur - prev).getDistance(), (next - cur).getDistance()) / 2f)
        val a = cur + (prev - cur) / (prev - cur).getDistance().coerceAtLeast(1f) * r
        val b = cur + (next - cur) / (next - cur).getDistance().coerceAtLeast(1f) * r
        if (i == 0) moveTo(a.x, a.y) else lineTo(a.x, a.y)
        quadraticTo(cur.x, cur.y, b.x, b.y)
    }
    close()
}

/** Platform camera: preview + latest-frame analysis feeding [controller] + still capture. */
@Composable
internal expect fun NidCameraPreview(
    controller: NationalIdCaptureController,
    isPortrait: Boolean,
    modifier: Modifier,
    onCameraError: (String) -> Unit,
)

/** Decodes an encoded image to an [ImageBitmap] with its long side ≤ [maxSide]. */
internal expect fun decodeImageBitmap(bytes: ByteArray, maxSide: Int): ImageBitmap?

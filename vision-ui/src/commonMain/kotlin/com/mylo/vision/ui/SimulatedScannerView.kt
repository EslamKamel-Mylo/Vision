package com.mylo.vision.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.image.RgbImage
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.ScanResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.time.TimeSource

/**
 * **Testing/demo only** (emulators/simulators without a usable camera): plays a still photo as a
 * hand-held live feed — a slightly moving crop window that settles after ~2 s — through a real
 * [com.mylo.vision.api.ScanSession] with the normal [ScannerOverlay]. Auto-capture uses the current
 * window as the high-resolution capture. [onResult] is called after the success animation.
 */
@Composable
public fun SimulatedScannerView(
    scanner: EgyptianIdScanner,
    photo: ByteArray,
    onResult: (ScanResult) -> Unit,
    modifier: Modifier = Modifier,
    requiredSide: DocumentSide? = null,
    showDebugCorners: Boolean = false,
) {
    val image = remember(photo) { runCatching { scanner.codec.decode(photo, 1600) }.getOrNull() }
    if (image == null) {
        LaunchedEffect(Unit) { onResult(ScanResult.Failure(com.mylo.vision.model.ScanError.DecodeFailed("unreadable photo"))) }
        return
    }
    val bitmap = remember(image) { image.toImageBitmap() }
    val scope = rememberCoroutineScope()
    val session = remember(image, requiredSide) { scanner.createSession(scope, requiredSide) }
    val status by session.status.collectAsState()
    val resultCb by rememberUpdatedState(onResult)

    // Crop window ("camera field of view") inside the photo.
    val ww = (image.width * 0.86f).roundToInt(); val wh = (image.height * 0.86f).roundToInt()
    val cx = (image.width - ww) / 2; val cy = (image.height - wh) / 2
    var window by remember { mutableStateOf(IntOffset(cx, cy)) }

    DisposableEffect(session) { onDispose { session.close() } }
    LaunchedEffect(session) {
        session.start()
        launch { session.captureRequests.collect { session.onCaptured(crop(image, window, ww, wh)) } }
        launch {
            session.results.collect { r ->
                if (r is ScanResult.Success) delay(1100) // let the success animation play
                resultCb(r)
            }
        }
        val start = TimeSource.Monotonic.markNow()
        while (isActive) {
            val t = start.elapsedNow().inWholeMilliseconds / 1000f
            // Hand tremor that fades out: the card drifts, then the user holds still.
            val settle = max(0f, 1f - t / 2.4f)
            val ox = cx + (sin(t * 2 * PI * 0.55) * cx * 0.9f * settle).toFloat()
            val oy = cy + (sin(t * 2 * PI * 0.41 + 1.3) * cy * 0.9f * settle).toFloat()
            val w = IntOffset(ox.roundToInt().coerceIn(0, image.width - ww), oy.roundToInt().coerceIn(0, image.height - wh))
            val frame = crop(image, w, ww, wh)
            withContext(Dispatchers.Default) { session.analyzeFrame(frame) }
            window = w // show the frame together with its analysis (a real preview leads by ~1 frame)
            delay(16)
        }
    }

    Box(modifier.fillMaxSize().background(Color.Black)) {
        Canvas(Modifier.fillMaxSize()) {
            // Aspect-fill the window, like AVLayerVideoGravityResizeAspectFill.
            val scale = max(size.width / ww, size.height / wh)
            val dw = (ww * scale).roundToInt(); val dh = (wh * scale).roundToInt()
            drawImage(
                bitmap, srcOffset = window, srcSize = IntSize(ww, wh),
                dstOffset = IntOffset(((size.width - dw) / 2).roundToInt(), ((size.height - dh) / 2).roundToInt()), dstSize = IntSize(dw, dh),
            )
        }
        ScannerOverlay(status, showDebugCorners = showDebugCorners)
    }
}

private fun crop(img: RgbImage, at: IntOffset, w: Int, h: Int): RgbImage {
    val out = IntArray(w * h)
    for (y in 0 until h) img.pixels.copyInto(out, y * w, (at.y + y) * img.width + at.x, (at.y + y) * img.width + at.x + w)
    return RgbImage(w, h, out)
}

/** Converts decoded pixels to a Compose bitmap (platform pixel formats differ). */
internal expect fun RgbImage.toImageBitmap(): ImageBitmap

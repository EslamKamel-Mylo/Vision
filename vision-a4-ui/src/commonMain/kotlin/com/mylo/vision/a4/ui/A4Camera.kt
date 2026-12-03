package com.mylo.vision.a4.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import com.mylo.vision.a4.api.A4ContractScanner
import com.mylo.vision.a4.model.ContractScannerError
import kotlinx.coroutines.flow.StateFlow

/** Camera tuning for contract scanning. */
public data class A4CameraOptions(
    /** Analysis stream (4:3). 1280×960 is downscaled 2× to the 640 px analysis image. */
    val analysisWidth: Int = 1280,
    val analysisHeight: Int = 960,
    /**
     * Still capture (4:3, closest lower). 12 MP puts a frame-filling A4 page at ≈ 3000–3400 px
     * (≈ 260–290 dpi), for pages of about 1 MB with fine print and signatures sharp. 3264×2448 (8 MP)
     * is faster on old phones (≈ 2300 px, ≈ 200 dpi, pages ≈ 250 KB).
     */
    val captureWidth: Int = 4000,
    val captureHeight: Int = 3000,
    /**
     * **Testing/demo only.** When set, no camera is opened: these encoded photos are played as the live
     * feed (tap to show the next one) and used as captures. For simulators and emulators.
     */
    val simulatedPhotos: List<ByteArray>? = null,
)

/** Handle to the running camera (torch, focus). */
public interface A4CameraController {
    public val torchAvailable: StateFlow<Boolean>
    public val torchOn: StateFlow<Boolean>
    public fun setTorch(on: Boolean)
    /** Focus/exposure at a point of the preview, normalized 0..1 in view coordinates (no-op where unsupported). */
    public fun focusAt(x: Float, y: Float)
}

/**
 * Platform camera bound to [scanner]: shows the live preview, feeds analysis frames to
 * [A4ContractScanner.analyzeFrame] (latest-frame strategy, background thread) and takes the
 * high-resolution still whenever [A4ContractScanner.captureRequests] emits.
 * Android: CameraX (needs the CAMERA permission already granted). iOS: AVFoundation.
 */
@Composable
public expect fun A4CameraPreview(
    scanner: A4ContractScanner,
    modifier: Modifier = Modifier,
    options: A4CameraOptions = A4CameraOptions(),
    onError: (ContractScannerError) -> Unit = {},
    onController: (A4CameraController) -> Unit = {},
)

/** Decodes an encoded image (JPEG/PNG) to an [ImageBitmap], downsampled so its long side ≤ [maxSide]. */
public expect fun decodeImageBitmap(bytes: ByteArray, maxSide: Int): ImageBitmap?

/**
 * Light status-bar content while the (always dark) scanner is on screen; the host's setting is restored
 * when it leaves. Android only; on iOS the hosting view controller owns the status bar style.
 */
@Composable
internal expect fun LightStatusBarContent()

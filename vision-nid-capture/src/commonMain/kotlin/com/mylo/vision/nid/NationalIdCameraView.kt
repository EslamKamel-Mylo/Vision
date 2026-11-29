package com.mylo.vision.nid

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import com.mylo.vision.model.ScannerStatus
import com.mylo.vision.ui.ScanHint
import com.mylo.vision.ui.ScannerOverlay
import com.mylo.vision.ui.localizedScanHint

/**
 * Camera preview for one national ID capture step with the SDK's AR overlay (the card is highlighted
 * where it really is, the surroundings dim, a scan sweep runs while it steadies, a flash on capture, a
 * check on success, and a flipping ghost card when the wrong side is shown). Drop-in replacement for a
 * plain camera view: the host screen keeps its own chrome (title, close, shutter, placeholder) on top.
 *
 * Inputs mirror a two-step "front, then back" screen:
 * @param side the side this step expects; changing it re-arms detection without restarting the camera.
 * @param active false pauses detection and auto-capture (e.g. while the host shows "capture complete"
 *   or handles a capture); the preview keeps running and the capture/success animation finishes.
 * @param showDetectionOverlay draw the AR card highlight.
 * @param showHints show the hint capsule ("This is the back of your ID", "Move closer", "Glare on the
 *   card"...), in Arabic or English following the app's language; [hint] overrides it (e.g.
 *   `localizedScanHint(ScannerLanguage.ARABIC)` to force Arabic, or your own texts) and [hintsPadding] moves it below a host header (it sits at the top
 *   of the safe area).
 * @param isPortrait UI orientation (used on iOS; Android follows the display rotation).
 *
 * Outputs (main thread):
 * @param onDocumentDetected a card is (no longer) in view.
 * @param onCaptureStarted a capture began (play the shutter sound, show progress). Shutter: immediately;
 *   auto-capture: right before [onCaptured].
 * @param onCaptured the cropped, perspective-corrected card ([NationalIdCapture.image] is an [ImageBitmap]).
 * @param onCaptureFailed a shutter capture could not produce an image.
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
    showHints: Boolean = false,
    hint: (ScannerStatus) -> ScanHint = localizedScanHint(),
    hintsPadding: PaddingValues = PaddingValues(top = 12.dp),
    isPortrait: Boolean = true,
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
        if (showDetectionOverlay || showHints) {
            val status by controller.status.collectAsState()
            ScannerOverlay(
                status = status,
                showDocumentHighlight = showDetectionOverlay,
                showStatusCapsule = showHints,
                hint = hint,
                statusCapsulePadding = hintsPadding,
                reducedEffects = controller.isLightweight,
            )
        }
    }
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

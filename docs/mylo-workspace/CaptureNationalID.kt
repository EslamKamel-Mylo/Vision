// Drop-in replacement for
// mylo-workspace/features/nationalidcheck/presentation/src/commonMain/kotlin/com/nationalidcheck/presentation/nidcheck/type/CaptureNationalID.kt
// Same signature, same events (StartCapture, CaptureFrontID/CaptureBackID(ImageBitmap), BackToInstructionsNationalID,
// UploadNationalID) — NIDCheckViewModel, NIDCheckState and NIDCheckScreen do not change.
// The images are now cropped to the card and perspective-corrected on-device by the Vision SDK, and the
// camera shows the SDK's AR overlay (card highlight, scan sweep, capture flash, wrong-side flip hint).
package com.nationalidcheck.presentation.nidcheck.type

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import com.core.camera.sound.AppSound
import com.core.camera.sound.rememberCameraSound
import com.mylo.designSystem
import com.mylo.vision.nid.NationalIdCameraView
import com.mylo.vision.nid.NationalIdSide
import com.mylo.vision.nid.rememberNationalIdCaptureController
import com.mylo.workspace.chrome.HideAppChromeWhileVisible
import com.mylo.workspace.testing.CameraCaptureTestOverride
import com.nationalidcheck.presentation.nidcheck.NIDCheckEvent
import com.nationalidcheck.presentation.nidcheck.NIDCheckState
import com.nationalidcheck.presentation.nidcheck.NIDCheckType
import com.nationalidcheck.presentation.nidcheck.component.CompletedNationalIdPlaceHolder
import com.nationalidcheck.presentation.nidcheck.component.NationalIdPlaceHolder
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.ui.tooling.preview.Preview

@Composable
fun CaptureNationalID(state: NIDCheckState, isPortrait: Boolean, onEvent: (NIDCheckEvent) -> Unit) {
    HideAppChromeWhileVisible()
    val cameraSound = rememberCameraSound()
    val isInPreview = LocalInspectionMode.current

    // Tip: pass a Koin `single { EgyptianIdScanner.create() }` here to share one scanner app-wide.
    val controller = rememberNationalIdCaptureController()
    val side = if (state.type is NIDCheckType.CaptureBackNationalID) NationalIdSide.BACK else NationalIdSide.FRONT
    val onClose: () -> Unit = { onEvent(NIDCheckEvent.BackToInstructionsNationalID) }

    val deliver: (NationalIdSide, ImageBitmap) -> Unit = { capturedSide, image ->
        onEvent(
            if (capturedSide == NationalIdSide.FRONT) NIDCheckEvent.CaptureFrontID(imagePreview = image)
            else NIDCheckEvent.CaptureBackID(imagePreview = image)
        )
    }
    val onShutter: () -> Unit = {
        val testImage = CameraCaptureTestOverride.nextCapturedImage
        if (testImage != null) {
            onEvent(NIDCheckEvent.StartCapture)
            deliver(side, testImage())
        } else {
            controller.capture() // -> onCaptureStarted, then onCaptured / onCaptureFailed
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (!isInPreview) {
            NationalIdCameraView(
                side = side,
                controller = controller,
                // Pause detection while the "complete" card is shown or a capture is being handled.
                active = state.type !is NIDCheckType.CaptureNationalIDCompleted && !state.isCaptureImages,
                showDetectionOverlay = state.showDetectionOverlay,
                // SDK hint pill ("This is the back of your ID"...), below NationalIdPlaceHolder's header.
                showHints = true,
                hintsPadding = PaddingValues(top = (designSystem.space.xlarge * 2 + 39 + 12).dp),
                isPortrait = isPortrait,
                onCaptureStarted = {
                    cameraSound.play(AppSound.CAMERA_SHUTTER)
                    onEvent(NIDCheckEvent.StartCapture)
                },
                onCaptured = { capture -> deliver(capture.side, capture.image) },
                // Same as the old CameraResult.Error branch. Note: isCaptureImages stays true here, as before;
                // add a "capture failed" event to the ViewModel if the button should re-enable.
                onCaptureFailed = { failure -> println("NID capture failed: $failure") },
            )
        }

        Crossfade(
            targetState = state.type,
            animationSpec = tween(durationMillis = 200),
            label = "NIDFade"
        ) { type ->
            when (type) {
                is NIDCheckType.CaptureBackNationalID ->
                    NationalIdPlaceHolder(
                        title = stringResource(type.title),
                        onClose = onClose,
                        isCapture = state.isCaptureImages,
                        flipped = state.shouldFlipNationalId,
                        onCapture = onShutter
                    )

                is NIDCheckType.CaptureFrontNationalID ->
                    NationalIdPlaceHolder(
                        title = stringResource(type.title),
                        onClose = onClose,
                        isCapture = state.isCaptureImages,
                        onCapture = onShutter
                    )

                is NIDCheckType.CaptureNationalIDCompleted ->
                    CompletedNationalIdPlaceHolder(
                        title = stringResource(type.title),
                        onClose = onClose,
                        onStartUpload = { onEvent(NIDCheckEvent.UploadNationalID) }
                    )

                else -> Unit
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun CaptureNationalIDPreview() {
    CaptureNationalID(
        state = NIDCheckState(type = NIDCheckType.CaptureFrontNationalID()),
        isPortrait = true,
        onEvent = {}
    )
}

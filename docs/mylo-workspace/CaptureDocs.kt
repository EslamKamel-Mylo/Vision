// Drop-in replacement for
// mylo-workspace/features/uploaddocs/presentation/src/commonMain/kotlin/com/uploaddocs/presentation/uploaddocs/type/CaptureDocs.kt
// Same signature, same events (StartCapture, CaptureContractPage(ImageBitmap), CancelContractPageCapture,
// ShowInstructions): UploadDocsViewModel, UploadDocsState and UploadDocsScreen do not change.
// Needs the small DocumentCaptureContent change in docs/mylo-workspace/DocumentCaptureContent.diff
// (its camera becomes a slot).
//
// What changes for the officer:
// - the page is found, cropped to the sheet and perspective-corrected on-device (no more background
//   or tilted photos), and enhanced for reading;
// - each step checks the document: the KYC step will not capture the contract or the promissory note
//   (the hint says which document is in view), and a shutter photo of the wrong one is refused;
// - hands-free capture once the sheet is steady; a blurry photo (shake, part of the page out of focus)
//   is dropped and taken again;
// - the SDK's AR overlay and hints (Arabic / English with the app's language).
package com.uploaddocs.presentation.uploaddocs.type

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalWindowInfo
import com.common.presentation.Res
import com.common.presentation.uploading_docs_trails_count
import com.core.camera.sound.AppSound
import com.core.camera.sound.rememberCameraSound
import com.mylo.vision.a4.api.A4ContractScannerConfig
import com.mylo.vision.a4.classification.ContractDocumentTypes
import com.mylo.vision.a4.ui.ContractPageCameraView
import com.mylo.vision.a4.ui.rememberContractPageCaptureController
import com.mylo.workspace.chrome.HideAppChromeWhileVisible
import com.uploaddocs.presentation.uploaddocs.ContractPages
import com.uploaddocs.presentation.uploaddocs.UploadDocsEvent
import com.uploaddocs.presentation.uploaddocs.UploadDocsState
import com.uploaddocs.presentation.uploaddocs.component.DocumentCaptureContent
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.ui.tooling.preview.Preview

@Composable
@Preview(showBackground = true)
fun CaptureDocs(state: UploadDocsState = UploadDocsState(), onEvent: (UploadDocsEvent) -> Unit = {}) {
    HideAppChromeWhileVisible()
    val cameraSound = rememberCameraSound()
    val isInPreview = LocalInspectionMode.current
    // Pages at 2048 px: the size the upload (toPngByteArray) caps them to anyway, so nothing is scaled twice.
    val scannerConfig = remember { A4ContractScannerConfig(maxOutputLongSide = 2048) }
    val controller = rememberContractPageCaptureController()
    var pendingCapture by remember { mutableStateOf<ImageBitmap?>(null) }
    val windowInfo = LocalWindowInfo.current
    val isPortrait = windowInfo.containerSize.height >= windowInfo.containerSize.width
    val page = state.currentContractPage
    val onClose: () -> Unit = { onEvent(UploadDocsEvent.ShowInstructions) }

    val capturedImage = pendingCapture
    DocumentCaptureContent(
        title = stringResource(if (capturedImage != null) page.dialogTitle else page.title),
        trailsContent = stringResource(Res.string.uploading_docs_trails_count, page.currentAttempt, page.maxAttempts),
        previewImage = capturedImage,
        isCaptureImages = state.isCaptureImages,
        isPortrait = isPortrait,
        onClose = onClose,
        camera = { modifier, onDocumentDetected ->
            if (!isInPreview) {
                ContractPageCameraView(
                    document = page.documentTypeId,
                    controller = controller,
                    modifier = modifier,
                    config = scannerConfig,
                    // Scanning pauses while the captured page is shown; a recapture starts a fresh one.
                    active = capturedImage == null,
                    showDetectionOverlay = state.isTestCardDetectionMode,
                    onDocumentDetected = onDocumentDetected,
                    onCaptureStarted = {
                        cameraSound.play(AppSound.CAMERA_SHUTTER)
                        onEvent(UploadDocsEvent.StartCapture)
                    },
                    onCaptured = { capture -> pendingCapture = capture.image },
                    // Wrong document / blurry photo: nothing to preview, scanning goes on; re-enable the shutter.
                    onCaptureRejected = { error ->
                        println("Contract page capture rejected: ${error.message}")
                        onEvent(UploadDocsEvent.CancelContractPageCapture)
                    },
                    onCameraError = { error -> println("Contract camera error: ${error.message}") },
                )
            }
        },
        onCapture = { controller.capture() }, // -> onCaptureStarted, then onCaptured / onCaptureRejected
        onRecapture = {
            pendingCapture = null
            onEvent(UploadDocsEvent.CancelContractPageCapture)
        },
        onSend = {
            capturedImage?.let {
                onEvent(UploadDocsEvent.CaptureContractPage(it))
                pendingCapture = null
            }
        },
    )
}

/** The SDK's document id for this step (null = any sheet, not checked). */
private val ContractPages.documentTypeId: String?
    get() = when (this) {
        is ContractPages.KYC -> ContractDocumentTypes.KYC
        is ContractPages.Page1 -> ContractDocumentTypes.CONTRACT_1
        is ContractPages.Page2 -> ContractDocumentTypes.CONTRACT_2
        is ContractPages.PN -> ContractDocumentTypes.PROMISSORY_NOTE
        is ContractPages.NationalId -> null
    }

package com.mylo.vision.a4.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.mylo.vision.a4.api.A4ContractScanner
import com.mylo.vision.a4.api.A4ContractScannerConfig
import com.mylo.vision.a4.api.A4ScannerEvent
import com.mylo.vision.a4.classification.ContractDocumentTypes
import com.mylo.vision.a4.model.ContractScannerError
import com.mylo.vision.a4.model.PageQuality
import com.mylo.vision.i18n.ScannerLanguage
import com.mylo.vision.ui.ScannerOverlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** One captured contract page: cropped to the sheet, perspective-corrected and enhanced. */
public class ContractPageCapture internal constructor(
    /** The page, full resolution (long side up to `A4ContractScannerConfig.maxOutputLongSide`). */
    public val image: ImageBitmap,
    /** The same page encoded (JPEG within `A4ContractScannerConfig.maxPageBytes`, 1 MB by default). */
    public val bytes: ByteArray,
    public val width: Int,
    public val height: Int,
    /** Recognised document ([ContractDocumentTypes] id), null when not recognised (free scanning). */
    public val documentType: String?,
    /** Quality measured on the captured photo (problems are reported, never blocking a shutter capture). */
    public val quality: PageQuality,
    /** False when a shutter capture found no sheet outline and the whole photo was kept. */
    public val isCropped: Boolean,
)

/** Lets the host's own shutter button take the photo. Create with [rememberContractPageCaptureController]. */
public class ContractPageCaptureController internal constructor() {
    internal var scanner: A4ContractScanner? = null

    /**
     * Takes the photo now. The page then arrives in `onCaptured` (or `onCaptureRejected`).
     * @return false when the camera is not ready or a capture is already running.
     */
    public fun capture(): Boolean = scanner?.captureManually() ?: false
}

@Composable
public fun rememberContractPageCaptureController(): ContractPageCaptureController = remember { ContractPageCaptureController() }

/**
 * Camera preview for one contract page with the SDK's AR overlay (the sheet highlighted where it really
 * is, a scan sweep while it steadies, a flash on capture, a check on success) and hints ("Move closer",
 * "Glare on the page", "This is the promissory note"...). Drop-in replacement for a plain camera view:
 * the host screen keeps its own chrome (title, close, shutter, preview with send / recapture) around it,
 * like `NationalIdCameraView` for the ID.
 *
 * One page per activation: once a page is delivered, scanning pauses until [active] goes false and back
 * to true (the host showed its preview and the user chose to recapture) or [document] changes.
 *
 * @param document the document to scan now ([ContractDocumentTypes]: KYC, C1, C2, PN). The page in view is
 *   recognised live: another document is not captured automatically (the hint says which one it is), and
 *   a shutter capture of another document is rejected with [ContractScannerError.WrongDocument]. Null =
 *   any sheet, not checked.
 * @param active false pauses detection and auto-capture (e.g. while the host shows the captured page).
 * @param config scanner settings (auto-capture, output size, quality thresholds...); its document sequence
 *   is replaced by [document].
 * @param showDetectionOverlay draw the AR sheet highlight.
 * @param showHints show the hint capsule; [hintsPadding] moves it (top of this view by default).
 * @param language hint language; follows the app's language by default.
 *
 * Outputs (main thread):
 * @param onDocumentDetected a sheet is (no longer) in view.
 * @param onCaptureStarted a capture began (play the shutter sound, show progress): shutter or auto-capture.
 * @param onCaptured the processed page.
 * @param onCaptureRejected the capture was not kept (wrong document, blurry photo, processing failed);
 *   scanning continues, so re-enable the shutter. A blurry auto-capture is retaken by itself.
 * @param onCameraError the camera could not start (permission missing, no camera...).
 *
 * The CAMERA permission must be granted before this is shown (Android); iOS asks on first use.
 */
@Composable
public fun ContractPageCameraView(
    document: String?,
    controller: ContractPageCaptureController,
    modifier: Modifier = Modifier.fillMaxSize(),
    active: Boolean = true,
    config: A4ContractScannerConfig = A4ContractScannerConfig(),
    cameraOptions: A4CameraOptions = A4CameraOptions(),
    showDetectionOverlay: Boolean = true,
    showHints: Boolean = true,
    hintsPadding: PaddingValues = PaddingValues(top = 12.dp),
    language: ScannerLanguage = ScannerLanguage.system(),
    onDocumentDetected: (Boolean) -> Unit = {},
    onCaptureStarted: () -> Unit = {},
    onCaptured: (ContractPageCapture) -> Unit = {},
    onCaptureRejected: (ContractScannerError) -> Unit = {},
    onCameraError: (ContractScannerError) -> Unit = {},
) {
    val detectedCb by rememberUpdatedState(onDocumentDetected)
    val startedCb by rememberUpdatedState(onCaptureStarted)
    val capturedCb by rememberUpdatedState(onCaptured)
    val rejectedCb by rememberUpdatedState(onCaptureRejected)
    val cameraErrorCb by rememberUpdatedState(onCameraError)

    val scope = rememberCoroutineScope()
    val pageConfig = remember(config, document) { config.copy(documentSequence = document?.let(::listOf)) }
    val scanner = remember(pageConfig) { A4ContractScanner.create(pageConfig, scope) }
    DisposableEffect(scanner) {
        controller.scanner = scanner
        onDispose {
            if (controller.scanner === scanner) controller.scanner = null
            scanner.close()
        }
    }
    val strings = remember(language) { A4Strings(language) }
    var delivered by remember(scanner) { mutableStateOf(false) }
    var rejection by remember(scanner) { mutableStateOf<ContractScannerError?>(null) }
    var cameraError by remember(scanner) { mutableStateOf<ContractScannerError?>(null) }
    var camera by remember { mutableStateOf<A4CameraController?>(null) }

    // One page per activation: a new activation after a delivered page starts a fresh session.
    LaunchedEffect(scanner, active) {
        if (active) {
            if (delivered || scanner.pageCount > 0) {
                scanner.cancelSession()
                scanner.newContract()
            }
            delivered = false
            rejection = null
            scanner.startScanning()
        } else {
            scanner.stopScanning()
        }
    }
    LaunchedEffect(scanner) { scanner.captureRequests.collect { startedCb() } }
    LaunchedEffect(scanner) { scanner.detection.map { it != null }.distinctUntilChanged().collect { detectedCb(it) } }
    LaunchedEffect(scanner) {
        scanner.events.collect { e ->
            when (e) {
                is A4ScannerEvent.PageCaptured -> if (!delivered) {
                    delivered = true
                    scanner.stopScanning()
                    val page = e.page
                    val bytes = page.image.copyOf() // the session's copy is wiped on the next activation
                    val image = withContext(Dispatchers.Default) { decodeImageBitmap(bytes, maxOf(page.width, page.height)) }
                    if (image == null) {
                        delivered = false
                        scanner.cancelSession(); scanner.newContract(); scanner.startScanning()
                        rejectedCb(ContractScannerError.ProcessingFailed("the page could not be decoded"))
                    } else {
                        capturedCb(ContractPageCapture(image, bytes, page.width, page.height, page.documentType, page.quality, !page.isUncropped))
                    }
                }
                is A4ScannerEvent.CaptureRejected -> {
                    rejection = e.error
                    rejectedCb(e.error)
                }
                else -> Unit
            }
        }
    }
    LaunchedEffect(rejection) { if (rejection != null) { delay(3500); rejection = null } }

    Box(modifier) {
        val simulated = cameraOptions.simulatedPhotos?.takeIf { it.isNotEmpty() }
        if (simulated != null) {
            A4SimulatedPreview(scanner, simulated, Modifier.fillMaxSize())
        } else {
            A4CameraPreview(
                scanner = scanner,
                modifier = Modifier.fillMaxSize(),
                options = cameraOptions,
                onError = { cameraError = it; cameraErrorCb(it) },
                onController = { camera = it },
            )
            // Tap to focus (under the overlay, which does not consume touches).
            Box(Modifier.fillMaxSize().pointerInput(camera) {
                detectTapGestures { p -> camera?.focusAt(p.x / size.width, p.y / size.height) }
            })
        }
        if (showDetectionOverlay || showHints) {
            val status by scanner.status.collectAsState()
            val detection by scanner.detection.collectAsState()
            val pending by scanner.pendingPages.collectAsState()
            val problem = rejection ?: cameraError
            ScannerOverlay(
                status = overlayStatus(status, detection, problem, pending),
                showDocumentHighlight = showDetectionOverlay,
                showStatusCapsule = showHints,
                hint = { strings.hint(status, problem, null) },
                statusCapsulePadding = hintsPadding,
                cornerRounding = 0.012f,
            )
        }
    }
}

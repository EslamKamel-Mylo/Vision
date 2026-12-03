package com.mylo.vision.a4.api

import com.mylo.vision.a4.capture.A4AutoCaptureConfig
import com.mylo.vision.a4.classification.ContractDocumentTypes
import com.mylo.vision.a4.classification.DocumentTypeModel
import com.mylo.vision.a4.model.A4DetectionResult
import com.mylo.vision.a4.model.ContractScannerError
import com.mylo.vision.a4.model.ContractScannerState
import com.mylo.vision.a4.model.ContractScannerStatus
import com.mylo.vision.a4.model.DocumentOutputMode
import com.mylo.vision.a4.model.ImageFormat
import com.mylo.vision.a4.model.ScannedContract
import com.mylo.vision.a4.model.ScannedPage
import com.mylo.vision.a4.pdf.PdfExportConfig
import com.mylo.vision.a4.pdf.PdfExportResult
import com.mylo.vision.a4.processing.A4CropConfig
import com.mylo.vision.a4.processing.EnhancementSettings
import com.mylo.vision.a4.processing.PageProcessingTimings
import com.mylo.vision.a4.storage.PageStorage
import com.mylo.vision.cv.KotlinVisionBackend
import com.mylo.vision.cv.VisionBackend
import com.mylo.vision.image.LumaSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Configuration of the A4 contract scanner.
 *
 * ```
 * val config = A4ContractScannerConfig(
 *     autoCapture = true,
 *     allowManualCapture = true,
 *     allowMultiplePages = true,
 *     maxPages = 100,
 *     outputFormat = ImageFormat.JPEG,
 *     outputQuality = 98,
 *     outputMode = DocumentOutputMode.COLOR,
 * )
 * ```
 */
public data class A4ContractScannerConfig(
    val autoCapture: Boolean = true,
    val allowManualCapture: Boolean = true,
    val allowMultiplePages: Boolean = true,
    val maxPages: Int = 100,
    val outputFormat: ImageFormat = ImageFormat.JPEG,
    /** JPEG quality 1..100; lowered per page when needed to stay within [maxPageBytes]. */
    val outputQuality: Int = 98,
    val outputMode: DocumentOutputMode = DocumentOutputMode.COLOR,
    /**
     * Long side cap of output pages: 3508 px = A4 at 300 dpi. Pages are never upscaled, so the camera's
     * capture resolution decides how close they get (≈ 3000–3400 px from 12 MP). 2480 = 210 dpi, ≈ ½ the time.
     */
    val maxOutputLongSide: Int = 3508,
    /**
     * Size ceiling of one page image, bytes (JPEG only; null = none). A page over it is re-encoded at lower
     * JPEG qualities, then slightly smaller, until it fits. 1 MB by default.
     */
    val maxPageBytes: Int? = 1024 * 1024,
    val keepOriginalImage: Boolean = false,
    /** Where page images are kept during the session (files recommended for long contracts). */
    val storage: PageStorage = PageStorage.Memory,
    /** Manual capture with no detectable page keeps the whole frame instead of failing. */
    val manualCaptureFallbackToFullImage: Boolean = true,
    val autoCaptureSettings: A4AutoCaptureConfig = A4AutoCaptureConfig(),
    /** Detection, quality and crop thresholds (see `A4CropConfig.detection`). */
    val crop: A4CropConfig = A4CropConfig(),
    val enhancement: EnhancementSettings = EnhancementSettings(),
    /**
     * Re-enforce the quality gate on the captured still (auto captures). Off: live frames already passed
     * it; problems seen on the still are reported in `ScannedPage.quality` instead of discarding the page.
     */
    val recheckQualityOnCapture: Boolean = false,
    /** Run the page-quality check on every Nth live frame while far from capture (1 = every frame). */
    val liveQualityEveryNthFrame: Int = 3,
    /**
     * Known document layouts recognised on every captured page (`ScannedPage.documentType`). Defaults to
     * the Mylo contract pack ([ContractDocumentTypes]); null turns recognition off.
     */
    val documentTypes: DocumentTypeModel? = ContractDocumentTypes.model,
    /** Rotate recognised pages upright (e.g. a promissory note photographed sideways or upside down). */
    val autoRotateRecognizedPages: Boolean = true,
    /**
     * Guided scanning: the documents to scan, in order (ids of [documentTypes]). The scanner asks for
     * one document at a time (`ContractScannerStatus.expectedDocument`), recognises the page in view on
     * the live frames and does not capture a different document (`ScanHint.WRONG_DOCUMENT`); a capture
     * that still turns out to be another document is rejected with `ContractScannerError.WrongDocument`.
     * Scanning stops when every document is captured. Null = free scanning of any pages.
     */
    val documentSequence: List<String>? = ContractDocumentTypes.ALL,
    /**
     * Guided scanning: also reject captures that match no known document. False adds them as extra pages
     * (they do not count towards the sequence).
     */
    val rejectUnrecognizedPages: Boolean = true,
) {
    init {
        require(maxPages in 1..1000) { "maxPages must be 1..1000" }
        require(outputQuality in 1..100) { "outputQuality must be 1..100" }
        require(maxPageBytes == null || maxPageBytes >= 50_000) { "maxPageBytes must be at least 50 KB" }
        require(liveQualityEveryNthFrame >= 1)
        require(documentSequence == null || (documentTypes != null && documentSequence.all { it in documentTypes.typeIds })) {
            "documentSequence needs documentTypes that know every id in it"
        }
    }

    /** True when the scanner asks for the documents of [documentSequence] one by one. */
    val isGuided: Boolean get() = !documentSequence.isNullOrEmpty()
}

/** Events that are not state (one-shot). */
public sealed class A4ScannerEvent {
    public class PageCaptured(public val page: ScannedPage, public val replacedPageId: String?, public val timings: PageProcessingTimings) : A4ScannerEvent()
    public class CaptureRejected(public val error: ContractScannerError) : A4ScannerEvent()
    public class ContractCompleted(public val contract: ScannedContract) : A4ScannerEvent()
    public data object SessionCancelled : A4ScannerEvent()
}

/** Live analysis statistics (measured on the device, not estimated). */
public data class A4FrameStats(
    val lastFrameMs: Double,
    /** Exponential moving average of the analysis time per frame. */
    val averageFrameMs: Double,
    /** Analysed frames per second over the last ~2 s (frames dropped by the camera are not counted). */
    val analysedFps: Double,
    val analysisWidth: Int,
    val analysisHeight: Int,
    val framesAnalysed: Long,
    val framesDropped: Long,
)

/** A capture the camera layer must take now. */
public data class CaptureRequest(val manual: Boolean)

/**
 * Headless A4 contract scanner. Feed camera frames with [analyzeFrame]; when [captureRequests]
 * emits, take a high-resolution still and pass it to [onCaptured] (or report [onCaptureFailed]).
 * The ready-made camera + UI in `vision-a4-ui` does exactly this; use this interface directly to
 * build your own UI.
 *
 * Threading: [analyzeFrame] is synchronous and meant for the camera analysis thread (frames that
 * arrive while one is analysed are dropped, so use a keep-only-latest camera strategy). All other
 * methods may be called from any thread; flows can be collected on the main thread. Heavy work
 * (crop, enhancement, encoding, PDF) runs on `Dispatchers.Default`.
 */
public interface A4ContractScanner {
    public val config: A4ContractScannerConfig
    public val status: StateFlow<ContractScannerStatus>
    public val state: StateFlow<ContractScannerState>
    /** Latest live detection (null when no page). Corners normalized to the upright frame. */
    public val detection: StateFlow<A4DetectionResult?>
    /** Pages of the current contract, in order. */
    public val pages: StateFlow<List<ScannedPage>>
    public val captureRequests: SharedFlow<CaptureRequest>
    public val events: SharedFlow<A4ScannerEvent>
    public val frameStats: StateFlow<A4FrameStats?>
    /**
     * Captures taken but still being processed in the background. Scanning resumes as soon as the
     * photo is taken; pages appear in [pages] (in capture order) when processed.
     */
    public val pendingPages: StateFlow<Int>
    /** Page id that the next capture will replace (retake), or null. */
    public val retakeTarget: StateFlow<String?>

    public fun startScanning()
    public fun stopScanning()
    /** @return false when manual capture is disabled or a capture is already running. */
    public fun captureManually(): Boolean

    public fun analyzeFrame(frame: LumaSource): A4DetectionResult?
    public fun onCaptured(imageBytes: ByteArray)
    public fun onCaptureFailed(reason: String)

    /** The next capture replaces [pageId] (same position). Scanning restarts if stopped. */
    public fun retakePage(pageId: String)
    public fun cancelRetake()
    public fun removePage(pageId: String)
    public fun reorderPages(pageIds: List<String>)
    public fun movePage(pageId: String, toIndex: Int)
    public suspend fun rotatePage(pageId: String, degrees: Int)
    public fun getPages(): List<ScannedPage>
    public val pageCount: Int

    /** Finishes the contract (waits for pages still being processed). Pages stay readable until `contract.release()`. */
    public suspend fun completeContract(): ScannedContract
    /** Discards the session and deletes all pages. The scanner can start a new contract afterwards. */
    public fun cancelSession()
    /** Starts a fresh contract after [completeContract] or [cancelSession]. */
    public fun newContract()

    public suspend fun exportPdf(contract: ScannedContract, config: PdfExportConfig = PdfExportConfig()): PdfExportResult

    /** Stops everything and releases buffers; the scanner cannot be used afterwards. */
    public fun close()

    public companion object {
        public fun create(
            config: A4ContractScannerConfig = A4ContractScannerConfig(),
            scope: CoroutineScope,
            backend: VisionBackend = KotlinVisionBackend,
        ): A4ContractScanner = DefaultA4ContractScanner(config, scope, backend)
    }
}

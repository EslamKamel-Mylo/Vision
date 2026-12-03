package com.mylo.vision.a4.model

/**
 * Contract scanner state machine.
 *
 * ```
 * INITIALIZING ─start─► SEARCHING ⇄ DOCUMENT_DETECTED / DOCUMENT_INCOMPLETE / DOCUMENT_UNSTABLE / LOW_QUALITY
 *                                        └── N stable, good frames ──► READY_TO_CAPTURE ─► CAPTURING ─► PROCESSING
 * PROCESSING ─ok─► PAGE_CAPTURED ─hold─► SEARCHING (next page)
 * PROCESSING ─retryable failure─► SEARCHING (after cooldown)      any ─fatal─► ERROR
 * ```
 * See `A4AutoCaptureEngine` for the exact rules.
 */
public enum class ContractScannerState {
    INITIALIZING,
    SEARCHING,
    DOCUMENT_DETECTED,
    DOCUMENT_INCOMPLETE,
    DOCUMENT_UNSTABLE,
    LOW_QUALITY,
    READY_TO_CAPTURE,
    CAPTURING,
    PROCESSING,
    PAGE_CAPTURED,
    ERROR,
}

/** What the user should do next (drives on-screen guidance). */
public enum class ScanHint {
    NONE,
    POINT_AT_PAGE,
    MOVE_CLOSER,
    SHOW_WHOLE_PAGE,
    HOLD_STILL,
    IMPROVE_FOCUS,
    MORE_LIGHT,
    LESS_LIGHT,
    AVOID_GLARE,
    AVOID_SHADOW,
    /** The page in view is the one just captured: turn to / place the next page. */
    NEXT_PAGE,
    MAX_PAGES_REACHED,
    /**
     * Guided sequence: the page in view is a different document than the one expected next
     * ([ContractScannerStatus.expectedDocument] vs [ContractScannerStatus.documentInView]).
     */
    WRONG_DOCUMENT,
    /** Guided sequence: every expected document has been captured. */
    ALL_DOCUMENTS_CAPTURED,
}

/**
 * Snapshot of the scanner for the UI.
 * @property stabilityProgress 0..1 progress towards auto-capture.
 */
public data class ContractScannerStatus(
    val state: ContractScannerState,
    val hint: ScanHint = ScanHint.NONE,
    val stabilityProgress: Float = 0f,
    val pageCount: Int = 0,
    val error: ContractScannerError? = null,
    /** Guided sequence: the document type to scan now (null = free scanning or sequence complete). */
    val expectedDocument: String? = null,
    /** Document type recognised on the live page in view (null = none / not recognised yet). */
    val documentInView: String? = null,
)

public sealed class ContractScannerError(public val message: String, public val retryable: Boolean) {
    public data object PermissionDenied : ContractScannerError("Camera permission denied", false)
    public class CameraUnavailable(reason: String) : ContractScannerError("Camera unavailable: $reason", false)
    public class CaptureFailed(reason: String) : ContractScannerError("Capture failed: $reason", true)
    public class ProcessingFailed(reason: String) : ContractScannerError("Page could not be processed: $reason", true)
    public class StorageFailed(reason: String) : ContractScannerError("Page storage failed: $reason", false)
    /** The photo came out blurry (the phone moved while it was taken). Not saved; captured again when held still. */
    public data object BlurryPhoto : ContractScannerError("The photo was blurry: hold the phone still", true)
    public data object MaxPagesReached : ContractScannerError("Maximum number of pages reached", false)
    public data object SessionClosed : ContractScannerError("Scanning session is closed", false)
    /**
     * Guided sequence: the captured page is not the expected document. [found] is the recognised type,
     * or null when the page matched no known document. The page is not added.
     */
    public class WrongDocument(public val expected: String, public val found: String?) :
        ContractScannerError("Expected document $expected but the page is ${found ?: "not recognised"}", true)
}

/** Output encoding. */
public enum class ImageFormat { JPEG, PNG }

/** Output rendition of a page. */
public enum class DocumentOutputMode {
    /** Original colours; conservative white balance, contrast and sharpening. */
    COLOR,
    /** Luminance only, with a conservative contrast stretch. */
    GRAYSCALE,
    /** Grayscale optimised for reading: uneven lighting / shadows flattened, white background, ink kept. */
    DOCUMENT,
}

/** Direction of the text lines found on a page (used to suggest a rotation; never applied automatically). */
public enum class TextLineDirection { HORIZONTAL, VERTICAL, UNKNOWN }

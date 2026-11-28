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
)

public sealed class ContractScannerError(public val message: String, public val retryable: Boolean) {
    public data object PermissionDenied : ContractScannerError("Camera permission denied", false)
    public class CameraUnavailable(reason: String) : ContractScannerError("Camera unavailable: $reason", false)
    public class CaptureFailed(reason: String) : ContractScannerError("Capture failed: $reason", true)
    public class ProcessingFailed(reason: String) : ContractScannerError("Page could not be processed: $reason", true)
    public class StorageFailed(reason: String) : ContractScannerError("Page storage failed: $reason", false)
    public data object MaxPagesReached : ContractScannerError("Maximum number of pages reached", false)
    public data object SessionClosed : ContractScannerError("Scanning session is closed", false)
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

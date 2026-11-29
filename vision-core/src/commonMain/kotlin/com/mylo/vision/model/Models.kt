package com.mylo.vision.model

public enum class DocumentType { EGYPTIAN_NATIONAL_ID, UNKNOWN }

public enum class DocumentSide { FRONT, BACK, UNKNOWN }

/**
 * Per-dimension image-quality scores. Every score is in `[0, 1]` where **1 is best**:
 *
 * - [sharpnessScore]: focus / motion-blur. Derived from a no-reference re-blur metric on the
 *   rectified document resampled to a fixed width (content independent), mapped linearly between
 *   the configured "sharp" and "blurry" calibration points.
 * - [brightnessScore]: exposure and contrast. 1 when the mean luminance is inside the configured
 *   comfortable range and the contrast (p95 - p5) is adequate; decreases towards under/over exposure.
 * - [glareScore]: 1 - (fraction of the document covered by saturated specular blobs / max allowed).
 *   Isolated bright pixels and bright-but-unsaturated security print are ignored.
 * - [uniformityScore]: evenness of illumination across the card (min/max of coarse block means).
 * - [completenessScore]: 1 when all corners are comfortably inside the frame, 0 when a corner is
 *   on/outside the frame border.
 * - [resolutionScore]: rectified document width in source pixels relative to the configured minimum.
 * - [overallScore]: weighted geometric mean of the above.
 * - [isAcceptable]: every individual score meets its configured threshold.
 */
public data class DocumentQuality(
    val sharpnessScore: Float,
    val brightnessScore: Float,
    val glareScore: Float,
    val uniformityScore: Float,
    val completenessScore: Float,
    val resolutionScore: Float,
    val overallScore: Float,
    val isAcceptable: Boolean,
    val issues: Set<QualityIssue>,
    /** Strength of the screen pattern (moiré / pixel grid) measured on the card; see [QualityMetrics.screenPattern]. */
    val screenScore: Float = 0f,
)

public enum class QualityIssue {
    BLURRY, TOO_DARK, TOO_BRIGHT, LOW_CONTRAST, GLARE, UNEVEN_LIGHTING, INCOMPLETE, LOW_RESOLUTION,
    /** The card appears to be photographed from a screen (moiré / pixel-grid pattern). */
    SCREEN,
}

/**
 * Result of analysing one frame/image.
 *
 * @property corners document corners in document order (TL, TR, BR, BL), **normalized** to the
 *   upright frame (see [Point]). After orientation resolution, TL is the document's own top-left.
 * @property frameWidth upright frame width in pixels (to convert normalized coordinates).
 * @property frameHeight upright frame height in pixels.
 * @property confidence overall likelihood in `[0, 1]` that this is a complete Egyptian NID.
 * @property geometryConfidence how well the quad matches the card's shape and edges, `[0, 1]`.
 * @property classificationConfidence confidence of the [side] decision, `[0, 1]`.
 * @property isComplete all four corners lie inside the frame with the configured margin.
 */
public data class DocumentDetectionResult(
    val documentType: DocumentType,
    val side: DocumentSide,
    val corners: List<Point>,
    val boundingBox: Rect,
    val confidence: Float,
    val geometryConfidence: Float,
    val classificationConfidence: Float,
    val isComplete: Boolean,
    val quality: DocumentQuality?,
    val frameWidth: Int,
    val frameHeight: Int,
) {
    val quad: Quad get() = Quad.fromList(corners)
}

public enum class OutputFormat { JPEG, PNG }

/**
 * Final scanner output.
 *
 * @property image encoded (JPEG/PNG) perspective-corrected, cropped and orientation-normalized card.
 * @property originalImage encoded original capture, only when `keepOriginal` is enabled.
 * @property corners corners in the original (upright) capture, normalized.
 */
public class ProcessedDocument(
    public val image: ByteArray,
    public val originalImage: ByteArray?,
    public val format: OutputFormat,
    public val width: Int,
    public val height: Int,
    public val side: DocumentSide,
    public val quality: DocumentQuality,
    public val corners: List<Point>,
    public val classificationConfidence: Float,
    public val timings: ProcessingTimings,
    /**
     * Where the card itself lies inside [image] in pixels (equals the full image when padding is 0).
     * Useful to re-crop tightly or to draw the card outline.
     */
    public val cardBounds: Rect = Rect(0f, 0f, width.toFloat(), height.toFloat()),
) {
    /** Zeroes the image buffers. Call once the consumer no longer needs the bytes. */
    public fun wipe() {
        image.fill(0)
        originalImage?.fill(0)
    }

    override fun toString(): String = "ProcessedDocument(${width}x$height, side=$side, format=$format, bytes=${image.size})"
}

/** Wall-clock durations in milliseconds, for diagnostics / benchmarks. */
public data class ProcessingTimings(
    val decodeMs: Long = 0,
    val detectMs: Long = 0,
    val warpMs: Long = 0,
    val enhanceMs: Long = 0,
    val validateMs: Long = 0,
    val encodeMs: Long = 0,
) {
    val totalMs: Long get() = decodeMs + detectMs + warpMs + enhanceMs + validateMs + encodeMs
}

public enum class ScannerState {
    INITIALIZING,
    SEARCHING,
    DOCUMENT_DETECTED,
    DOCUMENT_INCOMPLETE,
    DOCUMENT_UNSTABLE,
    LOW_QUALITY,
    READY_TO_CAPTURE,
    CAPTURING,
    PROCESSING,
    SUCCESS,
    ERROR,
}

/** User-facing hint accompanying a [ScannerState]; map these to localized strings in your UI. */
public enum class ScanFeedback {
    NONE,
    POINT_AT_ID,
    MOVE_CLOSER,
    MOVE_INTO_FRAME,
    HOLD_STILL,
    TOO_BLURRY,
    TOO_DARK,
    TOO_BRIGHT,
    REDUCE_GLARE,
    WRONG_SIDE,
    /** The camera is moving too much for a sharp image (shake / motion blur). */
    TOO_SHAKY,
    /** The card looks like it is shown on a screen (laptop, phone, tablet), not a physical card. */
    SCREEN_DETECTED,
    CAPTURING,
    PROCESSING,
    DONE,
    FAILED,
}

public data class ScannerStatus(
    val state: ScannerState,
    val feedback: ScanFeedback = ScanFeedback.NONE,
    val detection: DocumentDetectionResult? = null,
    /** Progress of the stability window in `[0, 1]`, useful for a "hold still" indicator. */
    val stabilityProgress: Float = 0f,
    val error: ScanError? = null,
)

public sealed class ScanError(public val message: String) {
    public object NoDocumentFound : ScanError("No Egyptian national ID was found in the image")
    public object DocumentIncomplete : ScanError("The document is not fully visible")
    public class LowQuality(public val quality: DocumentQuality) : ScanError("Image quality is too low: ${quality.issues}")
    public object WrongSide : ScanError("The detected side does not match the requested side")
    public class DecodeFailed(public val reason: String) : ScanError("Image could not be decoded: $reason")
    public class CaptureFailed(public val reason: String) : ScanError("Camera capture failed: $reason")
    public class CameraUnavailable(public val reason: String) : ScanError("Camera unavailable: $reason")
    public object PermissionDenied : ScanError("Camera permission denied")
    public class Internal(public val reason: String) : ScanError("Internal error: $reason")

    override fun toString(): String = message
}

public sealed class ScanResult {
    public class Success(public val document: ProcessedDocument, public val detection: DocumentDetectionResult) : ScanResult()
    public class Failure(public val error: ScanError, public val detection: DocumentDetectionResult? = null) : ScanResult()
}

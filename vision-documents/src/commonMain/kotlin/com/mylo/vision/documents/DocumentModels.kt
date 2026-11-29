package com.mylo.vision.documents

import com.mylo.vision.a4.model.A4DetectionResult
import com.mylo.vision.a4.model.DocumentOutputMode
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.Point
import com.mylo.vision.model.Rect

/** What to look for. Maps 1:1 to an app's "card" vs "A4" capture modes. */
public enum class DocumentKind {
    /** Egyptian national ID card (ID-1, 85.6 × 54 mm), front or back. */
    NATIONAL_ID,
    /** One A4 sheet (contract page, KYC form, photocopy...), portrait or landscape. */
    A4_PAGE,
}

/** Guidance for the user; localise these in the app. */
public enum class DocumentHint {
    NONE,
    POINT_AT_DOCUMENT,
    MOVE_CLOSER,
    SHOW_WHOLE_DOCUMENT,
    HOLD_STILL,
    IMPROVE_FOCUS,
    MORE_LIGHT,
    LESS_LIGHT,
    AVOID_GLARE,
    AVOID_SHADOW,
    /** National ID: the other side of the card is shown. */
    WRONG_SIDE,
    /** A4: the page just captured is still in view. */
    NEXT_PAGE,
    /** Ready / capturing: keep still. */
    READY,
    /** The camera is shaking too much for a sharp image. */
    HOLD_STEADY,
    /** National ID: the card is shown on a screen, not the physical card. */
    SCREEN_DETECTED,
}

/** Quality problems, unified across ID cards and A4 pages. */
public enum class QualityProblem { BLURRY, TOO_DARK, TOO_BRIGHT, LOW_CONTRAST, GLARE, SHADOW, UNEVEN_LIGHTING, INCOMPLETE, LOW_RESOLUTION, SCREEN }

/**
 * Result of analysing one live camera frame.
 *
 * Coordinates: [corners] and [boundingBox] are **normalized to the upright frame** (camera rotation
 * applied): origin top-left, x right, y down, (1, 1) bottom-right. [frameWidth]/[frameHeight] are the
 * upright frame size in pixels. With an aspect-fill preview of the same stream, map a point with
 * `scale = max(viewW / frameWidth, viewH / frameHeight)` and centre the scaled frame in the view.
 *
 * @property shouldCapture true **once** when auto-capture conditions are met: take the still now and
 *   call [LiveDocumentAnalyzer.onCaptureHandled] when done. Always false when auto-capture is off.
 * @property isReadyToCapture the document is stable and good enough (also true while waiting for a
 *   manual shutter when auto-capture is off).
 * @property stabilityProgress 0..1 towards capture (for a progress indicator).
 * @property side national ID side (FRONT/BACK/UNKNOWN); UNKNOWN for A4 pages.
 */
public data class LiveDocumentState(
    val kind: DocumentKind,
    val isDetected: Boolean,
    val isComplete: Boolean,
    val corners: List<Point>,
    val boundingBox: Rect?,
    val frameWidth: Int,
    val frameHeight: Int,
    val confidence: Float,
    val side: DocumentSide,
    val hint: DocumentHint,
    val qualityProblems: Set<QualityProblem>,
    val stabilityProgress: Float,
    val isReadyToCapture: Boolean,
    val shouldCapture: Boolean,
    /** Analysis time of this frame, ms (measured). */
    val analysisMs: Double,
    internal val a4: A4DetectionResult? = null,
) {
    public companion object {
        internal fun nothing(kind: DocumentKind, w: Int, h: Int, hint: DocumentHint, ms: Double): LiveDocumentState =
            LiveDocumentState(kind, false, false, emptyList(), null, w, h, 0f, DocumentSide.UNKNOWN, hint, emptySet(), 0f, false, false, ms)
    }
}

public enum class EncodedFormat { JPEG, PNG }

/**
 * How the processed image is encoded.
 *
 * @property maxBytes hard upper bound of the encoded size (e.g. a backend upload limit). JPEG quality is
 *   lowered step by step to [minJpegQuality], then the image is downscaled until it fits. Null = no limit.
 * @property maxLongSide cap of the image's long side in pixels before encoding. Null = keep.
 * @property mode A4 pages only: COLOR, GRAYSCALE or DOCUMENT (shadows flattened, white background).
 */
public data class OutputSpec(
    val format: EncodedFormat = EncodedFormat.JPEG,
    val maxBytes: Int? = null,
    val maxLongSide: Int? = null,
    val jpegQuality: Int = 92,
    val minJpegQuality: Int = 60,
    val mode: DocumentOutputMode = DocumentOutputMode.COLOR,
) {
    init {
        require(jpegQuality in 1..100 && minJpegQuality in 1..jpegQuality) { "invalid JPEG quality range" }
        require(maxBytes == null || maxBytes >= 8 * 1024) { "maxBytes too small" }
        require(maxLongSide == null || maxLongSide >= 256) { "maxLongSide too small" }
    }
}

/**
 * Per-capture options.
 *
 * @property expectedSide national ID only: reject a capture of the other side ([CaptureFailure.WRONG_SIDE]).
 *   A capture whose side cannot be determined is accepted.
 * @property manual the user pressed the shutter. Manual captures are never rejected for quality or
 *   completeness (quality problems are reported instead), and when no document outline is found the
 *   whole photo is returned with `isCropped = false` (if [fallbackToFullImage]). Automatic captures are
 *   strict.
 * @property liveState the live state at capture time (improves A4 corner finding if re-detection fails).
 */
public data class CaptureOptions(
    val output: OutputSpec = OutputSpec(),
    val expectedSide: DocumentSide? = null,
    val manual: Boolean = false,
    val fallbackToFullImage: Boolean = true,
    val liveState: LiveDocumentState? = null,
)

public enum class CaptureFailure {
    DECODE_FAILED,
    NO_DOCUMENT,
    INCOMPLETE,
    LOW_QUALITY,
    LOW_RESOLUTION,
    WRONG_SIDE,
    ENCODE_FAILED,
}

public sealed class DocumentCaptureResult {
    /**
     * @property image encoded output ([format]); within `OutputSpec.maxBytes` when set.
     * @property isCropped false when a manual capture kept the full photo (no outline found).
     * @property corners document corners in the capture, normalized (empty when not cropped).
     * @property qualityProblems measured on the capture (may be non-empty for manual captures).
     */
    public class Success(
        public val image: ByteArray,
        public val format: EncodedFormat,
        public val width: Int,
        public val height: Int,
        public val kind: DocumentKind,
        public val side: DocumentSide,
        public val isCropped: Boolean,
        public val corners: List<Point>,
        public val qualityScore: Float,
        public val qualityProblems: Set<QualityProblem>,
        public val jpegQualityUsed: Int?,
        public val processingMs: Double,
        /**
         * Where the document itself lies inside [image], in pixels. The output has a margin of real
         * surroundings around the document by default (ID: `ScannerConfig.output.padding`, A4:
         * `A4CropConfig.padding`); crop to these bounds for a tight image.
         */
        public val documentBounds: Rect = Rect(0f, 0f, width.toFloat(), height.toFloat()),
    ) : DocumentCaptureResult()

    public class Failure(
        public val reason: CaptureFailure,
        public val message: String,
        /** National ID: the side that was seen (e.g. for WRONG_SIDE). */
        public val side: DocumentSide = DocumentSide.UNKNOWN,
        public val qualityProblems: Set<QualityProblem> = emptySet(),
    ) : DocumentCaptureResult()
}

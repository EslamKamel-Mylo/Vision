package com.mylo.vision.nid

import androidx.compose.ui.graphics.ImageBitmap
import com.mylo.vision.documents.EncodedFormat
import com.mylo.vision.documents.OutputSpec
import com.mylo.vision.documents.QualityProblem
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.Rect

/** Which side of the card the current capture step expects. */
public enum class NationalIdSide {
    FRONT,
    BACK;

    internal val documentSide: DocumentSide get() = if (this == FRONT) DocumentSide.FRONT else DocumentSide.BACK
}

/**
 * Behaviour of [NationalIdCameraView] and [NationalIdCaptureController.capture].
 *
 * @property autoCapture capture by itself once the card is steady and sharp (in addition to the manual
 *   shutter). Off by default: the host screen keeps its shutter button.
 * @property rejectWrongSide fail a capture that clearly shows the other side ([NationalIdCaptureFailure.WRONG_SIDE]).
 *   Off by default so a capture always produces an image, like a plain camera; [NationalIdCapture.isWrongSide]
 *   still tells you. Live auto-capture never fires on the wrong side regardless.
 * @property output encoding of [NationalIdCapture.bytes] (the cropped card). The default fits a 250 KB
 *   upload budget.
 * @property previewMaxSide long side cap of [NationalIdCapture.image] in pixels (memory bound).
 */
public data class NationalIdCaptureOptions(
    val autoCapture: Boolean = false,
    val rejectWrongSide: Boolean = false,
    val output: OutputSpec = OutputSpec(format = EncodedFormat.JPEG, maxBytes = 250 * 1024),
    val previewMaxSide: Int = 1600,
)

/**
 * A captured national ID side.
 *
 * @property image the cropped, perspective-corrected card as a Compose bitmap: the drop-in replacement
 *   for a camera's "preview image".
 * @property bytes the same image encoded per [NationalIdCaptureOptions.output] (already within the byte
 *   budget, so it can be uploaded without re-encoding).
 * @property side the side that was asked for.
 * @property detectedSide the side recognised on the card (UNKNOWN when undecidable).
 * @property isCropped false when no card outline was found and the whole photo was kept.
 * @property qualityProblems problems measured on the capture (a manual capture is never blocked by them).
 * @property cardBounds where the card lies inside [image]/[bytes] in pixels (the output keeps a small
 *   margin around the card).
 */
public class NationalIdCapture(
    public val image: ImageBitmap,
    public val bytes: ByteArray,
    public val format: EncodedFormat,
    public val width: Int,
    public val height: Int,
    public val side: NationalIdSide,
    public val detectedSide: DocumentSide,
    public val isCropped: Boolean,
    public val qualityScore: Float,
    public val qualityProblems: Set<QualityProblem>,
    public val cardBounds: Rect,
    /** True when the capture came from auto-capture rather than the shutter. */
    public val isAutomatic: Boolean,
) {
    /** The card shows the other side than [side]. */
    public val isWrongSide: Boolean
        get() = detectedSide != DocumentSide.UNKNOWN && detectedSide != side.documentSide

    /** Zeroes [bytes]. Call once the bytes are no longer needed. */
    public fun wipe(): Unit = bytes.fill(0)

    override fun toString(): String = "NationalIdCapture(${width}x$height, side=$side, detected=$detectedSide, cropped=$isCropped, bytes=${bytes.size})"
}

public enum class NationalIdCaptureFailure {
    /** The camera is not bound yet (or the permission is missing). */
    CAMERA_NOT_READY,
    /** The camera failed to take the photo. */
    CAMERA_ERROR,
    /** Another capture is in progress. */
    BUSY,
    DECODE_FAILED,
    /** Only with [NationalIdCaptureOptions.rejectWrongSide]. */
    WRONG_SIDE,
    ENCODE_FAILED,
}

public sealed class NationalIdCaptureResult {
    public class Success(public val capture: NationalIdCapture) : NationalIdCaptureResult()

    public class Failure(
        public val reason: NationalIdCaptureFailure,
        public val message: String,
        public val detectedSide: DocumentSide = DocumentSide.UNKNOWN,
    ) : NationalIdCaptureResult() {
        override fun toString(): String = "Failure($reason: $message)"
    }
}

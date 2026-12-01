package com.mylo.vision.nid

import androidx.compose.ui.graphics.ImageBitmap
import com.mylo.vision.model.DocumentQuality
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.QualityIssue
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
 * @property autoCapture capture by itself once the card is steady and sharp (in addition to the shutter).
 *   Auto-captures are strict: a still that turns out blurry or cut off is dropped and scanning continues.
 * @property rejectWrongSide fail a shutter capture that clearly shows the other side
 *   ([NationalIdCaptureFailure.WRONG_SIDE]). Off by default so the shutter always produces an image;
 *   [NationalIdCapture.isWrongSide] still tells you. The live AR overlay always flags the wrong side
 *   and auto-capture never fires on it.
 * @property maxOutputWidth width of the cropped card in pixels (height follows the card's proportions).
 * @property jpegQuality JPEG quality of [NationalIdCapture.bytes] (95 by default: visually the same as
 *   100 for ID checks and text, at about half the size). With [maxBytes] set, a
 *   capture that would be larger is re-encoded at the highest lower quality that fits.
 * @property maxBytes upper bound of [NationalIdCapture.bytes] (an upload budget); quality, then size, is
 *   reduced only when the first encode is larger. 500 KB by default: a 1280 px card at quality 95
 *   normally fits as is. Null = no limit.
 * @property successAnimationMillis how long the AR success check plays before `onCaptured` is called.
 * @property rejectScreen fail a shutter capture of a card shown on a screen (laptop, phone, tablet) with
 *   [NationalIdCaptureFailure.SCREEN_DETECTED]. Auto-capture never fires on a screen either way.
 */
public data class NationalIdCaptureOptions(
    val autoCapture: Boolean = false,
    val rejectWrongSide: Boolean = false,
    val maxOutputWidth: Int = 1280,
    val jpegQuality: Int = 95,
    val maxBytes: Int? = 500 * 1024,
    val successAnimationMillis: Long = 350,
    val rejectScreen: Boolean = true,
) {
    init {
        require(maxOutputWidth >= 320) { "maxOutputWidth too small" }
        require(jpegQuality in 40..100) { "jpegQuality must be in 40..100" }
        require(maxBytes == null || maxBytes >= 16 * 1024) { "maxBytes too small" }
    }
}

/**
 * A captured national ID side.
 *
 * @property image the cropped, perspective-corrected card as a Compose bitmap: the drop-in replacement
 *   for a camera's "preview image".
 * @property bytes the same image as JPEG, within [NationalIdCaptureOptions.maxBytes] (uploadable as is).
 * @property side the side that was asked for.
 * @property detectedSide the side recognised on the card (UNKNOWN when undecidable).
 * @property isCropped false when no card outline was found and the whole photo was kept (shutter only).
 * @property qualityIssues problems measured on the capture (a shutter capture is never blocked by them).
 * @property cardBounds where the card lies inside [image]/[bytes] in pixels (the output keeps a small
 *   margin of real surroundings around the card).
 * @property isAutomatic true when the capture came from auto-capture rather than the shutter.
 */
public class NationalIdCapture(
    public val image: ImageBitmap,
    public val bytes: ByteArray,
    public val width: Int,
    public val height: Int,
    public val side: NationalIdSide,
    public val detectedSide: DocumentSide,
    public val isCropped: Boolean,
    public val quality: DocumentQuality?,
    public val cardBounds: Rect,
    public val isAutomatic: Boolean,
) {
    public val qualityIssues: Set<QualityIssue> get() = quality?.issues.orEmpty()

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
    DECODE_FAILED,
    /** Only with [NationalIdCaptureOptions.rejectWrongSide]. */
    WRONG_SIDE,
    /** The card was photographed from a screen (only with [NationalIdCaptureOptions.rejectScreen]). */
    SCREEN_DETECTED,
    PROCESSING_FAILED,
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

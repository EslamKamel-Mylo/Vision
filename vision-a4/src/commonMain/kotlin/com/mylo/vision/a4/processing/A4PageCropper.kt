package com.mylo.vision.a4.processing

import com.mylo.vision.a4.detection.A4DetectionConfig
import com.mylo.vision.a4.detection.A4PageDetector
import com.mylo.vision.a4.detection.A4SourceKind
import com.mylo.vision.a4.detection.PageCorners
import com.mylo.vision.a4.model.A4
import com.mylo.vision.a4.model.A4DetectionResult
import com.mylo.vision.a4.model.PageOrientation
import com.mylo.vision.a4.model.PageQuality
import com.mylo.vision.a4.model.PageQualityIssue
import com.mylo.vision.a4.quality.PageQualityEvaluator
import com.mylo.vision.cv.CornerRefiner
import com.mylo.vision.cv.KotlinVisionBackend
import com.mylo.vision.cv.VisionBackend
import com.mylo.vision.geometry.AspectRatioEstimator
import com.mylo.vision.geometry.GeometryUtils
import com.mylo.vision.geometry.Homography
import com.mylo.vision.image.ImageCodec
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.RgbImage
import com.mylo.vision.image.platformImageCodec
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import com.mylo.vision.model.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.time.TimeSource

public data class A4CropConfig(
    /** Longest side a still capture is decoded to (memory bound: 4096 px ≈ 48 MB ARGB for 4:3). */
    val maxDecodeSide: Int = 4096,
    /**
     * Output long side cap. 2480 px ≈ A4 at 210 dpi: sharp contract text at half the pixels (and
     * processing time) of 300 dpi (3508 px). The output is never upscaled past the source.
     */
    val maxOutputLongSide: Int = 2480,
    /**
     * Hard floor: below this output long side the page is rejected as unreadable (600 px ≈ 50 dpi).
     * Between this and the quality config's `minCapturePageLongSidePx` (1200 px) the page is kept and
     * flagged `LOW_RESOLUTION`: the user cannot do better than the camera, and the live check already
     * required the page to fill the frame.
     */
    val minOutputLongSide: Int = 600,
    /** Reject captures where the page is clearly outside the image (see [minCaptureCompleteness]). */
    val requireCompletePage: Boolean = true,
    /**
     * Completeness (1 = all corners inside the margin, 0 = 10 % of the frame outside) below which a
     * capture is rejected. 0.6 keeps a page touching the edge by up to ~4 % (the missing strip is filled
     * white and `INCOMPLETE` is reported): the live check already required all corners in view, and the
     * still is a slightly different moment and field of view.
     */
    val minCaptureCompleteness: Float = 0.6f,
    /**
     * When the outline found on the capture is farther than this (fraction of the diagonal) from the
     * live outline that passed every check, the live outline (mapped and refined) is used instead.
     */
    val maxHintDisagreement: Float = 0.08f,
    /** Search radius for refining a live-frame hint on the capture, fraction of the capture diagonal. */
    val hintRefineRadius: Float = 0.012f,
    /**
     * Reject captures whose [PageQuality] has blocking issues (blur, exposure, glare, shadow) when no
     * per-call choice is given. The contract scanner passes false for captures whose live frames already
     * passed the quality gate (problems are then reported, not enforced).
     * Completeness and resolution have their own rules ([minCaptureCompleteness], [minOutputLongSide]).
     */
    val rejectLowQuality: Boolean = true,
    /**
     * Margin around the page in the output, as a fraction of the page's **short side**, on every side
     * (0.04 = 4 %), like the national-ID output. The margin shows the real surroundings from the photo,
     * perspective-corrected together with the page; parts outside the photo are filled with
     * [paddingColor]. 0 = tight crop. Where the page lies in the output: [CroppedPage.pageBounds].
     */
    val padding: Float = 0.04f,
    /** ARGB fill for padding that falls outside the photo. Default opaque white. */
    val paddingColor: Int = -1,
    /** Detection settings used on the capture itself (includes the quality thresholds). */
    val detection: A4DetectionConfig = A4DetectionConfig(),
) {
    init {
        require(maxDecodeSide >= 640) { "maxDecodeSide too small" }
        require(minOutputLongSide in 64..maxOutputLongSide) { "invalid output size bounds" }
        require(padding in 0f..0.25f) { "padding must be in [0, 0.25]" }
    }
}

/** Where the corners used for the crop came from. */
public enum class CornerSource {
    /** The page was detected again on the full-resolution capture (preferred). */
    REDETECTED,
    /** Re-detection failed; the live-frame corners were mapped and refined on the capture. */
    REFINED_HINT,
}

/** Stage timings of one crop, ms (monotonic clock). */
public data class CropTimings(val decodeMs: Double, val detectMs: Double, val warpMs: Double, val validateMs: Double, val totalMs: Double)

/**
 * A perspective-corrected, cropped page (not enhanced, not encoded).
 *
 * @property image exact A4 proportions: `height = round(width * √2)` for portrait, the inverse for landscape.
 * @property quadPx corners used, in the capture's upright pixel coordinates (TL, TR, BR, BL in image space).
 */
public class CroppedPage(
    public val image: RgbImage,
    public val orientation: PageOrientation,
    public val quadPx: Quad,
    public val sourceWidth: Int,
    public val sourceHeight: Int,
    public val cornerSource: CornerSource,
    public val estimatedAspectRatio: Float,
    /** Quality of the page measured on the capture (rectified), against the capture resolution requirement. */
    public val quality: PageQuality,
    public val timings: CropTimings,
    /**
     * Where the page itself lies inside [image], in pixels (the whole image when padding is 0). The
     * page inside these bounds has exact A4 proportions; use them to re-crop tightly or draw the outline.
     */
    public val pageBounds: Rect = Rect(0f, 0f, image.width.toFloat(), image.height.toFloat()),
)

public sealed class A4CropError {
    public data object DecodeFailed : A4CropError()
    public data object NoPageFound : A4CropError()
    public data object PageIncomplete : A4CropError()
    /** The page covers too few pixels for readable text. */
    public data class LowResolution(val pageLongSidePx: Int, val requiredPx: Int) : A4CropError()
    /** The still is blurry (hand shake or focus at the moment of capture); [quality] holds every score. */
    public data class Blurry(val quality: PageQuality) : A4CropError()
    /** Blocking quality issues; [quality] holds every score. */
    public data class LowQuality(val quality: PageQuality) : A4CropError()
    /** The rectified output failed validation (blank or degenerate). */
    public data class InvalidOutput(val reason: String) : A4CropError()
}

public sealed class A4CropResult {
    public class Success(public val page: CroppedPage) : A4CropResult()
    public class Failure(public val error: A4CropError) : A4CropResult()
}

/**
 * Phase 3: turns a full-resolution still into a perspective-corrected A4 crop.
 *
 * 1. decode (EXIF orientation applied by the platform codec, bounded by [A4CropConfig.maxDecodeSide]);
 * 2. re-detect the page on the capture (the capture is a different frame than the live analysis);
 *    if that fails and a live-frame [A4DetectionResult] is given, map its corners to the capture
 *    ([CoordinateMapper]) and refine them locally;
 * 3. choose output size: exact A4 proportions, long side = the page's long side in source pixels
 *    capped at [A4CropConfig.maxOutputLongSide] (never upscaled);
 * 4. pre-shrink the source by area averaging when the warp would downsample > 1.6× (avoids aliasing
 *    of fine text), then warp;
 * 5. validate (not blank) and wipe intermediate buffers.
 *
 * Output orientation follows the page as it lies in the upright capture (portrait or landscape).
 * Text direction (a page photographed upside down or sideways) is not resolved here (Phase 9).
 *
 * Not thread-safe (holds a detector with reusable buffers).
 */
public class A4PageCropper(
    public val config: A4CropConfig = A4CropConfig(),
    private val backend: VisionBackend = KotlinVisionBackend,
    private val codec: ImageCodec = platformImageCodec(),
) {
    private val detector = A4PageDetector(config.detection, backend)
    private val qualityEvaluator = PageQualityEvaluator(config.detection.quality, backend.warper)

    /** Decodes [encoded] (JPEG/PNG) and crops it. The decoded pixels are wiped afterwards. */
    public fun crop(encoded: ByteArray, hint: A4DetectionResult? = null, enforceQuality: Boolean = config.rejectLowQuality): A4CropResult {
        val mark = TimeSource.Monotonic.markNow()
        val image = try {
            codec.decode(encoded, config.maxDecodeSide)
        } catch (e: Exception) {
            return A4CropResult.Failure(A4CropError.DecodeFailed)
        }
        val decodeMs = mark.elapsedNow().inWholeMicroseconds / 1000.0
        return try {
            crop(image, hint, decodeMs, enforceQuality)
        } finally {
            image.wipe()
        }
    }

    /** Crops an already decoded, upright image. [image] is not modified. */
    /**
     * Crops an already decoded, upright image. [image] is not modified.
     * @param enforceQuality reject blocking quality issues (manual captures may pass false to keep the page anyway).
     */
    public fun crop(image: RgbImage, hint: A4DetectionResult? = null, enforceQuality: Boolean = config.rejectLowQuality): A4CropResult =
        crop(image, hint, 0.0, enforceQuality)

    private fun crop(image: RgbImage, hint: A4DetectionResult?, decodeMs: Double, enforceQuality: Boolean): A4CropResult {
        val mark = TimeSource.Monotonic.markNow()
        var lap = TimeSource.Monotonic.markNow()
        fun lapMs(): Double = (lap.elapsedNow().inWholeMicroseconds / 1000.0).also { lap = TimeSource.Monotonic.markNow() }
        val w = image.width; val h = image.height

        // 1. Corners on the capture: re-detect (sharper, full resolution); fall back to the live outline
        // that passed every check when re-detection fails or finds a clearly different quad.
        val detected = detector.detect(image, A4SourceKind.STILL)
        var source = CornerSource.REDETECTED
        var quad: Quad? = detected.quadPx
        if (hint != null) {
            val fromHint = refineHint(image, hint)
            val diag = sqrt((w * w + h * h).toFloat())
            val margin = config.detection.completenessMargin
            val hintComplete = fromHint != null && PageCorners.completeness(fromHint, w, h, margin) >= 1f
            val detectedComplete = quad != null && PageCorners.completeness(quad, w, h, margin) >= 1f
            if (fromHint != null && (quad == null || GeometryUtils.quadDistance(quad, fromHint) > config.maxHintDisagreement * diag ||
                    (hintComplete && !detectedComplete))) {
                quad = fromHint
                source = CornerSource.REFINED_HINT
            }
        }
        val detectMs = lapMs()
        if (quad == null) return A4CropResult.Failure(A4CropError.NoPageFound)
        if (config.requireCompletePage && PageCorners.completeness(quad, w, h, config.detection.completenessMargin) < config.minCaptureCompleteness) {
            return A4CropResult.Failure(A4CropError.PageIncomplete)
        }

        // 2. Output geometry: exact A4, long side from the page's longest edge in source pixels.
        val c = quad.corners
        val edges = FloatArray(4) { c[it].distanceTo(c[(it + 1) % 4]) }
        val pageLong = max(max(edges[1], edges[3]), max(edges[0], edges[2]))
        val outLong = minOf(config.maxOutputLongSide.toFloat(), pageLong).roundToInt()
        if (outLong < config.minOutputLongSide) {
            return A4CropResult.Failure(A4CropError.LowResolution(pageLong.roundToInt(), config.minOutputLongSide))
        }
        // Quality on the capture (reuses the re-detection's measurement when available).
        val quality = detected.result?.quality?.takeIf { source == CornerSource.REDETECTED }
            ?: qualityEvaluator.evaluate(image, quad, config.detection.quality.minCapturePageLongSidePx)
        if (enforceQuality && (quality.issues - NON_BLOCKING).isNotEmpty()) {
            return A4CropResult.Failure(A4CropError.LowQuality(quality))
        }
        val outShort = (outLong / A4.ASPECT_RATIO).roundToInt()
        // UNKNOWN (near-square apparent shape) falls back to the raw comparison of side lengths.
        val orientation = when (PageCorners.orientation(quad, ambiguity = 0f)) {
            PageOrientation.LANDSCAPE -> PageOrientation.LANDSCAPE
            else -> PageOrientation.PORTRAIT
        }
        val outW = if (orientation == PageOrientation.PORTRAIT) outShort else outLong
        val outH = if (orientation == PageOrientation.PORTRAIT) outLong else outShort

        // 3. Anti-aliasing: shrink the source first when the warp would skip many source pixels.
        val shrink = outLong * PRESHRINK_MARGIN / pageLong
        val (warpSource, warpQuad) = if (shrink < 1f / PRESHRINK_TRIGGER) {
            val sw = max(1, (w * shrink).roundToInt()); val sh = max(1, (h * shrink).roundToInt())
            val sx = sw.toFloat() / w; val sy = sh.toFloat() / h
            // Pixel-centre convention: p' = (p + 0.5) * s - 0.5.
            ImageOps.resize(image, sw, sh) to quad.map { Point((it.x + 0.5f) * sx - 0.5f, (it.y + 0.5f) * sy - 0.5f) }
        } else image to quad
        // Padding: extend the page rectangle by padPx on every side in the rectified space and map it
        // back through the page homography, so the surroundings are perspective-corrected with the page.
        val padPx = (config.padding * minOf(outW, outH)).roundToInt()
        val out = if (padPx > 0) {
            val hm = Homography.rectToQuad(outW, outH, warpQuad)
            val p = padPx.toDouble()
            val padded = Quad(hm.map(-p, -p), hm.map(outW - 1 + p, -p), hm.map(outW - 1 + p, outH - 1 + p), hm.map(-p, outH - 1 + p))
            backend.warper.warpRgb(warpSource, padded, outW + 2 * padPx, outH + 2 * padPx, config.paddingColor)
        } else {
            backend.warper.warpRgb(warpSource, warpQuad, outW, outH)
        }
        if (warpSource !== image) warpSource.wipe()
        val pageBounds = Rect(padPx.toFloat(), padPx.toFloat(), (padPx + outW).toFloat(), (padPx + outH).toFloat())
        val warpMs = lapMs()

        // 4. Validation.
        val problem = validate(out)
        val validateMs = lapMs()
        if (problem != null) {
            out.wipe()
            return A4CropResult.Failure(A4CropError.InvalidOutput(problem))
        }
        val aspect = AspectRatioEstimator.estimate(quad, w, h)
        val timings = CropTimings(decodeMs, detectMs, warpMs, validateMs, decodeMs + mark.elapsedNow().inWholeMicroseconds / 1000.0)
        return A4CropResult.Success(CroppedPage(out, orientation, quad, w, h, source, aspect, quality, timings, pageBounds))
    }

    /** Maps a live-frame detection onto the capture and refines it; null if the result is not A4-shaped. */
    private fun refineHint(image: RgbImage, hint: A4DetectionResult): Quad? {
        val w = image.width; val h = image.height
        val mapped = CoordinateMapper.toPixels(CoordinateMapper.map(hint.corners, hint.frameWidth, hint.frameHeight, w, h), w, h)
        val coarse = PageCorners.order(mapped)
        val radius = config.hintRefineRadius * sqrt((w * w + h * h).toFloat())
        val refined = PageCorners.order(CornerRefiner.refine(image, coarse, radius).corners)
        fun plausible(q: Quad): Boolean {
            if (!GeometryUtils.isConvex(q)) return false
            val dev = abs(AspectRatioEstimator.estimate(q, w, h) - A4.ASPECT_RATIO) / A4.ASPECT_RATIO
            return dev <= config.detection.aspectRatioTolerance * 1.2f
        }
        // The coarse live outline already passed every live check: keep it if refinement does not help.
        return when {
            plausible(refined) -> refined
            plausible(coarse) -> coarse
            else -> null
        }
    }

    /** Rejects degenerate output: a blank crop (no text, no texture) is a mis-detection, not a page. */
    private fun validate(img: RgbImage): String? {
        if (img.width < 16 || img.height < 16) return "output too small"
        val step = max(1, (img.width * img.height / 40_000))
        var n = 0; var sum = 0.0; var sq = 0.0
        var i = 0
        while (i < img.width * img.height) {
            val v = RgbImage.luma(img.pixels[i]).toDouble()
            sum += v; sq += v * v; n++
            i += step
        }
        val mean = sum / n
        val std = sqrt(max(0.0, sq / n - mean * mean))
        return if (std < MIN_OUTPUT_STD) "blank output (luma std ${(std * 10).roundToInt() / 10.0})" else null
    }

    private companion object {
        /** Handled by dedicated errors before the quality gate. */
        val NON_BLOCKING = setOf(PageQualityIssue.INCOMPLETE, PageQualityIssue.LOW_RESOLUTION)
        /** Pre-shrink when the warp would downsample more than this factor. */
        const val PRESHRINK_TRIGGER = 1.6f
        /** Keep this much more resolution than the output when pre-shrinking (bilinear needs ≥ 1:1). */
        const val PRESHRINK_MARGIN = 1.15f
        /** Luma standard deviation below which a crop is considered blank. */
        const val MIN_OUTPUT_STD = 2.0
    }
}

package com.mylo.vision.a4.processing

import com.mylo.vision.a4.classification.DocumentClassification
import com.mylo.vision.a4.classification.DocumentClassifier
import com.mylo.vision.a4.model.A4DetectionResult
import com.mylo.vision.image.GrayImage
import com.mylo.vision.a4.model.DocumentOutputMode
import com.mylo.vision.a4.model.ImageFormat
import com.mylo.vision.a4.model.PageOrientation
import com.mylo.vision.a4.model.TextLineDirection
import com.mylo.vision.a4.quality.PageQualityEvaluator
import com.mylo.vision.a4.session.NewPage
import com.mylo.vision.cv.KotlinVisionBackend
import com.mylo.vision.cv.VisionBackend
import com.mylo.vision.image.ImageCodec
import com.mylo.vision.image.RgbImage
import com.mylo.vision.image.platformImageCodec
import com.mylo.vision.model.OutputFormat
import kotlin.time.TimeSource

/** Output settings for processed pages. */
public data class PageOutputConfig(
    val format: ImageFormat = ImageFormat.JPEG,
    /** JPEG quality 1..100 (ignored for PNG). */
    val quality: Int = 95,
    val mode: DocumentOutputMode = DocumentOutputMode.COLOR,
    /** Long side cap of the output page; 2480 px ≈ A4 at 210 dpi (3508 = 300 dpi, ≈ 2× the pixels and time). */
    val maxLongSide: Int = 2480,
    val enhancement: EnhancementSettings = EnhancementSettings(),
    /** Keep the camera's original capture bytes (stored with the page). */
    val keepOriginalImage: Boolean = false,
    /** Thumbnail long side (JPEG) kept in memory for review screens. */
    val thumbnailLongSide: Int = 360,
) {
    init {
        require(quality in 1..100) { "quality must be 1..100" }
        require(maxLongSide >= 256 && thumbnailLongSide in 64..1024)
    }
}

/** Stage timings of one processed capture, ms. Measured, never estimated. */
public data class PageProcessingTimings(
    val decodeMs: Double,
    val cropMs: Double,
    val enhanceMs: Double,
    val encodeMs: Double,
    val totalMs: Double,
)

public sealed class PageProcessingResult {
    public class Success(public val page: NewPage, public val timings: PageProcessingTimings, public val cropTimings: CropTimings?) : PageProcessingResult()
    public class Failure(public val error: A4CropError) : PageProcessingResult()
}

/**
 * Capture → [NewPage]: decode, crop (Phase 3, quality-gated), detect text-line direction, enhance
 * (output mode), encode, thumbnail. Manual captures keep low-quality pages and, when no page outline
 * is found and [manualFallbackToFullImage] is set, keep the whole frame (flagged `isUncropped`).
 *
 * Not thread-safe (one capture at a time).
 */
public class A4PageProcessor(
    private val crop: A4CropConfig = A4CropConfig(),
    private val output: PageOutputConfig = PageOutputConfig(),
    private val manualFallbackToFullImage: Boolean = true,
    /**
     * Re-enforce the quality gate on automatic captures. Off by default: the live frames that triggered
     * the capture already passed it, and a second, stricter verdict on the still silently discarded
     * good pages. Problems found on the still are reported in the page's quality.
     */
    private val recheckQualityOnCapture: Boolean = false,
    /** Recognises the document type of cropped pages (null = off). */
    private val classifier: DocumentClassifier? = null,
    /** Rotate recognised pages upright. */
    private val autoRotateRecognized: Boolean = true,
    backend: VisionBackend = KotlinVisionBackend,
    private val codec: ImageCodec = platformImageCodec(),
) {
    private val cropper = A4PageCropper(crop.copy(maxOutputLongSide = output.maxLongSide.coerceAtLeast(crop.minOutputLongSide)), backend, codec)
    private val evaluator = PageQualityEvaluator(crop.detection.quality, backend.warper)

    public fun process(captured: ByteArray, hint: A4DetectionResult?, manual: Boolean): PageProcessingResult {
        val start = TimeSource.Monotonic.markNow()
        var lap = TimeSource.Monotonic.markNow()
        fun lapMs(): Double = (lap.elapsedNow().inWholeMicroseconds / 1000.0).also { lap = TimeSource.Monotonic.markNow() }

        val image = try {
            codec.decode(captured, crop.maxDecodeSide)
        } catch (e: Exception) {
            return PageProcessingResult.Failure(A4CropError.DecodeFailed)
        }
        val decodeMs = lapMs()
        try {
            val result = cropper.crop(image, hint, enforceQuality = !manual && recheckQualityOnCapture)
            val cropMs = lapMs()
            var page: RgbImage; var orientation: PageOrientation; val quality: com.mylo.vision.a4.model.PageQuality; val uncropped: Boolean; var cropTimings: CropTimings? = null
            var bounds: com.mylo.vision.model.Rect? = null
            when {
                result is A4CropResult.Success -> {
                    page = result.page.image; orientation = result.page.orientation; quality = result.page.quality
                    uncropped = false; cropTimings = result.page.timings; bounds = result.page.pageBounds
                }
                manual && manualFallbackToFullImage && result is A4CropResult.Failure && result.error !is A4CropError.DecodeFailed -> {
                    page = DocumentEnhancer.fit(image, output.maxLongSide).let { if (it === image) RgbImage(image.width, image.height, image.pixels.copyOf()) else it }
                    orientation = if (page.height >= page.width) PageOrientation.PORTRAIT else PageOrientation.LANDSCAPE
                    val gray = page.toGray()
                    quality = evaluator.evaluateRectified(gray, 1f, maxOf(page.width, page.height).toFloat(), crop.detection.quality.minCapturePageLongSidePx)
                    gray.data.fill(0)
                    uncropped = true
                }
                else -> return PageProcessingResult.Failure((result as A4CropResult.Failure).error)
            }
            // Document type + upright rotation, measured on the page itself (padding excluded).
            val match = if (uncropped) null else classifier?.let { c -> classify(c, page, bounds) }
            var rotatedBy = 0
            if (match?.typeId != null && autoRotateRecognized && match.rotationDegrees != 0) {
                val upright = DocumentEnhancer.rotate(page, match.rotationDegrees)
                bounds = bounds?.let { rotateRect(it, page.width, page.height, match.rotationDegrees) }
                page.wipe()
                page = upright
                orientation = if (page.height >= page.width) PageOrientation.PORTRAIT else PageOrientation.LANDSCAPE
                rotatedBy = match.rotationDegrees
            }
            val textLines = if (uncropped) TextLineDirection.UNKNOWN else DocumentEnhancer.textLineDirection(page)
            val enhanced = DocumentEnhancer.enhance(page, output.mode, output.enhancement)
            val enhanceMs = lapMs()
            val format = if (output.format == ImageFormat.PNG) OutputFormat.PNG else OutputFormat.JPEG
            val bytes = codec.encode(enhanced, format, output.quality)
            val thumb = thumbnail(enhanced)
            val encodeMs = lapMs()
            val newPage = NewPage(
                image = bytes, width = enhanced.width, height = enhanced.height, orientation = orientation,
                quality = quality, format = output.format, outputMode = output.mode, thumbnail = thumb,
                textLines = textLines, isUncropped = uncropped, original = if (output.keepOriginalImage) captured.copyOf() else null,
                pageBounds = bounds,
                documentType = match?.typeId, documentTypeScore = match?.score?.coerceAtLeast(0f) ?: 0f, autoRotatedDegrees = rotatedBy,
            )
            if (enhanced !== page) enhanced.wipe()
            page.wipe()
            val timings = PageProcessingTimings(decodeMs, cropMs, enhanceMs, encodeMs, start.elapsedNow().inWholeMicroseconds / 1000.0)
            return PageProcessingResult.Success(newPage, timings, cropTimings)
        } finally {
            image.wipe()
        }
    }

    /** Classifies the page inside [bounds] (the padded output's page rectangle) on a small copy. */
    private fun classify(c: DocumentClassifier, padded: RgbImage, bounds: com.mylo.vision.model.Rect?): DocumentClassification {
        val small = DocumentEnhancer.fit(padded, 720)
        val s = small.width.toFloat() / padded.width
        val b = bounds ?: com.mylo.vision.model.Rect(0f, 0f, padded.width.toFloat(), padded.height.toFloat())
        val x0 = (b.left * s).toInt().coerceIn(0, small.width - 1); val y0 = (b.top * s).toInt().coerceIn(0, small.height - 1)
        val x1 = (b.right * s).toInt().coerceIn(x0 + 1, small.width); val y1 = (b.bottom * s).toInt().coerceIn(y0 + 1, small.height)
        val w = x1 - x0; val h = y1 - y0
        val tight = GrayImage(w, h, ByteArray(w * h) { i -> RgbImage.luma(small.pixels[(y0 + i / w) * small.width + x0 + i % w]).toByte() })
        if (small !== padded) small.wipe()
        return c.classify(tight).also { tight.data.fill(0) }
    }

    /** Small JPEG for review screens. */
    public fun thumbnail(img: RgbImage): ByteArray {
        val small = DocumentEnhancer.fit(img, output.thumbnailLongSide)
        return codec.encode(small, OutputFormat.JPEG, 80).also { if (small !== img) small.wipe() }
    }

    /** Re-encodes a stored page rotated by [degrees] clockwise. Returns (bytes, width, height, thumbnail). */
    public fun rotate(encoded: ByteArray, format: ImageFormat, degrees: Int): RotatedPage {
        val img = codec.decode(encoded, Int.MAX_VALUE)
        val rotated = DocumentEnhancer.rotate(img, degrees)
        img.wipe()
        val fmt = if (format == ImageFormat.PNG) OutputFormat.PNG else OutputFormat.JPEG
        val out = RotatedPage(codec.encode(rotated, fmt, output.quality), rotated.width, rotated.height, thumbnail(rotated))
        rotated.wipe()
        return out
    }
}

public class RotatedPage(public val image: ByteArray, public val width: Int, public val height: Int, public val thumbnail: ByteArray)

/** [r] (inside a w x h image) after rotating the image clockwise by [degrees] (multiple of 90). */
internal fun rotateRect(r: com.mylo.vision.model.Rect, w: Int, h: Int, degrees: Int): com.mylo.vision.model.Rect =
    when (((degrees % 360) + 360) % 360) {
        90 -> com.mylo.vision.model.Rect(h - r.bottom, r.left, h - r.top, r.right)
        180 -> com.mylo.vision.model.Rect(w - r.right, h - r.bottom, w - r.left, h - r.top)
        270 -> com.mylo.vision.model.Rect(r.top, w - r.right, r.bottom, w - r.left)
        else -> r
    }

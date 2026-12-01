package com.mylo.vision.processing

import com.mylo.vision.api.ScannerConfig
import com.mylo.vision.image.ImageCodec
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.RgbImage
import com.mylo.vision.model.OutputFormat
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.ProcessedDocument
import com.mylo.vision.model.ProcessingTimings
import com.mylo.vision.model.QualityIssue
import com.mylo.vision.model.ScanError
import com.mylo.vision.model.ScanResult
import com.mylo.vision.pipeline.DocumentDetector
import com.mylo.vision.pipeline.SourceKind
import com.mylo.vision.cv.PerspectiveWarper
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.time.TimeSource

/**
 * Turns a full-resolution still image into the final [ProcessedDocument]:
 * detect + refine on the capture itself (live-frame corners are not reused blindly because the
 * capture is a different frame), validate, perspective-correct, crop, orient, enhance, encode.
 */
public class DocumentProcessor(
    private val config: ScannerConfig,
    private val detector: DocumentDetector,
    private val warper: PerspectiveWarper,
    private val codec: ImageCodec,
) {
    /** @param requiredSide reject a capture of the other side (null accepts both). */
    public fun process(image: RgbImage, encodedOriginal: ByteArray? = null, requiredSide: DocumentSide? = null, decodeMs: Long = 0): ScanResult {
        var mark = TimeSource.Monotonic.markNow()
        fun lap(): Long = mark.elapsedNow().inWholeMilliseconds.also { mark = TimeSource.Monotonic.markNow() }

        val outcome = detector.detect(image, SourceKind.CAPTURE)
        val detectMs = lap()
        val detection = outcome.result ?: return ScanResult.Failure(ScanError.NoDocumentFound)
        val quadPx = outcome.quadPx ?: return ScanResult.Failure(ScanError.NoDocumentFound)
        val quality = detection.quality ?: return ScanResult.Failure(ScanError.Internal("quality not evaluated"), detection)

        if (config.quality.requireCompleteDocument && !detection.isComplete) {
            return ScanResult.Failure(ScanError.DocumentIncomplete, detection)
        }
        if (requiredSide != null && detection.side != requiredSide) return ScanResult.Failure(ScanError.WrongSide, detection)
        // Resolution is judged against the capture requirement; everything else must be acceptable.
        val blocking = quality.issues - QualityIssue.LOW_RESOLUTION
        if (blocking.isNotEmpty() || quality.resolutionScore < config.quality.minimumResolution * 0.5f) {
            return ScanResult.Failure(ScanError.LowQuality(quality), detection)
        }

        val profile = config.documentProfile
        val docWidth = quadPx.meanWidth()
        val outW = min(config.output.maxOutputWidth, docWidth.roundToInt()).coerceAtLeast(64)
        val outH = (outW / profile.aspectRatio).roundToInt()
        val processing = config.imageProcessing
        val cropped = if (processing.autoCrop && processing.perspectiveCorrection) {
            warper.warpRgb(image, quadPx, outW, outH)
        } else image
        val warpMs = lap()

        // Output image: optionally padded with the card's real surroundings.
        val padPx = (outW * config.output.padding).roundToInt()
        val framed = if (padPx > 0 && cropped !== image) {
            val h = com.mylo.vision.geometry.Homography.rectToQuad(outW, outH, quadPx)
            val p = padPx.toDouble()
            val padded = com.mylo.vision.model.Quad(
                h.map(-p, -p), h.map(outW - 1 + p, -p), h.map(outW - 1 + p, outH - 1 + p), h.map(-p, outH - 1 + p),
            )
            warper.warpRgb(image, padded, outW + 2 * padPx, outH + 2 * padPx, config.output.paddingColor)
        } else cropped
        val enhanced = ImageEnhancer.enhance(framed, processing.enhancement)
        val enhanceMs = lap()
        val validateMs = lap()

        val encoded = encodeWithinBudget(enhanced)
        val bytes = encoded.bytes
        val original = if (config.output.keepOriginal) encodedOriginal ?: codec.encode(image, config.output.format, config.output.jpegQuality) else null
        val encodeMs = lap()
        // Drop intermediate pixel buffers early: they contain personal data.
        if (enhanced !== image) enhanced.wipe()
        if (framed !== image && framed !== enhanced) framed.wipe()
        if (cropped !== image && cropped !== enhanced && cropped !== framed) cropped.wipe()

        val doc = ProcessedDocument(
            image = bytes,
            originalImage = original,
            format = config.output.format,
            width = encoded.width,
            height = encoded.height,
            side = detection.side,
            quality = quality,
            corners = detection.corners,
            classificationConfidence = detection.classificationConfidence,
            timings = ProcessingTimings(decodeMs, detectMs, warpMs, enhanceMs, validateMs, encodeMs),
            cardBounds = (if (framed === cropped) com.mylo.vision.model.Rect(0f, 0f, enhanced.width.toFloat(), enhanced.height.toFloat())
            else com.mylo.vision.model.Rect(padPx.toFloat(), padPx.toFloat(), (padPx + outW).toFloat(), (padPx + outH).toFloat()))
                .let { r -> val s = encoded.width.toFloat() / enhanced.width; if (s == 1f) r else com.mylo.vision.model.Rect(r.left * s, r.top * s, r.right * s, r.bottom * s) },
        )
        return ScanResult.Success(doc, detection)
    }

    private class Encoded(val bytes: ByteArray, val width: Int, val height: Int)

    /**
     * Encodes at the configured quality; over [com.mylo.vision.api.OutputConfig.maxBytes], re-encodes the
     * same in-memory pixels at lower qualities, then smaller sizes. Rejected encodes are zeroed.
     */
    private fun encodeWithinBudget(image: RgbImage): Encoded {
        val out = config.output
        val first = codec.encode(image, out.format, out.jpegQuality)
        val max = out.maxBytes
        if (max == null || first.size <= max || out.format != OutputFormat.JPEG) return Encoded(first, image.width, image.height)
        first.fill(0)
        for (q in BUDGET_QUALITIES) {
            if (q >= out.jpegQuality) continue
            val b = codec.encode(image, OutputFormat.JPEG, q)
            if (b.size <= max) return Encoded(b, image.width, image.height)
            b.fill(0)
        }
        var img = image
        try {
            while (img.width > MIN_BUDGET_WIDTH) {
                val smaller = ImageOps.resize(img, (img.width * 0.85f).toInt(), (img.height * 0.85f).toInt())
                if (img !== image) img.wipe()
                img = smaller
                val b = codec.encode(img, OutputFormat.JPEG, 70)
                if (b.size <= max) return Encoded(b, img.width, img.height)
                b.fill(0)
            }
            return Encoded(codec.encode(img, OutputFormat.JPEG, 60), img.width, img.height)
        } finally {
            if (img !== image) img.wipe()
        }
    }

    private companion object {
        val BUDGET_QUALITIES = intArrayOf(92, 85, 78, 70, 60)
        const val MIN_BUDGET_WIDTH = 480
    }
}

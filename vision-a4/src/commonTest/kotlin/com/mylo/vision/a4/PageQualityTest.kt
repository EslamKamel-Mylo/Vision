package com.mylo.vision.a4

import com.mylo.vision.a4.detection.A4PageDetector
import com.mylo.vision.a4.detection.A4SourceKind
import com.mylo.vision.a4.model.PageQuality
import com.mylo.vision.a4.model.PageQualityIssue
import com.mylo.vision.a4.processing.A4CropError
import com.mylo.vision.a4.processing.A4CropResult
import com.mylo.vision.a4.processing.A4PageCropper
import com.mylo.vision.a4.quality.PageQualityEvaluator
import com.mylo.vision.a4.quality.PageQualityMetrics
import com.mylo.vision.image.GrayImage
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Each validator is checked against a controlled degradation of the same synthetic page.
 * Synthetic print is sharper and cleaner than any real capture, so these tests check that each
 * validator reacts to its own defect (and not to the others); they do not calibrate real-world thresholds.
 */
class PageQualityTest {
    private val w = 1500
    private val h = 2000
    private val pageW = 1300f
    private val quad: Quad = A4Synthetic.rotatedRect(w / 2f, h / 2f, pageW, pageW * sqrt(2f), 0f)
    private val pageLeft = w / 2f - pageW / 2f
    private val evaluator = PageQualityEvaluator()

    private fun clean(paperLuma: Int = 225): GrayImage = A4Synthetic.scene(w, h, quad, paperLuma = paperLuma)

    private fun evaluate(img: GrayImage): PageQuality = evaluator.evaluate(img, quad, evaluator.config.minCapturePageLongSidePx)

    private fun GrayImage.mapPixels(f: (x: Int, y: Int, v: Int) -> Int): GrayImage {
        val out = GrayImage(width, height)
        for (y in 0 until height) for (x in 0 until width) out[x, y] = f(x, y, this[x, y])
        return out
    }

    /** Separable box blur of radius [r], applied twice (≈ Gaussian, σ ≈ 0.8 r). */
    private fun blur(img: GrayImage, r: Int): GrayImage {
        if (r == 0) return img
        var cur = img
        repeat(2) {
            val tmp = GrayImage(cur.width, cur.height)
            for (y in 0 until cur.height) for (x in 0 until cur.width) {
                var s = 0; for (k in -r..r) s += cur[(x + k).coerceIn(0, cur.width - 1), y]; tmp[x, y] = s / (2 * r + 1)
            }
            val out = GrayImage(cur.width, cur.height)
            for (y in 0 until cur.height) for (x in 0 until cur.width) {
                var s = 0; for (k in -r..r) s += tmp[x, (y + k).coerceIn(0, cur.height - 1)]; out[x, y] = s / (2 * r + 1)
            }
            cur = out
        }
        return cur
    }

    private fun round3(v: Float): Float = kotlin.math.round(v * 1000f) / 1000f

    /** Horizontal motion blur of [length] px on the pixels with x ≥ [fromX] only (a smeared part of the page). */
    private fun smearFrom(img: GrayImage, fromX: Int, length: Int): GrayImage = img.mapPixels { x, y, v ->
        if (x < fromX) v else { var s = 0; for (k in 0 until length) s += img[(x + k - length / 2).coerceIn(0, img.width - 1), y]; s / length }
    }

    @Test fun partlySmearedPageIsBlurry() {
        val base = clean()
        // The right third of the page smeared by ≈ 1 % of its width (shake / focus during the exposure).
        val third = (pageLeft + pageW * 2 / 3).toInt()
        val partly = evaluate(smearFrom(base, third, 14))
        val whole = PageQualityMetrics.measure(GrayImageWarp.rectify(smearFrom(base, third, 14), quad, 566, 800), evaluator.config, regions = true)
        println("partly smeared: blur ${whole.blurLevel} regional ${whole.regionalBlurLevel} -> $partly")
        assertTrue(PageQualityIssue.BLURRY in partly.issues, "partly smeared page not refused: $partly")
        // The untouched page stays sharp.
        val clean = evaluate(base)
        assertFalse(PageQualityIssue.BLURRY in clean.issues)
    }

    @Test fun cleanPageIsAcceptable() {
        val q = evaluate(clean())
        println("clean: $q")
        assertTrue(q.isAcceptable, "issues ${q.issues}")
        assertTrue(q.overallScore > 0.9f)
    }

    @Test fun blurIsDetectedAndCalibrationTableIsPrinted() {
        val base = clean()
        val levels = listOf(0, 1, 2, 3, 4, 6, 8).associateWith { r ->
            val img = blur(base, r)
            val m = PageQualityMetrics.measure(GrayImageWarp.rectify(img, quad, 566, 800), evaluator.config)
            m.blurLevel to evaluate(img)
        }
        println("blur radius (source px) -> re-blur level at 800 px, sharpness score")
        levels.forEach { (r, v) -> println("  r=$r  blur=${round3(v.first)}  sharpness=${round3(v.second.sharpnessScore)}") }
        assertFalse(PageQualityIssue.BLURRY in levels.getValue(0).second.issues)
        assertTrue(PageQualityIssue.BLURRY in levels.getValue(8).second.issues, "heavy blur not detected")
        // Monotonic: more blur never looks sharper.
        val b = levels.values.map { it.first }
        assertTrue(b.zipWithNext().all { (a, c) -> c >= a - 0.01f }, "blur level not monotonic: $b")
    }

    @Test fun underexposureIsTooDark() {
        val q = evaluate(clean().mapPixels { _, _, v -> v * 3 / 10 })
        assertTrue(PageQualityIssue.TOO_DARK in q.issues, "issues ${q.issues}")
    }

    @Test fun washedOutPrintIsLowContrast() {
        // Contrast is report-only by default; opt in to blocking.
        val strict = PageQualityEvaluator(com.mylo.vision.a4.quality.PageQualityConfig(minimumContrast = 0.4f))
        val q = strict.evaluate(clean().mapPixels { _, _, v -> 200 + (v - 200) / 5 }, quad, 1200)
        assertTrue(PageQualityIssue.LOW_CONTRAST in q.issues, "issues ${q.issues}")
        assertFalse(PageQualityIssue.TOO_DARK in q.issues)
    }

    @Test fun specularHotspotIsGlare() {
        val q = evaluate(clean().mapPixels { x, y, v ->
            // ≈ 20 % of the page washed out (GLARE is reported above 15 %; real overhead light reached 11 %).
            val dx = (x - 750f) / 360f; val dy = (y - 900f) / 420f
            if (dx * dx + dy * dy <= 1f) 255 else v
        })
        assertTrue(PageQualityIssue.GLARE in q.issues, "issues ${q.issues} glare=${q.glareScore}")
        assertFalse(PageQualityIssue.SHADOW in q.issues)
    }

    @Test fun nearWhitePaperIsNotGlare() {
        val q = evaluate(clean(paperLuma = 253))
        assertFalse(PageQualityIssue.GLARE in q.issues, "issues ${q.issues}")
    }

    @Test fun castShadowIsDetected() {
        val shadowEdge = pageLeft + pageW * 0.35f
        val q = evaluate(clean().mapPixels { x, _, v -> if (x < shadowEdge) v * 55 / 100 else v })
        assertTrue(PageQualityIssue.SHADOW in q.issues, "issues ${q.issues} shadow=${q.shadowScore}")
        assertFalse(PageQualityIssue.GLARE in q.issues)
    }

    @Test fun softVignetteIsNotAShadow() {
        // Gradual 20 % fall-off towards the corners (typical lens vignetting / lamp falloff).
        val q = evaluate(clean().mapPixels { x, y, v ->
            val dx = (x - w / 2f) / (w / 2f); val dy = (y - h / 2f) / (h / 2f)
            (v * (1f - 0.2f * (dx * dx + dy * dy) / 2f)).toInt()
        })
        assertFalse(PageQualityIssue.SHADOW in q.issues, "issues ${q.issues}")
    }

    @Test fun partialPageIsIncomplete() {
        val outside = Quad(Point(100f, 300f), Point(1400f, 300f), Point(1400f, 2140f), Point(100f, 2140f))
        val q = evaluator.evaluate(clean(), outside, 1200)
        assertTrue(PageQualityIssue.INCOMPLETE in q.issues)
        assertTrue(q.completenessScore < 1f)
    }

    @Test fun smallPageIsLowResolution() {
        val q = evaluator.evaluate(clean(), quad, requiredLongSidePx = 4000)
        assertTrue(PageQualityIssue.LOW_RESOLUTION in q.issues)
        assertTrue(q.resolutionScore < 0.5f)
    }

    @Test fun detectorReportsQualityForLiveAndStill() {
        val img = clean()
        val detector = A4PageDetector()
        val still = assertNotNull(detector.detect(img, A4SourceKind.STILL).result)
        val live = assertNotNull(detector.detect(img, A4SourceKind.LIVE_FRAME).result)
        assertTrue(assertNotNull(still.quality).isAcceptable)
        assertTrue(assertNotNull(live.quality).isAcceptable)
    }

    @Test fun cropperRejectsGlare() {
        val img = clean().mapPixels { x, y, v ->
            val dx = (x - 750f) / 360f; val dy = (y - 1100f) / 420f
            if (dx * dx + dy * dy <= 1f) 255 else v
        }
        val r = A4PageCropper().crop(A4Synthetic.toRgb(img))
        assertIs<A4CropResult.Failure>(r)
        val e = assertIs<A4CropError.LowQuality>(r.error)
        assertTrue(PageQualityIssue.GLARE in e.quality.issues)
    }

    @Test fun cleanCropCarriesQuality() {
        val r = A4PageCropper().crop(A4Synthetic.toRgb(clean()))
        val page = assertIs<A4CropResult.Success>(r).page
        assertTrue(page.quality.isAcceptable)
    }
}

/** Test-only rectification helper. */
internal object GrayImageWarp {
    fun rectify(img: GrayImage, quad: Quad, w: Int, h: Int): GrayImage =
        com.mylo.vision.cv.KotlinPerspectiveWarper.warpLuma(img, quad, w, h)
}

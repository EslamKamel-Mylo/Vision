package com.mylo.vision.a4.quality

import com.mylo.vision.a4.detection.PageCorners
import com.mylo.vision.a4.model.PageOrientation
import com.mylo.vision.a4.model.PageQuality
import com.mylo.vision.a4.model.PageQualityIssue
import com.mylo.vision.cv.KotlinPerspectiveWarper
import com.mylo.vision.cv.PerspectiveWarper
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.LumaSource
import com.mylo.vision.model.Quad
import com.mylo.vision.quality.QualityMetrics
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Thresholds for the page validators. Each `minimum*` is the score below which the matching
 * [PageQualityIssue] is raised; set it to 0 to disable that validator.
 *
 * Provenance of the defaults (see docs/A4_SCANNER_PLAN.md, Phase 4):
 * - sharpness levels come from the ID scanner's calibration on 28 **real** phone photos
 *   (docs/CALIBRATION.md) and were checked against synthetically blurred A4 pages; they still need
 *   checking on real A4 photos;
 * - luminance / contrast / glare / shadow limits are reasoned defaults checked only on synthetic
 *   degradations. Re-calibrate with real captures before production.
 */
public data class PageQualityConfig(
    /** Long side of the rectified page the metrics are measured on (capped by the page's real size). */
    val measureLongSide: Int = 800,
    /**
     * Live frames are a pre-check (the capture is re-checked at [measureLongSide]); measuring them on a
     * smaller rectified page cuts the per-frame cost ≈ 2.8× while holding still.
     */
    val liveMeasureLongSide: Int = 480,
    /**
     * Live frames: re-blur level at/below which sharpness = 1, and at/above which it = 0. Lenient on
     * purpose: a 640×480 preview frame cannot show the blur that matters on the full-resolution still.
     */
    val sharpBlurLevel: Float = 0.30f,
    val blurryBlurLevel: Float = 0.50f,
    /**
     * The still capture (measured on the page rectified to [measureLongSide]): sharpness = 1 at/below,
     * 0 at/above; BLURRY above the midpoint with the default [minimumSharpness]. Calibrated on 88 real
     * contract photos, which all scored ≤ 0.153, and on the same pages with synthetic hand-shake: a smear
     * of 0.3 % of the page's long side (≈ 1 mm, 7 px at 2480 px) scored 0.15–0.21, 0.6 % scored 0.18–0.28.
     * BLURRY above 0.17 refuses most 0.3 % and nearly all 0.6 % shakes and accepts every real photo.
     */
    val captureSharpBlurLevel: Float = 0.14f,
    val captureBlurryBlurLevel: Float = 0.20f,
    /**
     * The still capture, part of the page: blur level of the blurriest spot (see
     * [PageQualityMetrics.regionalBlurLevel]); sharpness = 1 at/below, 0 at/above (BLURRY above 0.23).
     * Catches a page that is sharp overall but smeared in one part (hand shake during the exposure, a
     * corner out of focus), which the whole-page level averages away. On 84 real contract photos (KYC,
     * C1, C2, PN) the blurriest spot scored ≤ 0.221; field captures with a smeared part scored 0.27–0.40.
     */
    val captureRegionSharpBlurLevel: Float = 0.21f,
    val captureRegionBlurryBlurLevel: Float = 0.25f,
    /** A grid cell counts as print for the regional check when its 95th − 5th percentile luminance reaches this. */
    val regionMinContrast: Int = 40,
    /** Comfortable range of the paper (background) luminance. */
    val minPaperLuma: Float = 100f,
    val maxPaperLuma: Float = 250f,
    /** Paper − ink luminance difference mapped to contrastScore 0 and 1. */
    val lowContrast: Float = 30f,
    val goodContrast: Float = 90f,
    /** Glare: luminance treated as saturated, and how much brighter than the paper a hotspot must be. */
    val glareSaturation: Int = 250,
    val glareMinExcess: Float = 12f,
    /**
     * Fraction of the page covered by glare at which glareScore reaches 0 (GLARE is reported at half of
     * it with the default [minimumGlare]). Calibrated on 84 real contract photos that were all readable:
     * overhead office light covered up to 11 % of the page (median 0, 90th percentile 6.6 %); the former
     * 4 % (GLARE above 2 %) held 24 of them forever. 0.30 reports GLARE above 15 %.
     */
    val maxGlareFraction: Float = 0.30f,
    /** A block is shadowed when its paper level is below this fraction of the page's bright paper level. */
    val shadowRatio: Float = 0.70f,
    /** Fraction of the page in shadow at which shadowScore reaches 0. */
    val maxShadowFraction: Float = 0.20f,
    /**
     * Live frames: the page's long side must reach this fraction of the frame's long side (the still
     * capture, not the analysis stream, provides the reading resolution). Relative so it works with any
     * analysis stream, e.g. CameraX's default 640×480. With an 8 MP capture, 0.5 ≈ 1630 px page height.
     */
    val minLivePageFraction: Float = 0.5f,
    /** Live frames: absolute floor in source pixels (below this detection itself is unreliable). */
    val minLivePageLongSidePx: Int = 200,
    /** Required page long side (source pixels) on the full-resolution capture for a resolution score of 1. */
    val minCapturePageLongSidePx: Int = 1200,
    val minimumSharpness: Float = 0.5f,
    val minimumBrightness: Float = 0.5f,
    /**
     * 0 = contrast is measured and reported but never blocks capture. Real photos of faint pencil
     * writing scored the same as a washed-out print (≈ 0.05), so contrast cannot tell a bad photo
     * from a light document. Set e.g. 0.4 to block washed-out captures of printed pages.
     */
    val minimumContrast: Float = 0f,
    val minimumGlare: Float = 0.5f,
    val minimumShadow: Float = 0.5f,
    val minimumCompleteness: Float = 1f,
    val minimumResolution: Float = 1f,
    /** Corner margin for completeness (fraction of the frame size); see `A4DetectionConfig.completenessMargin`. */
    val completenessMargin: Float = 0f,
) {
    init {
        require(measureLongSide >= 200 && liveMeasureLongSide >= 200) { "measureLongSide too small" }
        require(blurryBlurLevel > sharpBlurLevel && captureBlurryBlurLevel > captureSharpBlurLevel &&
            captureRegionBlurryBlurLevel > captureRegionSharpBlurLevel) { "blurry level must exceed sharp level" }
        require(maxPaperLuma > minPaperLuma && goodContrast > lowContrast) { "invalid luminance ranges" }
        require(maxGlareFraction > 0f && maxShadowFraction > 0f)
        require(minLivePageFraction in 0f..1f) { "minLivePageFraction must be in [0, 1]" }
    }
}

/** Raw measurements of the independent validators on a rectified page. */
public data class PageMeasurements(
    /** Re-blur blur level in [0, 1], higher = blurrier. */
    val blurLevel: Float,
    /** Median over blocks of the per-block 90th-percentile luminance (≈ paper colour). */
    val paperLuma: Float,
    /** 2nd percentile of the page luminance (≈ ink colour). */
    val inkLuma: Float,
    val glareFraction: Float,
    val shadowFraction: Float,
    /** Blur level of the blurriest region of the page ([PageQualityMetrics.regionalBlurLevel]); 0 = not measured. */
    val regionalBlurLevel: Float = 0f,
)

/** Independent page validators. Each works on a rectified grayscale page and returns a raw measurement. */
public object PageQualityMetrics {

    /** Focus / motion blur: re-blur metric (Crété-Roffet 2007), reused from the ID scanner's calibration. */
    public fun blurLevel(page: GrayImage): Float = QualityMetrics.reblurBlur(page, margin = 0.04f)

    /**
     * Blur of the blurriest spot of the page. The page is split into an 8×6 grid (6×8 portrait, cells
     * ≈ 26 mm); cells without print (blank paper) are skipped. For every 2×2 block of cells the second
     * blurriest print cell is kept, so one naturally soft cell (a large logo, a photo, handwriting) is not
     * enough: a smeared spot spans at least two neighbouring cells. Returns the highest such level, 0 when
     * no block holds two print cells.
     */
    public fun regionalBlurLevel(page: GrayImage, minContrast: Int = 40): Float {
        val landscape = page.width > page.height
        val cols = if (landscape) 8 else 6; val rows = if (landscape) 6 else 8
        val tw = page.width / cols; val th = page.height / rows
        if (tw < 32 || th < 32) return 0f
        val levels = FloatArray(cols * rows) { -1f }
        val cell = GrayImage(tw, th)
        // The paper's luminance (80th percentile): a cell that is mostly darker than that is not paper (the edge
        // of the crop caught the desk, a laptop, a hand) and its soft edges say nothing about the print's focus.
        val hist = IntArray(256)
        for (v in page.data) hist[v.toInt() and 0xFF]++
        var acc = 0; var paperLuma = 255
        for (i in 0..255) { acc += hist[i]; if (acc >= 0.8 * page.data.size) { paperLuma = i; break } }
        val floor = (paperLuma * 0.6).toInt()
        for (r in 0 until rows) for (c in 0 until cols) {
            val x0 = page.width * c / cols; val y0 = page.height * r / rows
            for (y in 0 until th) page.data.copyInto(cell.data, y * tw, (y0 + y) * page.width + x0, (y0 + y) * page.width + x0 + tw)
            // The outermost ring is where a crop that overshoots the page shows the desk or a laptop edge.
            if (r == 0 || c == 0 || r == rows - 1 || c == cols - 1) continue
            var onPaper = 0
            for (v in cell.data) if ((v.toInt() and 0xFF) >= floor) onPaper++
            if (onPaper < 0.6 * cell.data.size) continue
            if (QualityMetrics.exposure(cell, 0.05f).contrast >= minContrast) levels[r * cols + c] = QualityMetrics.reblurBlur(cell, 0.05f)
        }
        cell.data.fill(0) // contract content
        var worst = 0f
        for (r in 0 until rows - 1) for (c in 0 until cols - 1) {
            // Second highest of the block's print cells (−1 = no print).
            var first = -1f; var second = -1f
            for (i in intArrayOf(r * cols + c, r * cols + c + 1, (r + 1) * cols + c, (r + 1) * cols + c + 1)) {
                val v = levels[i]
                if (v > first) { second = first; first = v } else if (v > second) second = v
            }
            worst = max(worst, second)
        }
        return worst
    }

    /**
     * Paper level, ink level, glare and shadow fractions in one pass over a block grid.
     * @param regions also measure [regionalBlurLevel] (still captures; skipped on live frames).
     */
    public fun measure(page: GrayImage, config: PageQualityConfig, regions: Boolean = false): PageMeasurements {
        val w = page.width; val h = page.height
        val mx = (w * 0.03f).toInt(); val my = (h * 0.03f).toInt()
        val iw = w - 2 * mx; val ih = h - 2 * my

        // Global histogram (ink level).
        val hist = IntArray(256); var n = 0
        for (y in my until my + ih) for (x in mx until mx + iw) { hist[page[x, y]]++; n++ }
        val ink = percentile(hist, max(1, n), 0.02f).toFloat()

        // Coarse grid: per-block paper level (90th percentile is robust to text covering < 10 % of a block).
        // 8 x 11 blocks on a portrait page (≈ 26 mm squares), 11 x 8 on a landscape one.
        val cols = (if (h > w) 8 else 11).coerceAtMost(iw / 8).coerceAtLeast(1)
        val rows = (if (h > w) 11 else 8).coerceAtMost(ih / 8).coerceAtLeast(1)
        val paperBlocks = FloatArray(cols * rows)
        val bh = IntArray(256)
        for (r in 0 until rows) for (c in 0 until cols) {
            bh.fill(0); var bn = 0
            val x0 = mx + iw * c / cols; val x1 = mx + iw * (c + 1) / cols
            val y0 = my + ih * r / rows; val y1 = my + ih * (r + 1) / rows
            for (y in y0 until y1) for (x in x0 until x1) { bh[page[x, y]]++; bn++ }
            paperBlocks[r * cols + c] = percentile(bh, max(1, bn), 0.90f).toFloat()
        }
        val sortedPaper = paperBlocks.sorted()
        val paper = sortedPaper[sortedPaper.size / 2]
        val brightRef = sortedPaper[((sortedPaper.size - 1) * 0.9f).roundToInt()]
        val shadowFraction = paperBlocks.count { it < brightRef * config.shadowRatio }.toFloat() / paperBlocks.size

        // Glare: small blocks that are mostly saturated AND clearly brighter than the paper. A page whose
        // paper is itself near white is overexposure (brightness), not glare.
        val b = max(8, min(w, h) / 50)
        val gc = iw / b; val gr = ih / b
        var glareBlocks = 0; var total = 0
        for (r in 0 until gr) for (c in 0 until gc) {
            var sat = 0; var sum = 0
            val x0 = mx + c * b; val y0 = my + r * b
            for (y in y0 until y0 + b) for (x in x0 until x0 + b) { val v = page[x, y]; sum += v; if (v >= config.glareSaturation) sat++ }
            total++
            if (sat * 2 >= b * b && sum.toFloat() / (b * b) > paper + config.glareMinExcess) glareBlocks++
        }
        val glare = if (total == 0) 0f else glareBlocks.toFloat() / total
        val regional = if (regions) regionalBlurLevel(page, config.regionMinContrast) else 0f
        return PageMeasurements(blurLevel(page), paper, ink, glare, shadowFraction, regional)
    }

    private fun percentile(hist: IntArray, n: Int, p: Float): Int {
        val target = (n * p).toInt(); var acc = 0
        for (v in 0 until 256) { acc += hist[v]; if (acc > target) return v }
        return 255
    }
}

/**
 * Turns [PageMeasurements] into a [PageQuality] according to [PageQualityConfig].
 * Stateless and thread-safe.
 */
public class PageQualityEvaluator(
    public val config: PageQualityConfig = PageQualityConfig(),
    private val warper: PerspectiveWarper = KotlinPerspectiveWarper,
) {
    /**
     * Rectifies the page from [source] and evaluates it.
     *
     * @param quadPx page corners in [source] upright pixels (TL, TR, BR, BL in image space).
     * @param requiredLongSidePx page long side needed for resolutionScore = 1.
     * @param still the source is a still capture (strict sharpness levels), not a live preview frame.
     */
    public fun evaluate(source: LumaSource, quadPx: Quad, requiredLongSidePx: Int, measureLongSide: Int = config.measureLongSide, still: Boolean = true): PageQuality {
        val c = quadPx.corners
        val pageLong = (0 until 4).maxOf { c[it].distanceTo(c[(it + 1) % 4]) }
        // Measure at the page's real resolution at most: upsampling would fake blur.
        val long = min(measureLongSide.toFloat(), pageLong).roundToInt().coerceAtLeast(64)
        val short = (long / 1.41421356f).roundToInt()
        val portrait = PageCorners.orientation(quadPx, ambiguity = 0f) != PageOrientation.LANDSCAPE
        val page = warper.warpLuma(source, quadPx, if (portrait) short else long, if (portrait) long else short)
        val completeness = PageCorners.completeness(quadPx, source.uprightWidth, source.uprightHeight, config.completenessMargin)
        val quality = evaluateRectified(page, completeness, pageLong, requiredLongSidePx, still)
        page.data.fill(0) // contract content
        return quality
    }

    /** Evaluates an already rectified page (e.g. the final crop, converted to gray). */
    public fun evaluateRectified(page: GrayImage, completeness: Float, pageLongSidePx: Float, requiredLongSidePx: Int, still: Boolean = true): PageQuality {
        val m = PageQualityMetrics.measure(page, config, regions = still)
        val issues = LinkedHashSet<PageQualityIssue>()

        val sharpLevel = if (still) config.captureSharpBlurLevel else config.sharpBlurLevel
        val blurryLevel = if (still) config.captureBlurryBlurLevel else config.blurryBlurLevel
        var sharp = ((blurryLevel - m.blurLevel) / (blurryLevel - sharpLevel)).coerceIn(0f, 1f)
        if (still) {
            // Part of the page smeared (shake during the exposure, an edge out of focus).
            val region = ((config.captureRegionBlurryBlurLevel - m.regionalBlurLevel) /
                (config.captureRegionBlurryBlurLevel - config.captureRegionSharpBlurLevel)).coerceIn(0f, 1f)
            sharp = min(sharp, region)
        }
        if (sharp < config.minimumSharpness) issues += PageQualityIssue.BLURRY

        val brightness = when {
            m.paperLuma < config.minPaperLuma -> (m.paperLuma / config.minPaperLuma).pow(2)
            m.paperLuma > config.maxPaperLuma -> ((255f - m.paperLuma) / (255f - config.maxPaperLuma)).coerceIn(0f, 1f)
            else -> 1f
        }
        if (brightness < config.minimumBrightness) {
            issues += if (m.paperLuma < config.minPaperLuma) PageQualityIssue.TOO_DARK else PageQualityIssue.TOO_BRIGHT
        }

        val contrast = ((m.paperLuma - m.inkLuma - config.lowContrast) / (config.goodContrast - config.lowContrast)).coerceIn(0f, 1f)
        if (contrast < config.minimumContrast) issues += PageQualityIssue.LOW_CONTRAST

        val glare = (1f - m.glareFraction / config.maxGlareFraction).coerceIn(0f, 1f)
        if (glare < config.minimumGlare) issues += PageQualityIssue.GLARE

        val shadow = (1f - m.shadowFraction / config.maxShadowFraction).coerceIn(0f, 1f)
        if (shadow < config.minimumShadow) issues += PageQualityIssue.SHADOW

        if (completeness < config.minimumCompleteness) issues += PageQualityIssue.INCOMPLETE

        val resolution = (pageLongSidePx / requiredLongSidePx.coerceAtLeast(1)).coerceIn(0f, 1f)
        if (resolution < config.minimumResolution) issues += PageQualityIssue.LOW_RESOLUTION

        val overall = weightedGeometricMean(
            floatArrayOf(sharp, brightness, contrast, glare, shadow, completeness, resolution),
            floatArrayOf(3f, 2f, 2f, 2f, 1.5f, 2f, 1f),
        )
        return PageQuality(sharp, brightness, contrast, glare, shadow, completeness, resolution, overall, issues.isEmpty(), issues)
    }

    private fun weightedGeometricMean(v: FloatArray, w: FloatArray): Float {
        var s = 0.0; var ws = 0.0
        for (i in v.indices) { s += w[i] * ln(max(v[i], 1e-3f).toDouble()); ws += w[i] }
        return exp(s / ws).toFloat()
    }
}

package com.mylo.vision.quality

import com.mylo.vision.api.QualityConfig
import com.mylo.vision.image.GrayImage
import com.mylo.vision.model.DocumentQuality
import com.mylo.vision.model.Point
import com.mylo.vision.model.QualityIssue
import com.mylo.vision.model.Quad
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Individual, independently testable quality metrics. All return raw measurements. */
public object QualityMetrics {

    /** Variance of the 4-neighbour Laplacian inside the card (5% margin excluded). */
    public fun laplacianVariance(card: GrayImage, margin: Float = 0.05f): Float {
        val w = card.width; val h = card.height
        val x0 = max(1, (w * margin).toInt()); val x1 = min(w - 1, (w * (1 - margin)).toInt())
        val y0 = max(1, (h * margin).toInt()); val y1 = min(h - 1, (h * (1 - margin)).toInt())
        var s = 0.0; var s2 = 0.0; var n = 0
        val d = card.data
        for (y in y0 until y1) {
            val r = y * w
            for (x in x0 until x1) {
                val c = d[r + x].toInt() and 0xFF
                val lap = (d[r + x - 1].toInt() and 0xFF) + (d[r + x + 1].toInt() and 0xFF) +
                    (d[r - w + x].toInt() and 0xFF) + (d[r + w + x].toInt() and 0xFF) - 4 * c
                s += lap; s2 += lap.toDouble() * lap; n++
            }
        }
        if (n == 0) return 0f
        val mean = s / n
        return (s2 / n - mean * mean).toFloat()
    }

    /**
     * No-reference blur estimate (Crété-Roffet et al., "The Blur Effect", 2007): re-blur the image
     * with a 9-tap box filter and measure how much neighbour variation is lost. Sharp images lose a
     * lot, blurry ones almost nothing. Returns blur in [0, 1] (higher = blurrier); largely
     * independent of how much texture the document has, unlike the Laplacian variance.
     */
    public fun reblurBlur(card: GrayImage, margin: Float = 0.05f): Float {
        val w = card.width; val h = card.height
        val x0 = max(5, (w * margin).toInt()); val x1 = min(w - 5, (w * (1 - margin)).toInt())
        val y0 = max(5, (h * margin).toInt()); val y1 = min(h - 5, (h * (1 - margin)).toInt())
        if (x1 <= x0 || y1 <= y0) return 1f
        val d = card.data
        // 9-tap box sums maintained incrementally: vertical sums per column (vs), horizontal per row.
        var sFv = 0L; var sVv = 0.0; var sFh = 0L; var sVh = 0.0
        val vsPrev = IntArray(w); val vsCur = IntArray(w)
        fun px(x: Int, y: Int) = d[y * w + x].toInt() and 0xFF
        for (x in x0 until x1) { var s = 0; for (k in -4..4) s += px(x, y0 - 1 + k); vsPrev[x] = s }
        for (y in y0 until y1) {
            val r = y * w
            for (x in x0 until x1) vsCur[x] = vsPrev[x] - px(x, y - 5) + px(x, y + 4)
            var hsPrev = 0; for (k in -4..4) hsPrev += d[r + x0 - 1 + k].toInt() and 0xFF
            for (x in x0 until x1) {
                val c = d[r + x].toInt() and 0xFF
                val dFv = abs(c - (d[r - w + x].toInt() and 0xFF))
                val dBv = abs(vsCur[x] - vsPrev[x]) / 9f
                sFv += dFv; sVv += max(0f, dFv - dBv)
                val hsCur = hsPrev - (d[r + x - 5].toInt() and 0xFF) + (d[r + x + 4].toInt() and 0xFF)
                val dFh = abs(c - (d[r + x - 1].toInt() and 0xFF))
                val dBh = abs(hsCur - hsPrev) / 9f
                sFh += dFh; sVh += max(0f, dFh - dBh)
                hsPrev = hsCur
            }
            vsCur.copyInto(vsPrev, x0, x0, x1)
        }
        if (sFv <= 0 || sFh <= 0) return 1f
        val bv = (sFv - sVv) / sFv; val bh = (sFh - sVh) / sFh
        return max(bv, bh).toFloat()
    }

    public class Exposure(public val mean: Float, public val p5: Int, public val p95: Int) {
        public val contrast: Float get() = (p95 - p5).toFloat()
    }

    public fun exposure(card: GrayImage, margin: Float = 0.05f): Exposure {
        val hist = IntArray(256)
        var sum = 0L; var n = 0
        forEachInner(card, margin) { v -> hist[v]++; sum += v; n++ }
        if (n == 0) return Exposure(0f, 0, 0)
        return Exposure(sum.toFloat() / n, percentile(hist, n, 0.05f), percentile(hist, n, 0.95f))
    }

    /**
     * Fraction of the card covered by **obscuring** glare.
     *
     * 1. 8x8 blocks where >= 60% of pixels are near-saturated are glare blocks (bright-but-unsaturated
     *    guilloché / pastel print never qualifies).
     * 2. Glare blocks are grouped into 4-connected blobs; blobs thinner than [minBlobThickness] of the
     *    card height (white printed strips, barcode quiet zones) are ignored, as is a [margin] band
     *    along the card border. Only compact specular hotspots that can hide content count.
     */
    public fun glareFraction(card: GrayImage, saturation: Int = 245, margin: Float = 0.05f, minBlobThickness: Float = 0.08f): Float {
        val b = 8
        val w = card.width; val h = card.height
        val x0 = (w * margin).toInt(); val y0 = (h * margin).toInt()
        val cols = ((w * (1 - margin)).toInt() - x0) / b
        val rows = ((h * (1 - margin)).toInt() - y0) / b
        if (cols <= 0 || rows <= 0) return 0f
        val glare = BooleanArray(cols * rows)
        for (r in 0 until rows) for (c in 0 until cols) {
            var sat = 0
            val bx = x0 + c * b; val by = y0 + r * b
            for (y in by until by + b) for (x in bx until bx + b) if (card[x, y] >= saturation) sat++
            glare[r * cols + c] = sat >= b * b * 6 / 10
        }
        val minThick = maxOf(2, (h * minBlobThickness / b).toInt())
        val seen = BooleanArray(glare.size)
        val stack = IntArray(glare.size)
        var counted = 0
        for (i in glare.indices) {
            if (!glare[i] || seen[i]) continue
            var sp = 0; stack[sp++] = i; seen[i] = true
            var n = 0; var minC = cols; var maxC = -1; var minR = rows; var maxR = -1
            while (sp > 0) {
                val k = stack[--sp]; n++
                val r = k / cols; val c = k % cols
                if (c < minC) minC = c; if (c > maxC) maxC = c; if (r < minR) minR = r; if (r > maxR) maxR = r
                if (c > 0 && glare[k - 1] && !seen[k - 1]) { seen[k - 1] = true; stack[sp++] = k - 1 }
                if (c < cols - 1 && glare[k + 1] && !seen[k + 1]) { seen[k + 1] = true; stack[sp++] = k + 1 }
                if (r > 0 && glare[k - cols] && !seen[k - cols]) { seen[k - cols] = true; stack[sp++] = k - cols }
                if (r < rows - 1 && glare[k + cols] && !seen[k + cols]) { seen[k + cols] = true; stack[sp++] = k + cols }
            }
            val thickness = minOf(maxC - minC + 1, maxR - minR + 1)
            if (thickness >= minThick) counted += n
        }
        return counted.toFloat() / (cols * rows)
    }

    /**
     * Screen-recapture score of a rectified card (0–1: share of rows/columns with the same sharp periodic peak; low for print, high when shown on a
     * screen: moiré / pixel grid). See [QualityConfig.screenPatternThreshold].
     */
    public fun screenPattern(card: GrayImage): Float = ScreenPattern.score(card)

    /** min/max of 4x3 block means: 1 = perfectly even lighting. */
    public fun illuminationUniformity(card: GrayImage, margin: Float = 0.05f): Float {
        val gx = 4; val gy = 3
        val w = card.width; val h = card.height
        val means = FloatArray(gx * gy)
        for (j in 0 until gy) for (i in 0 until gx) {
            val x0 = (w * (margin + (1 - 2 * margin) * i / gx)).toInt()
            val x1 = (w * (margin + (1 - 2 * margin) * (i + 1) / gx)).toInt()
            val y0 = (h * (margin + (1 - 2 * margin) * j / gy)).toInt()
            val y1 = (h * (margin + (1 - 2 * margin) * (j + 1) / gy)).toInt()
            // Use the 75th percentile: robust against dark print, follows the card background.
            val hist = IntArray(256); var n = 0
            for (y in y0 until y1) for (x in x0 until x1) { hist[card[x, y]]++; n++ }
            means[j * gx + i] = percentile(hist, max(1, n), 0.75f).toFloat()
        }
        val mx = means.max(); val mn = means.min()
        return if (mx <= 0f) 0f else mn / mx
    }

    /**
     * 1 when every corner is at least [margin] (fraction of frame size) inside the frame,
     * decreasing linearly to 0 when a corner reaches the border.
     */
    public fun completeness(corners: List<Point>, frameWidth: Int, frameHeight: Int, margin: Float): Float {
        var worst = Float.MAX_VALUE
        for (c in corners) {
            val dx = min(c.x, frameWidth - 1 - c.x) / frameWidth
            val dy = min(c.y, frameHeight - 1 - c.y) / frameHeight
            worst = min(worst, min(dx, dy))
        }
        if (worst <= 0f) return 0f
        return min(1f, worst / max(margin, 1e-4f))
    }

    private inline fun forEachInner(card: GrayImage, margin: Float, f: (Int) -> Unit) {
        val w = card.width; val h = card.height
        val x0 = (w * margin).toInt(); val x1 = (w * (1 - margin)).toInt()
        val y0 = (h * margin).toInt(); val y1 = (h * (1 - margin)).toInt()
        for (y in y0 until y1) for (x in x0 until x1) f(card[x, y])
    }

    internal fun percentile(hist: IntArray, n: Int, p: Float): Int {
        val target = (n * p).toInt(); var acc = 0
        for (v in 0 until 256) { acc += hist[v]; if (acc > target) return v }
        return 255
    }
}

/**
 * Turns raw [QualityMetrics] into normalized [DocumentQuality] scores according to [QualityConfig].
 */
public class QualityEvaluator(private val config: QualityConfig) {

    /** Rectified size quality is measured at (keeps the Laplacian scale constant). */
    public val measureWidth: Int = 512

    /**
     * @param card rectified card, [measureWidth] wide.
     * @param quadPx corners in source pixels (for completeness).
     * @param documentWidthPx measured card width in source pixels (for resolution).
     * @param minWidthPx width required for a resolution score of 1.
     * @param preCropped the image is already cropped to the card (no background): the card is
     *   complete by construction, and saturated white covering most of the card is a scan's white
     *   background rather than a specular hotspot, so only local glare blobs count.
     */
    public fun evaluate(
        card: GrayImage,
        quadPx: Quad,
        frameWidth: Int,
        frameHeight: Int,
        documentWidthPx: Float,
        minWidthPx: Int,
        completenessMargin: Float,
        preCropped: Boolean = false,
    ): DocumentQuality {
        val issues = mutableSetOf<QualityIssue>()

        val blur = QualityMetrics.reblurBlur(card)
        val sharp = if (!config.detectBlur) 1f else ((config.blurryBlurLevel - blur) / (config.blurryBlurLevel - config.sharpBlurLevel)).coerceIn(0f, 1f)
        if (config.detectBlur && sharp < config.minimumSharpness) issues += QualityIssue.BLURRY

        val exp = QualityMetrics.exposure(card)
        val brightPart = when {
            exp.mean < config.minLuma -> (exp.mean / config.minLuma).pow(2)
            exp.mean > config.maxLuma -> ((255f - exp.mean) / (255f - config.maxLuma)).coerceIn(0f, 1f).pow(2)
            else -> 1f
        }
        val contrastPart = (exp.contrast / config.minContrast).coerceIn(0f, 1f)
        val brightness = brightPart * (0.4f + 0.6f * contrastPart)
        if (brightness < config.minimumBrightness) {
            issues += when {
                exp.mean < config.minLuma -> QualityIssue.TOO_DARK
                exp.mean > config.maxLuma -> QualityIssue.TOO_BRIGHT
                else -> QualityIssue.LOW_CONTRAST
            }
        }

        val glareFrac = when {
            !config.detectGlare -> 0f
            preCropped -> QualityMetrics.glareFraction(card).let { if (it > PRE_CROPPED_WHITE_BACKGROUND_FRACTION) 0f else it }
            else -> QualityMetrics.glareFraction(card)
        }
        val glare = (1f - glareFrac / config.maxGlareFraction).coerceIn(0f, 1f)
        if (config.detectGlare && glare < config.minimumGlare) issues += QualityIssue.GLARE

        val uniformity = QualityMetrics.illuminationUniformity(card).let { ((it - 0.25f) / 0.5f).coerceIn(0f, 1f) }
        if (uniformity < config.minimumUniformity) issues += QualityIssue.UNEVEN_LIGHTING

        val completeness = if (preCropped) 1f else QualityMetrics.completeness(quadPx.corners, frameWidth, frameHeight, completenessMargin)
        if (config.requireCompleteDocument && completeness < 1f) issues += QualityIssue.INCOMPLETE

        // A pre-cropped upload has been re-encoded/resized: no camera-vs-screen sampling to measure.
        val screen = if (config.detectScreen && !preCropped && documentWidthPx >= config.minScreenCheckWidthPx) QualityMetrics.screenPattern(card) else 0f
        if (screen >= config.screenPatternThreshold) issues += QualityIssue.SCREEN

        val resolution = (documentWidthPx / minWidthPx).coerceIn(0f, 1f)
        if (resolution < config.minimumResolution) issues += QualityIssue.LOW_RESOLUTION

        val overall = geometricMean(
            floatArrayOf(sharp, brightness, glare, uniformity, completeness, resolution),
            floatArrayOf(3f, 2f, 2f, 1f, 2f, 1f),
        )
        return DocumentQuality(
            sharpnessScore = sharp,
            brightnessScore = brightness,
            glareScore = glare,
            uniformityScore = uniformity,
            completenessScore = completeness,
            resolutionScore = resolution,
            overallScore = overall,
            isAcceptable = issues.isEmpty(),
            issues = issues,
            screenScore = screen,
        )
    }

    private companion object {
        /** Saturated area beyond which a pre-cropped card is a white-background scan, not glare. */
        const val PRE_CROPPED_WHITE_BACKGROUND_FRACTION = 0.35f
    }

    private fun geometricMean(v: FloatArray, w: FloatArray): Float {
        var s = 0.0; var ws = 0.0
        for (i in v.indices) { s += w[i] * ln(max(v[i], 1e-3f).toDouble()); ws += w[i] }
        return kotlin.math.exp(s / ws).toFloat()
    }
}

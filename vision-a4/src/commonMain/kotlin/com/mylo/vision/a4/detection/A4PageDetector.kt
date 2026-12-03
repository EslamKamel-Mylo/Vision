package com.mylo.vision.a4.detection

import com.mylo.vision.a4.model.A4
import com.mylo.vision.a4.model.A4DetectionResult
import com.mylo.vision.a4.quality.PageQualityEvaluator
import com.mylo.vision.cv.CornerRefiner
import com.mylo.vision.cv.EdgeDetector
import com.mylo.vision.cv.EdgeMap
import com.mylo.vision.cv.KotlinVisionBackend
import com.mylo.vision.cv.PerspectiveWarper
import com.mylo.vision.cv.QuadCandidate
import com.mylo.vision.cv.QuadDetector
import com.mylo.vision.cv.VisionBackend
import com.mylo.vision.geometry.AspectRatioEstimator
import com.mylo.vision.geometry.GeometryUtils
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.LumaSource
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.time.TimeSource

/** How the source image will be used; live frames get a bounded amount of work. */
public enum class A4SourceKind { LIVE_FRAME, STILL }

/**
 * Detailed detection output, including diagnostics.
 *
 * @property result the reported page, or `null` when nothing passed [A4DetectionConfig.minimumConfidence].
 * @property quadPx the page corners in **source upright pixels** (same order as `result.corners`).
 * @property bestRejected the best candidate below the confidence threshold (diagnostics/UI hints).
 */
public class A4DetectionOutcome(
    public val result: A4DetectionResult?,
    public val quadPx: Quad?,
    public val bestRejected: A4Candidate?,
    public val candidatesEvaluated: Int,
    public val usedLowContrastPass: Boolean,
    public val analysisWidth: Int,
    public val analysisHeight: Int,
    public val elapsedMs: Double,
    /** Score breakdown of the reported page (diagnostics). */
    public val candidate: A4Candidate? = null,
)

/** A scored page candidate in source pixels. All scores in [0, 1]. */
public data class A4Candidate(
    val quadPx: Quad,
    val geometryScore: Float,
    val aspectRatio: Float,
    val aspectScore: Float,
    val paperScore: Float,
    /** Strongest collinear edge found beyond a corner, [0, 1]; high means the quad is part of a larger outline. */
    val edgeContinuation: Float,
    val confidence: Float,
)

/**
 * Finds an A4 sheet **anywhere** in an image, without a guide rectangle.
 *
 * Pipeline: downscale to ≤ [A4DetectionConfig.analysisMaxSide] → blur + Canny (via [VisionBackend]) →
 * straight segments → quads from two pairs of near-parallel lines → convexity / area / corner-angle /
 * perspective-corrected √2 aspect / edge-support filters → sub-pixel refinement on the full-resolution
 * source → A4 re-validation → paper evidence → best confidence.
 *
 * If nothing is found and [A4DetectionConfig.lowContrastFallback] is on, a second edge pass with a
 * lower Canny floor is run (white paper on a light desk).
 *
 * Holds reusable buffers: **not thread-safe**, use one instance per analysis thread.
 */
public class A4PageDetector(
    public val config: A4DetectionConfig = A4DetectionConfig(),
    backend: VisionBackend = KotlinVisionBackend,
) {
    private val edgeDetector: EdgeDetector = backend.createEdgeDetector()
    private val warper: PerspectiveWarper = backend.warper
    private val quadConfig = config.toQuadConfig()
    private val normalPass = QuadDetector(quadConfig, A4.ASPECT_RATIO, edgeDetector, config.edgeParams)
    private val lowContrastPass = QuadDetector(quadConfig, A4.ASPECT_RATIO, edgeDetector, config.lowContrastEdgeParams)
    private var analysisBuffer: GrayImage? = null
    private val qualityEvaluator = PageQualityEvaluator(config.quality, warper)

    /** @param evaluateQuality measure [com.mylo.vision.a4.model.PageQuality] for the reported page (one extra rectification). */
    public fun detect(source: LumaSource, kind: A4SourceKind = A4SourceKind.STILL, evaluateQuality: Boolean = config.evaluateQuality): A4DetectionOutcome {
        val mark = TimeSource.Monotonic.markNow()
        val factor = ImageOps.downscaleFactor(source, config.analysisMaxSide)
        val gray = ImageOps.downscale(source, factor, analysisBuffer).also { analysisBuffer = it }

        var evaluated = 0
        var lowContrastUsed = false
        var best: A4Candidate? = null
        fun runPass(detector: QuadDetector) {
            val candidates = detector.detect(gray, maxCandidates = config.maxCandidates)
            val edges = detector.lastEdgeMap
            evaluated += candidates.size
            for (c in candidates) {
                val scored = score(source, c, factor, edges) ?: continue
                if (best == null || scored.confidence > best!!.confidence) best = scored
            }
        }
        runPass(normalPass)
        if (config.lowContrastFallback && (best?.confidence ?: 0f) < config.minimumConfidence) {
            lowContrastUsed = true
            runPass(lowContrastPass)
        }
        val b = best
        fun elapsed() = mark.elapsedNow().inWholeMicroseconds / 1000.0
        if (b == null || b.confidence < config.minimumConfidence) {
            return A4DetectionOutcome(null, null, b, evaluated, lowContrastUsed, gray.width, gray.height, elapsed())
        }
        val fw = source.uprightWidth; val fh = source.uprightHeight
        val completeness = PageCorners.completeness(b.quadPx, fw, fh, config.completenessMargin)
        val quality = if (evaluateQuality) {
            val required = if (kind == A4SourceKind.LIVE_FRAME) {
                maxOf(config.quality.minLivePageLongSidePx, (config.quality.minLivePageFraction * maxOf(fw, fh)).toInt())
            } else config.quality.minCapturePageLongSidePx
            val measure = if (kind == A4SourceKind.LIVE_FRAME) config.quality.liveMeasureLongSide else config.quality.measureLongSide
            qualityEvaluator.evaluate(source, b.quadPx, required, measure, still = kind == A4SourceKind.STILL)
        } else null
        val normalized = b.quadPx.scale(1f / fw, 1f / fh)
        val result = A4DetectionResult(
            corners = normalized.corners,
            boundingBox = normalized.boundingBox(),
            orientation = PageCorners.orientation(b.quadPx),
            confidence = b.confidence,
            isComplete = completeness >= 1f,
            quality = quality,
            estimatedAspectRatio = b.aspectRatio,
            frameWidth = fw,
            frameHeight = fh,
        )
        return A4DetectionOutcome(result, b.quadPx, null, evaluated, lowContrastUsed, gray.width, gray.height, elapsed(), b)
    }

    /** Maps an analysis-space candidate to the source, refines it and scores it as an A4 page. */
    private fun score(source: LumaSource, cand: QuadCandidate, factor: Int, edges: EdgeMap?): A4Candidate? {
        val offset = (factor - 1) / 2f
        var quad = cand.quad.map { Point(it.x * factor + offset, it.y * factor + offset) }
        if (config.refineCorners) quad = CornerRefiner.refine(source, quad, searchRadius = 2f * factor + 2f)
        quad = PageCorners.order(quad.corners)
        if (!GeometryUtils.isConvex(quad)) return null

        // Re-validate the ratio on the refined, full-resolution geometry.
        val aspect = AspectRatioEstimator.estimate(quad, source.uprightWidth, source.uprightHeight)
        val dev = abs(aspect - A4.ASPECT_RATIO) / A4.ASPECT_RATIO
        if (dev > config.aspectRatioTolerance) return null
        val aspectScore = gauss(dev, config.aspectRatioTolerance / 2f)
        val paper = paperScore(source, quad)
        val continuation = if (edges != null) edgeContinuation(edges, cand.quad) else 0f
        // A sub-quad (page side + text/ruled lines, half a page) has its own sheet continuing well beyond
        // a side; a real page has background beyond every side. Only penalise continuation when both hold.
        val continuationFactor = if (continuation <= 0.3f) 1f else {
            val outside = paperBeyondSides(source, quad)
            1f - config.edgeContinuationPenalty * smoothstep(0.3f, 0.75f, continuation) * smoothstep(0.25f, 0.5f, outside)
        }
        // Paper evidence carries real weight: on real photos true pages scored 1.0 while outlines built from
        // sofa seams / laptop edges scored 0.43-0.59 with similar geometry and aspect.
        val confidence = ((0.45f * cand.score + 0.25f * aspectScore + 0.30f * paper) * continuationFactor).coerceIn(0f, 1f)
        return A4Candidate(quad, cand.score, aspect, aspectScore, paper, continuation, confidence)
    }

    /**
     * Does any side's image edge keep going past the quad's corners **as the same physical edge**?
     *
     * A quad built from a page side plus two text/ruled lines (or half a page) has sides that continue
     * beyond its corners as one continuous edge with the same light/dark polarity as the side. A real
     * page's corners are where its edges end; whatever lies beyond (sofa or desk texture, cables, a
     * laptop) gives scattered edge pixels of mixed polarity. So for each side end we take the longest
     * run of consecutive samples (4–24 % of the side length beyond the corner, a gap of one sample
     * tolerated) that hit an edge aligned with the side **and** of the side's own polarity, starting
     * within the first samples. Returns the worst side end, in [0, 1]. Analysis-image coordinates.
     *
     * Measured on real photos (notebook on a sofa next to a laptop): the previous hit-fraction rule
     * scored true pages 0.75–1.0 and rejected them; see docs/A4_SCANNER_PLAN.md.
     */
    private fun edgeContinuation(edges: EdgeMap, quad: Quad): Float {
        val c = quad.corners
        var worst = 0f
        val samples = 16
        for (s in 0 until 4) {
            val a = c[s]; val b = c[(s + 1) % 4]
            val dx = b.x - a.x; val dy = b.y - a.y
            val len = sqrt(dx * dx + dy * dy)
            if (len < 8f) continue
            val ux = dx / len; val uy = dy / len
            val nx = -uy; val ny = ux
            // Dominant polarity of the side itself.
            var pos = 0; var neg = 0
            for (k in 0 until 24) {
                val t = len * (0.1f + 0.8f * k / 23f)
                when (alignedEdgeSign(edges, a.x + ux * t, a.y + uy * t, nx, ny)) { 1 -> pos++; -1 -> neg++ }
            }
            if (pos + neg < 8) continue
            val sign = if (pos >= neg) 1 else -1
            if (maxOf(pos, neg) < (pos + neg) * 0.7f) continue // the side itself has no consistent polarity
            for (end in 0..1) {
                val ox = if (end == 0) a.x else b.x; val oy = if (end == 0) a.y else b.y
                val dir = if (end == 0) -1f else 1f
                var valid = 0; var run = 0; var best = 0; var gap = 0; var started = false
                for (k in 0 until samples) {
                    val t = len * (0.04f + 0.20f * k / (samples - 1)) * dir
                    val px = ox + ux * t; val py = oy + uy * t
                    if (px < 1 || py < 1 || px > edges.width - 2 || py > edges.height - 2) break
                    valid++
                    if (alignedEdgeSign(edges, px, py, nx, ny) == sign) {
                        if (!started && k > 3) break // must start near the corner
                        started = true; run++; gap = 0
                        if (run > best) best = run
                    } else if (started) {
                        if (++gap > 1) break
                    } else if (k > 3) break
                }
                if (valid >= 8) worst = max(worst, best.toFloat() / valid)
            }
        }
        return worst
    }

    /**
     * Largest fraction, over the four sides, of samples taken **6–12 % of the page size outside** a side
     * whose luminance matches the page's paper (≥ 90 % of the interior's 80th percentile). High when the
     * quad is part of a larger sheet; low for a real page on a desk, sofa or laptop (a protruding
     * notebook cover or a slightly offset sheet underneath is narrower than 6 %). Source pixels.
     */
    private fun paperBeyondSides(source: LumaSource, quad: Quad): Float {
        val c = quad.corners
        val cx = c.sumOf { it.x.toDouble() }.toFloat() / 4f
        val cy = c.sumOf { it.y.toDouble() }.toFloat() / 4f
        // Interior paper level.
        val hist = IntArray(256); var n = 0
        for (i in 0 until 12) for (j in 0 until 12) {
            val u = 0.1f + 0.8f * i / 11f; val v = 0.1f + 0.8f * j / 11f
            val top = Point(c[0].x + (c[1].x - c[0].x) * u, c[0].y + (c[1].y - c[0].y) * u)
            val bot = Point(c[3].x + (c[2].x - c[3].x) * u, c[3].y + (c[2].y - c[3].y) * u)
            hist[source.sampleLuma(top.x + (bot.x - top.x) * v, top.y + (bot.y - top.y) * v).toInt().coerceIn(0, 255)]++; n++
        }
        var acc = 0; var paper = 255
        for (vv in 0 until 256) { acc += hist[vv]; if (acc > n * 0.8f) { paper = vv; break } }
        val threshold = paper * 0.9f
        val size = min(quad.meanWidth(), quad.meanHeight())
        var worst = 0f
        for (s in 0 until 4) {
            val a = c[s]; val b = c[(s + 1) % 4]
            val dx = b.x - a.x; val dy = b.y - a.y
            val len = sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
            var nx = -dy / len; var ny = dx / len
            val mx = (a.x + b.x) / 2f; val my = (a.y + b.y) / 2f
            if ((mx - cx) * nx + (my - cy) * ny < 0) { nx = -nx; ny = -ny }
            var like = 0; var valid = 0
            for (k in 1..12) for (off in floatArrayOf(0.06f, 0.09f, 0.12f)) {
                val t = 0.1f + 0.8f * k / 13f
                val px = a.x + dx * t + nx * off * size; val py = a.y + dy * t + ny * off * size
                if (px < 0 || py < 0 || px > source.uprightWidth - 1 || py > source.uprightHeight - 1) continue
                valid++
                if (source.sampleLuma(px, py) >= threshold) like++
            }
            if (valid >= 12) worst = max(worst, like.toFloat() / valid)
        }
        return worst
    }

    /** +1 / -1: polarity of an edge pixel aligned with the line normal within ±2 px; 0 when none. */
    private fun alignedEdgeSign(edges: EdgeMap, px: Float, py: Float, nx: Float, ny: Float): Int {
        for (r in intArrayOf(0, 1, -1, 2, -2)) {
            val x = (px + nx * r + 0.5f).toInt(); val y = (py + ny * r + 0.5f).toInt()
            if (!edges.isEdge(x, y)) continue
            val i = y * edges.width + x
            val gx = edges.gx[i].toFloat(); val gy = edges.gy[i].toFloat()
            val gm = sqrt(gx * gx + gy * gy)
            if (gm < 1f) continue
            val dot = (gx * nx + gy * ny) / gm
            if (dot > 0.85f) return 1
            if (dot < -0.85f) return -1
        }
        return 0
    }

    /**
     * Soft evidence that the quad encloses a sheet of paper: (a) the luminance step across each side
     * (inside vs. a thin ring outside), (b) a coarse-scale uniform interior (text is fine detail, but a
     * photo, screen or patterned object varies at coarse scale). Never a hard reject.
     */
    private fun paperScore(source: LumaSource, quad: Quad): Float {
        // (a) Step across sides.
        val c = quad.corners
        val cx = c.sumOf { it.x.toDouble() }.toFloat() / 4f
        val cy = c.sumOf { it.y.toDouble() }.toFloat() / 4f
        val offset = max(3f, min(quad.meanWidth(), quad.meanHeight()) * 0.025f)
        var stepSum = 0f
        for (s in 0 until 4) {
            val a = c[s]; val b = c[(s + 1) % 4]
            val dx = b.x - a.x; val dy = b.y - a.y
            val len = sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
            // Normal pointing away from the centre.
            var nx = -dy / len; var ny = dx / len
            val mx = (a.x + b.x) / 2f; val my = (a.y + b.y) / 2f
            if ((mx - cx) * nx + (my - cy) * ny < 0) { nx = -nx; ny = -ny }
            var inSum = 0f; var outSum = 0f; var n = 0
            for (k in 1..15) {
                val t = 0.15f + 0.7f * k / 16f
                val px = a.x + dx * t; val py = a.y + dy * t
                val ox = px + nx * offset; val oy = py + ny * offset
                if (ox < 0 || oy < 0 || ox > source.uprightWidth - 1 || oy > source.uprightHeight - 1) continue
                inSum += source.sampleLuma(px - nx * offset, py - ny * offset)
                outSum += source.sampleLuma(ox, oy)
                n++
            }
            if (n > 0) stepSum += abs(inSum - outSum) / n
        }
        val stepScore = ((stepSum / 4f) / 40f).coerceIn(0f, 1f)

        // (b) Coarse uniformity of the rectified interior (8 x 11 block means, inset 6 %).
        val inset = quad.map { Point(cx + (it.x - cx) * 0.88f, cy + (it.y - cy) * 0.88f) }
        val crop = warper.warpLuma(source, inset, 48, 66)
        val bw = 6; val bh = 6
        val means = FloatArray((48 / bw) * (66 / bh))
        var k = 0
        for (by in 0 until 66 / bh) for (bx in 0 until 48 / bw) {
            var s = 0
            for (y in by * bh until (by + 1) * bh) for (x in bx * bw until (bx + 1) * bw) s += crop[x, y]
            means[k++] = s.toFloat() / (bw * bh)
        }
        val mean = means.average().toFloat()
        var varSum = 0f
        for (m in means) varSum += (m - mean) * (m - mean)
        val std = sqrt(varSum / means.size)
        val uniformScore = (1f - (std - 12f) / 40f).coerceIn(0f, 1f)
        return 0.5f * stepScore + 0.5f * uniformScore
    }

    private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun gauss(x: Float, sigma: Float): Float = exp(-(x * x) / (2 * sigma * sigma))
}

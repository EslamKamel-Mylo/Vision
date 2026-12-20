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
import com.mylo.vision.geometry.Homography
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
    /** Confidence of the last scored candidate before the continuation penalty. */
    private var lastRawConfidence = 0f
    /** Last sheet rebuilt from a panel: a new one this close to it is the same sheet and reuses it (steady quad on a still camera). */
    private var stickyWhole: Quad? = null
    private var stickyMissed = 0
    private var stickyRaw = false
    private var gridSeed: Quad? = null
    private var gridHm: Homography? = null
    private var gridRaw: BooleanArray? = null
    private var gridPaper = 0f
    private val qualityEvaluator = PageQualityEvaluator(config.quality, warper)

    /** @param evaluateQuality measure [com.mylo.vision.a4.model.PageQuality] for the reported page (one extra rectification). */
    public fun detect(source: LumaSource, kind: A4SourceKind = A4SourceKind.STILL, evaluateQuality: Boolean = config.evaluateQuality): A4DetectionOutcome {
        val mark = TimeSource.Monotonic.markNow()
        val factor = ImageOps.downscaleFactor(source, config.analysisMaxSide)
        val gray = ImageOps.downscale(source, factor, analysisBuffer).also { analysisBuffer = it }

        var evaluated = 0
        var lowContrastUsed = false
        var best: A4Candidate? = null
        // Every scored candidate with its confidence before the continuation penalty: any 1:√2 quad may be
        // one panel (A5) of a larger sheet.
        val halves = ArrayList<Pair<Quad, Float>>()
        val scoredAll = ArrayList<A4Candidate>()
        fun runPass(detector: QuadDetector) {
            val candidates = detector.detect(gray, maxCandidates = config.maxCandidates)
            val edges = detector.lastEdgeMap
            evaluated += candidates.size
            for (c in candidates) {
                val scored = score(source, c, factor, edges) ?: continue
                halves += scored.quadPx to lastRawConfidence
                scoredAll += scored
                if (best == null || scored.confidence > best!!.confidence) best = scored
            }
        }
        runPass(normalPass)
        if (config.lowContrastFallback && (best?.confidence ?: 0f) < config.minimumConfidence) {
            lowContrastUsed = true
            runPass(lowContrastPass)
        }
        // A block of the page (panel, text column) can score as high as the page itself, and which one wins then
        // flips from frame to frame. A candidate that fully encloses the best one and is almost as convincing
        // is the page.
        best?.let { cur ->
            val diag = sqrt((source.uprightWidth * source.uprightWidth + source.uprightHeight * source.uprightHeight).toFloat())
            val outer = scoredAll.filter {
                it.confidence >= maxOf(config.minimumConfidence, cur.confidence - ENCLOSURE_CONFIDENCE_SLACK) &&
                    it.quadPx.area() > ENCLOSURE_MIN_AREA_GAIN * cur.quadPx.area() && encloses(it.quadPx, cur.quadPx, 0.01f * diag)
            }.maxByOrNull { it.quadPx.area() }
            if (outer != null) best = outer
        }
        if (config.completeHalfPages && halves.isNotEmpty()) {
            // A sheet printed as two framed panels on a white desk: the sheet's own outline is too faint, so
            // single panels (and text blocks) are what the edge detector finds, and which of them wins flips
            // from frame to frame. Complete each into a whole sheet; the largest valid one is the sheet.
            val cur = best
            // A confident best is only second-guessed when printed content lies outside it (see completeHalfPage).
            // A best that runs out of the frame is not a page that is cut off by it but a box that took in
            // something beside the sheet (a second white sheet, a stack): rebuild the sheet from the print instead.
            val curCutByFrame = cur != null && PageCorners.completeness(cur.quadPx, source.uprightWidth, source.uprightHeight, config.completenessMargin) < 1f
            val curQuad = cur?.takeIf { it.confidence >= config.minimumConfidence && !curCutByFrame }?.quadPx
            // A seed that runs out of the frame says nothing reliable about the sheet it sits on.
            val seeds = halves.asSequence().filter { it.second >= 0.5f && PageCorners.completeness(it.first, source.uprightWidth, source.uprightHeight, 0f) >= 0.8f }
                .sortedByDescending { it.first.area() }.take(4).map { it.first }.toMutableList()
            if (curCutByFrame && cur.confidence >= config.minimumConfidence) {
                // The box that ran out of the frame still lies on the sheet around its middle: its inner part is a seed.
                val c = cur.quadPx.corners
                val mx = c.sumOf { it.x.toDouble() }.toFloat() / 4; val my = c.sumOf { it.y.toDouble() }.toFloat() / 4
                seeds.add(0, Quad(c[0].let { Point(mx + (it.x - mx) * 0.7f, my + (it.y - my) * 0.7f) }, c[1].let { Point(mx + (it.x - mx) * 0.7f, my + (it.y - my) * 0.7f) },
                    c[2].let { Point(mx + (it.x - mx) * 0.7f, my + (it.y - my) * 0.7f) }, c[3].let { Point(mx + (it.x - mx) * 0.7f, my + (it.y - my) * 0.7f) }))
            }
            val whole = seeds.mapNotNull { completeSheet(source, it, curQuad) }.maxByOrNull { it.quadPx.area() }
            gridSeed = null; gridRaw = null
            var used = false
            val diag = sqrt((source.uprightWidth * source.uprightWidth + source.uprightHeight * source.uprightHeight).toFloat())
            if (whole != null && (cur == null || cur.confidence < config.minimumConfidence || curCutByFrame || whole.quadPx.area() > 1.05f * cur.quadPx.area())) {
                val prev = stickyWhole
                val quad = if (prev != null && GeometryUtils.quadDistance(prev, whole.quadPx) < STICKY_DISTANCE * diag) prev else whole.quadPx
                stickyWhole = quad; stickyMissed = 0; stickyRaw = false
                best = A4Candidate(quad, whole.geometryScore, whole.aspectRatio, whole.aspectScore, whole.paperScore, whole.edgeContinuation, whole.confidence)
                used = true
            }
            if (!used) holdStickySheet(source, best)?.let { best = it; used = true }
            if (!used) rememberPlainBest(best)
        } else { holdStickySheet(source, best)?.let { best = it } ?: rememberPlainBest(best) }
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

    /**
     * White sheet on a white desk: the sheet's own outline is too faint for the edge detector, but its
     * printed content (text, panels, frames) is crisp, so what is found is one panel or text block, which
     * is itself 1:√2 (A5 / half of a half). The sheet is rebuilt from that seed by growing over the printed
     * content: in the seed's rectified frame, cells that hold both paper and ink are connected (gaps of a
     * few cells bridged) and their bounding box, plus the paper margin, is the sheet. Bright-but-blank cells
     * (a white desk) and dark ones (a wooden desk) never join, so the growth stops at the sheet. Every seed
     * inside one sheet grows to the same box, so the result does not depend on which panel was found.
     * Null when the grown box is not A4-shaped, i.e. when the seed already was a whole page.
     */
    /**
     * [completeHalfPage] with the widest gap that gives a believable sheet: a wide gap bridges the printed
     * frames' gutters, but on a desk with something else printed or dark within reach it runs on into it.
     */
    private fun completeSheet(source: LumaSource, half: Quad, cur: Quad?): A4Candidate? {
        for (gap in COMPLETION_GAPS) for (axis in 0..2) {
            val r = completeHalfPage(source, half, cur, gap, axis) ?: continue
            // A panel is about half the sheet; a result several times the panel has swallowed something else
            // printed nearby (a picture folder under the page, a stack of papers).
            if (r.quadPx.area() <= MAX_COMPLETION_AREA_RATIO * half.area()) return r
        }
        return null
    }

    private fun completeHalfPage(source: LumaSource, half: Quad, cur: Quad?, gap: Int, axis: Int): A4Candidate? {
        val a = 1000.0
        val bLen = a * A4.ASPECT_RATIO
        val wide = half.meanWidth() > half.meanHeight()
        // Rectified frame of the seed, short side along x, long side along y.
        val seedQuad = if (!wide) half else Quad(half.bottomLeft, half.topLeft, half.topRight, half.bottomRight)
        val cell = a / 40.0
        val gx0 = -2.0 * a; val gy0 = -1.2 * a
        val nx = 200; val ny = 152
        val w1 = source.uprightWidth - 1; val h1 = source.uprightHeight - 1
        // The luma samples (the expensive part) are the same for every gap and axis of one seed: cache them.
        if (gridSeed !== half) {
            gridSeed = half
            gridHm = Homography.rectToQuad(1000, 1414, seedQuad)
            gridRaw = null
            val hmNew = gridHm!!
            // Paper level of the seed.
            val levels = ArrayList<Float>()
            for (i in 0 until 14) for (j in 0 until 20) {
                val p = hmNew.map(a * (0.05 + 0.9 * i / 13.0), bLen * (0.05 + 0.9 * j / 19.0))
                // A seed may run a little out of the frame (a box that took in the sheet beside the page).
                if (p.x < 0f || p.y < 0f || p.x > w1 || p.y > h1) continue
                levels += source.sampleLuma(p.x, p.y)
            }
            if (levels.size >= 200) {
                levels.sort()
                val paperLevel = levels[(levels.size * 0.8f).toInt()]
                // Ink is clearly darker than paper; a shadow on the desk (0.7-0.85 of paper) must not count as ink.
                val brightL = paperLevel * 0.9f; val darkL = paperLevel * 0.65f
                // Grid over [-2a, 3a] x [-1.2a, 2.6a] (the seed is at 0..a x 0..1.414a), cells of a/40.
                val raw = BooleanArray(nx * ny)
                for (cy in 0 until ny) for (cx in 0 until nx) {
                    var hasBright = false; var hasDark = false; var black = false
                    for (k in 0 until 4) {
                        val p = hmNew.map(gx0 + (cx + 0.2 + 0.6 * (k and 1)) * cell, gy0 + (cy + 0.2 + 0.6 * (k shr 1)) * cell)
                        if (p.x < 0f || p.y < 0f || p.x > w1 || p.y > h1) continue
                        val v = source.sampleLuma(p.x, p.y)
                        if (v >= brightL) hasBright = true else if (v < darkL) hasDark = true
                        // Print on paper is dark grey at best; near-black is a screen, a keyboard, a bag.
                        if (v < paperLevel * 0.15f) black = true
                    }
                    raw[cy * nx + cx] = hasBright && hasDark && !black
                }
                gridRaw = raw; gridPaper = paperLevel
            }
        }
        val raw = gridRaw ?: return null
        val hm = gridHm!!
        val paper = gridPaper
        val dark = paper * 0.65f
        val sheet = BooleanArray(nx * ny)
        for (cy in 0 until ny) for (cx in 0 until nx) {
            if (!raw[cy * nx + cx]) continue
            // A sheet is at most about twice the seed along either axis: content farther out is something
            // else on the desk (a dark vignette, a stack of other pages), never part of this sheet.
            val cxm = gx0 + (cx + 0.5) * cell; val cym = gy0 + (cy + 0.5) * cell
            // axis 0: the panel is one of two side by side (a spread); 1: one of two stacked; 2: anywhere nearby.
            val inDomain = when (axis) {
                0 -> cxm >= -1.2 * a && cxm <= 2.2 * a && cym >= -0.25 * bLen && cym <= 1.25 * bLen
                1 -> cxm >= -0.25 * a && cxm <= 1.25 * a && cym >= -1.2 * bLen && cym <= 2.2 * bLen
                else -> cxm >= -1.9 * a && cxm <= 2.9 * a && cym >= -1.1 * bLen && cym <= 2.1 * bLen
            }
            sheet[cy * nx + cx] = inDomain
        }
        // Connected growth from the seed's own cells over the grid dilated by GAP cells (the printed frames
        // leave a gutter of up to ~20 % of the panel between two panels); the box is that of the real cells.
        val dil = BooleanArray(nx * ny)
        val tmpRow = BooleanArray(nx * ny)
        for (cy in 0 until ny) for (cx in 0 until nx) {
            var v = false
            for (d in -gap..gap) { val x = cx + d; if (x in 0 until nx && sheet[cy * nx + x]) { v = true; break } }
            tmpRow[cy * nx + cx] = v
        }
        for (cy in 0 until ny) for (cx in 0 until nx) {
            var v = false
            for (d in -gap..gap) { val y = cy + d; if (y in 0 until ny && tmpRow[y * nx + cx]) { v = true; break } }
            dil[cy * nx + cx] = v
        }
        val seen = BooleanArray(nx * ny)
        val queue = IntArray(nx * ny); var head = 0; var tail = 0
        val sx0 = ((0.0 - gx0) / cell).toInt(); val sx1 = ((a - gx0) / cell).toInt()
        val sy0 = ((0.0 - gy0) / cell).toInt(); val sy1 = ((bLen - gy0) / cell).toInt()
        var seedCells = 0
        for (cy in sy0..sy1) for (cx in sx0..sx1) if (cy in 0 until ny && cx in 0 until nx && sheet[cy * nx + cx]) { seen[cy * nx + cx] = true; queue[tail++] = cy * nx + cx; seedCells++ }
        if (seedCells < 20) return null
        var minX = nx; var maxX = -1; var minY = ny; var maxY = -1
        while (head < tail) {
            val id = queue[head++]; val cx = id % nx; val cy = id / nx
            if (sheet[id]) { if (cx < minX) minX = cx; if (cx > maxX) maxX = cx; if (cy < minY) minY = cy; if (cy > maxY) maxY = cy }
            for (dy in -1..1) for (dx in -1..1) {
                val x = cx + dx; val y = cy + dy
                if (x < 0 || y < 0 || x >= nx || y >= ny) continue
                val n = y * nx + x
                if (!seen[n] && dil[n]) { seen[n] = true; queue[tail++] = n }
            }
        }
        var x0 = gx0 + minX * cell; var x1 = gx0 + (maxX + 1) * cell
        var y0 = gy0 + minY * cell; var y1 = gy0 + (maxY + 1) * cell
        if (cur != null) {
            // Is the quad found so far cut? Count the printed cells of the sheet that lie outside it. A whole
            // page has next to none; a panel or a block of the page has the rest of the page outside.
            val diag = sqrt((source.uprightWidth * source.uprightWidth + source.uprightHeight * source.uprightHeight).toFloat())
            var inComponent = 0; var outside = 0
            for (id in 0 until nx * ny) if (seen[id] && sheet[id]) {
                inComponent++
                val p = hm.map(gx0 + ((id % nx) + 0.5) * cell, gy0 + ((id / nx) + 0.5) * cell)
                if (!encloses(cur, Quad(p, p, p, p), 0.02f * diag)) outside++
            }
            if (inComponent == 0 || outside < CUT_OFF_CELL_SHARE * inComponent) return null
            // The sheet holds everything found so far: widen the box to the quad's own extent in this frame.
            val inv = Homography.fromPoints(
                seedQuad.corners.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) }.toDoubleArray(),
                doubleArrayOf(0.0, 0.0, 999.0, 0.0, 999.0, 1413.0, 0.0, 1413.0),
            )
            for (c in cur.corners) {
                val r = inv.map(c.x.toDouble(), c.y.toDouble())
                x0 = minOf(x0, r.x.toDouble()); x1 = maxOf(x1, r.x.toDouble()); y0 = minOf(y0, r.y.toDouble()); y1 = maxOf(y1, r.y.toDouble())
            }
        }
        // Sub-cell edges: the cell grid moves the box by up to a cell between frames; find the outermost
        // fine strip (cell/8) that still holds ink on each side instead.
        fun inkInStrip(horizontal: Boolean, t: Double, from: Double, to: Double): Boolean {
            for (k in 0 until 48) {
                val u = from + (to - from) * k / 47.0
                val p = if (horizontal) hm.map(u, t) else hm.map(t, u)
                if (p.x < 0f || p.y < 0f || p.x > w1 || p.y > h1) continue
                if (source.sampleLuma(p.x, p.y) < dark) return true
            }
            return false
        }
        val fine = cell / 8.0
        // Outermost strip with ink within one cell either side of [start], scanning outwards (outward = -1 for the low edges).
        fun edge(horizontal: Boolean, start: Double, outward: Int, from: Double, to: Double): Double {
            var best = start
            for (i in -8..8) {
                val t = start + outward * i * fine
                if (inkInStrip(horizontal, t, from, to)) best = if (outward < 0) minOf(best, t) else maxOf(best, t)
            }
            return best
        }
        run {
            val nx0 = edge(false, x0, -1, y0, y1); val nx1 = edge(false, x1, 1, y0, y1)
            val ny0 = edge(true, y0, -1, x0, x1); val ny1 = edge(true, y1, 1, x0, x1)
            x0 = nx0; x1 = nx1; y0 = ny0; y1 = ny1
        }
        // Nothing beyond the seed: it already was the whole page (or a lone block); not a half.
        if ((x1 - x0) < a * 1.25 && (y1 - y0) < bLen * 1.25) return null
        // Grown box in the sheet's own frame: pad by the paper margin; each side as far as the image allows.
        val mx = (x1 - x0) * 0.03; val my = (y1 - y0) * 0.03
        val g = doubleArrayOf(0.0, 0.0, 0.0, 0.0) // left, right, top, bottom paper margin, fraction of the pad
        fun build(): Quad = PageCorners.order(listOf(
            hm.map(x0 - mx * g[0], y0 - my * g[2]), hm.map(x1 + mx * g[1], y0 - my * g[2]),
            hm.map(x1 + mx * g[1], y1 + my * g[3]), hm.map(x0 - mx * g[0], y1 + my * g[3]),
        ))
        // Corners must stay clear of the frame edge (see the cut-off check below); the paper margin gives way first.
        val edge = 0.004f * maxOf(source.uprightWidth, source.uprightHeight)
        fun fits(q: Quad) = q.corners.all { it.x >= edge && it.y >= edge && it.x <= w1 - edge && it.y <= h1 - edge }
        for (side in 0 until 4) for (f in doubleArrayOf(1.0, 0.5)) {
            g[side] = f
            if (fits(build())) break
            g[side] = 0.0
        }
        var whole = build()
        // The box may overshoot the frame by a hair (a sheet touching the edge); beyond that the page is cut off.
        val slack = 0.015f * maxOf(source.uprightWidth, source.uprightHeight)
        if (whole.corners.any { it.x < -slack || it.y < -slack || it.x > w1 + slack || it.y > h1 + slack }) return null
        if (!GeometryUtils.isConvex(whole)) return null
        var aspect = AspectRatioEstimator.estimate(whole, source.uprightWidth, source.uprightHeight)
        if (abs(aspect - A4.ASPECT_RATIO) / A4.ASPECT_RATIO > config.aspectRatioTolerance) return null
        // Snap to the real outline where there is one (strong on a dark desk, a no-op on a white one).
        if (config.refineCorners) {
            val refined = PageCorners.order(CornerRefiner.refine(source, whole, searchRadius = 0.03f * maxOf(source.uprightWidth, source.uprightHeight)).corners)
            if (GeometryUtils.isConvex(refined) && fits(refined)) {
                val a2 = AspectRatioEstimator.estimate(refined, source.uprightWidth, source.uprightHeight)
                if (abs(a2 - A4.ASPECT_RATIO) / A4.ASPECT_RATIO <= config.aspectRatioTolerance) { whole = refined; aspect = a2 }
            }
        }
        // Content that runs right up to the frame edge is a page cut off by the frame, whose box was clipped there
        // (cells outside the image hold no ink), not a sheet that ends there: leave it to the plain detection.
        if (!fits(whole)) return null
        // Every side of the sheet must lie on paper: just inside each edge the pixels are as bright as the paper.
        // A box that overshoots the real page (onto the desk, a darker object) fails on that side.
        run {
            val c = whole.corners
            val cx = c.sumOf { it.x.toDouble() } / 4; val cy = c.sumOf { it.y.toDouble() } / 4
            for (i in 0 until 4) {
                val p0 = c[i]; val p1 = c[(i + 1) % 4]
                var on = 0; var n = 0
                for (k in 0 until 32) {
                    val t = 0.1 + 0.8 * k / 31.0
                    val ex = p0.x + (p1.x - p0.x) * t; val ey = p0.y + (p1.y - p0.y) * t
                    val x = ex + (cx - ex) * 0.04; val y = ey + (cy - ey) * 0.04
                    if (x < 0 || y < 0 || x > w1 || y > h1) continue
                    n++; if (source.sampleLuma(x.toFloat(), y.toFloat()) >= paper * 0.7f) on++
                }
                if (n == 0 || on < 0.35 * n) return null
            }
        }
        val dev = abs(aspect - A4.ASPECT_RATIO) / A4.ASPECT_RATIO
        return A4Candidate(whole, 0f, aspect, 1f - dev, paperScore(source, whole), 0f, 0.8f)
    }

    /**
     * On a white desk the sheet is found on some frames and only a panel of it (or nothing) on the next. For
     * a few frames after a sheet was rebuilt, a frame that finds nothing convincing, or only a block inside
     * that sheet, keeps the sheet instead of flickering; the paper must still be there.
     */
    /** A plain detection becomes the quad later weaker frames (a panel of it, nothing) fall back to; small moves snap to it. */
    private fun rememberPlainBest(best: A4Candidate?) {
        if (best != null && best.confidence >= config.minimumConfidence) { stickyWhole = best.quadPx; stickyMissed = 0; stickyRaw = true } else if (stickyMissed >= STICKY_MAX_MISSED) stickyWhole = null
    }

    private fun holdStickySheet(source: LumaSource, best: A4Candidate?): A4Candidate? {
        val prev = stickyWhole ?: return null
        if (stickyMissed >= STICKY_MAX_MISSED) return null
        val diag = sqrt((source.uprightWidth * source.uprightWidth + source.uprightHeight * source.uprightHeight).toFloat())
        // Any detection of (about) the same sheet is that sheet: no jitter.
        if (best != null && best.confidence >= config.minimumConfidence && GeometryUtils.quadDistance(prev, best.quadPx) < (if (stickyRaw) RAW_STICKY_DISTANCE else STICKY_DISTANCE) * diag) {
            stickyMissed = 0
            return A4Candidate(prev, best.geometryScore, best.aspectRatio, best.aspectScore, best.paperScore, best.edgeContinuation, best.confidence)
        }
        val weak = best == null || best.confidence < config.minimumConfidence || encloses(prev, best.quadPx, 0.02f * diag)
        if (!weak || best != null && best.confidence >= config.minimumConfidence && best.quadPx.area() > 0.9f * prev.area()) return null
        val paper = paperScore(source, prev)
        if (paper < 0.35f) return null
        stickyMissed++
        val aspect = AspectRatioEstimator.estimate(prev, source.uprightWidth, source.uprightHeight)
        return A4Candidate(prev, 0f, aspect, 1f, paper, 0f, 0.7f)
    }

    /** True when every corner of [inner] lies inside [outer] (convex, any winding), allowing [tol] px outside. */
    private fun encloses(outer: Quad, inner: Quad, tol: Float): Boolean {
        val c = outer.corners
        var sign = 0f
        for (p in inner.corners) for (k in 0 until 4) {
            val a = c[k]; val b = c[(k + 1) % 4]
            val len = sqrt((b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y)).coerceAtLeast(1f)
            val cross = ((b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)) / len
            if (sign == 0f) sign = if (cross >= 0f) 1f else -1f
            if (cross * sign < -tol) return false
        }
        return true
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
        lastRawConfidence = 0.45f * cand.score + 0.25f * aspectScore + 0.30f * paper
        val confidence = (lastRawConfidence * continuationFactor).coerceIn(0f, 1f)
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

    private companion object {
        /** Fraction of the frame diagonal below which a rebuilt sheet is taken as the previous one. */
        const val STICKY_DISTANCE = 0.12f
        const val STICKY_MAX_MISSED = 4
        const val RAW_STICKY_DISTANCE = 0.04f
        val COMPLETION_GAPS = intArrayOf(14, 9, 6)
        const val MAX_COMPLETION_AREA_RATIO = 2.4f
        const val ENCLOSURE_CONFIDENCE_SLACK = 0.2f
        /** Share of a sheet's printed cells outside the quad found so far that marks the quad as cut. */
        const val CUT_OFF_CELL_SHARE = 0.08f
        const val ENCLOSURE_MIN_AREA_GAIN = 1.3f
    }

    private fun gauss(x: Float, sigma: Float): Float = exp(-(x * x) / (2 * sigma * sigma))
}

package com.mylo.vision.cv

import com.mylo.vision.api.DetectionConfig
import com.mylo.vision.geometry.AspectRatioEstimator
import com.mylo.vision.geometry.GeometryUtils
import com.mylo.vision.image.GrayImage
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A geometrically plausible card outline in analysis-image pixel coordinates. */
public data class QuadCandidate(
    val quad: Quad,
    /** Mean edge support over the 4 sides, [0, 1]. */
    val edgeSupport: Float,
    /** Weakest side support, [0, 1]. */
    val minSideSupport: Float,
    /** Estimated true aspect ratio (>= 1). */
    val aspectRatio: Float,
    val areaRatio: Float,
    /** Combined geometric plausibility, [0, 1]. */
    val score: Float,
)

/**
 * Finds card-like quadrilaterals **anywhere** in the image without a guide rectangle:
 * Canny edges -> orientation-constrained Hough lines -> pairs of near-parallel lines ->
 * quads from two pairs -> geometric filtering -> edge-support scoring.
 *
 * Line-based assembly (rather than "largest contour") tolerates fingers covering part of an edge,
 * edges merging with background clutter and rounded card corners.
 */
public class QuadDetector(
    private val config: DetectionConfig,
    private val targetAspect: Float,
    private val edgeDetector: EdgeDetector = KotlinEdgeDetector(),
    private val edgeParams: EdgeParams = EdgeParams(),
) {
    private val segments = SegmentDetector()

    public var lastEdgeMap: EdgeMap? = null
        private set
    internal val rejects = IntArray(8)
    internal var lastLines: List<SupportLine> = emptyList()
        private set

    /** Last call's timings (ms): edges, segments, quads. Diagnostics only. */
    public var lastTimings: DoubleArray = DoubleArray(3)
        private set

    public fun detect(gray: GrayImage, maxCandidates: Int = 4, maxLines: Int = 30): List<QuadCandidate> {
        var mark = kotlin.time.TimeSource.Monotonic.markNow()
        fun lap(i: Int) { lastTimings[i] = mark.elapsedNow().inWholeMicroseconds / 1000.0; mark = kotlin.time.TimeSource.Monotonic.markNow() }
        val edges = edgeDetector.detect(gray, edgeParams)
        lap(0)
        lastEdgeMap = edges
        val w = gray.width; val h = gray.height
        val minDim = min(w, h)
        val lines = segments.detect(edges, minSegmentLength = max(10f, minDim * 0.06f), maxLines = maxLines)
        lastLines = lines
        lap(1)
        if (lines.size < 4) return emptyList()

        val frameArea = (w * h).toFloat()
        val maxPar = config.maxOppositeEdgeAngle * PI.toFloat() / 180f
        // Near-parallel pairs.
        data class Pair(val a: SupportLine, val b: SupportLine, val dir: Float)
        val pairs = ArrayList<Pair>()
        for (i in lines.indices) for (j in i + 1 until lines.size) {
            val a = lines[i]; val b = lines[j]
            val d = angleDiff(a.theta, b.theta)
            if (d > maxPar) continue
            // Separation measured at the image centre along the mean normal.
            // Normals near 0 and near PI point in opposite directions: flip one before comparing.
            val flip = if (abs(a.theta - b.theta) > PI / 2) -1f else 1f
            val sep = abs(distanceFromPoint(a, w / 2f, h / 2f) - flip * distanceFromPoint(b, w / 2f, h / 2f))
            if (sep < minDim * 0.08f) continue
            pairs.add(Pair(a, b, meanTheta(a.theta, b.theta)))
        }
        val candidates = ArrayList<QuadCandidate>()
        rejects.fill(0)
        val minAngle = config.minCornerAngle
        for (i in pairs.indices) for (j in i + 1 until pairs.size) {
            val p = pairs[i]; val q = pairs[j]
            val cross = angleDiff(p.dir, q.dir)
            if (cross < (90f - (90f - minAngle) * 1.2f) * PI.toFloat() / 180f) { rejects[0]++; continue }
            val c1 = intersect(p.a, q.a) ?: continue
            val c2 = intersect(p.a, q.b) ?: continue
            val c3 = intersect(p.b, q.b) ?: continue
            val c4 = intersect(p.b, q.a) ?: continue
            // Cheap prefilters on the cyclic corners (a∩c, a∩d, b∩d, b∩c) before the costly checks.
            val cyc = floatArrayOf(c1.x, c1.y, c2.x, c2.y, c3.x, c3.y, c4.x, c4.y)
            var area2 = 0f
            for (k in 0 until 4) { val n = (k + 1) % 4; area2 += cyc[2 * k] * cyc[2 * n + 1] - cyc[2 * n] * cyc[2 * k + 1] }
            val areaR = abs(area2) / 2f / frameArea
            if (areaR < config.minAreaRatio || areaR > config.maxAreaRatio) { rejects[3]++; continue }
            val s1 = c1.distanceTo(c2) + c3.distanceTo(c4); val s2 = c2.distanceTo(c3) + c4.distanceTo(c1)
            val apparent = if (s1 > s2) s1 / max(s2, 1e-3f) else s2 / max(s1, 1e-3f)
            // Perspective can move the apparent ratio a lot, so this bound is loose (true ratio checked below).
            if (apparent < targetAspect * 0.55f || apparent > targetAspect * 1.8f) { rejects[5]++; continue }
            val pts = listOf(c1, c2, c3, c4)
            // Allow corners a little outside the frame so partially visible cards are still reported (as incomplete).
            if (pts.any { it.x < -0.15f * w || it.y < -0.15f * h || it.x > 1.15f * w || it.y > 1.15f * h }) { rejects[1]++; continue }
            val quad = GeometryUtils.orderCorners(pts)
            if (!GeometryUtils.isConvex(quad)) { rejects[2]++; continue }
            val areaRatio = quad.area() / frameArea
            if (areaRatio < config.minAreaRatio || areaRatio > config.maxAreaRatio) { rejects[3]++; continue }
            val angles = GeometryUtils.interiorAngles(quad)
            if (angles.any { it < minAngle || it > 180f - minAngle }) { rejects[4]++; continue }
            val aspect = AspectRatioEstimator.estimate(quad, w, h)
            val aspectDev = abs(aspect - targetAspect) / targetAspect
            if (aspectDev > config.aspectRatioTolerance) { rejects[5]++; continue }
            val support = edgeSupport(edges, quad, failBelow = config.minEdgeSupport * 0.6f)
            if (support.min < config.minEdgeSupport * 0.6f) { rejects[6]++; continue }

            val aspectScore = gauss(aspectDev, config.aspectRatioTolerance / 2f)
            val angleScore = angles.map { gauss(abs(it - 90f) / 90f, 0.25f) }.average().toFloat()
            val supportScore = 0.6f * support.mean + 0.4f * support.min
            // Mild preference for larger outlines: inner rectangles (photo, barcode) are not the card.
            val sizeScore = min(1f, sqrt(areaRatio / 0.25f))
            val score = supportScore * (0.55f + 0.45f * aspectScore) * (0.8f + 0.2f * angleScore) * (0.85f + 0.15f * sizeScore)
            candidates.add(QuadCandidate(quad, support.mean, support.min, aspect, areaRatio, score.coerceIn(0f, 1f)))
        }
        lap(2)
        candidates.sortByDescending { it.score }
        // Drop near-duplicates of better candidates.
        val out = ArrayList<QuadCandidate>()
        val dupTol = minDim * 0.03f
        for (c in candidates) {
            if (out.none { GeometryUtils.quadDistance(it.quad, c.quad) < dupTol }) out.add(c)
            if (out.size >= maxCandidates) break
        }
        return out
    }

    internal class Support(val mean: Float, val min: Float, val sides: FloatArray)

    /**
     * Fraction of each side backed by an edge pixel whose gradient is perpendicular to the side,
     * weighted by polarity consistency (a real card border is consistently brighter or darker
     * than its background along a side).
     */
    /** @param failBelow stop as soon as one side scores below this (the quad is rejected anyway). */
    internal fun edgeSupport(edges: EdgeMap, quad: Quad, samples: Int = 36, radius: Int = 2, failBelow: Float = -1f): Support {
        val c = quad.corners
        val sides = FloatArray(4)
        for (s in 0 until 4) {
            val a = c[s]; val b = c[(s + 1) % 4]
            val dx = b.x - a.x; val dy = b.y - a.y
            val len = sqrt(dx * dx + dy * dy)
            if (len < 1f) return Support(0f, 0f, sides)
            val nx = -dy / len; val ny = dx / len
            var hits = 0; var pos = 0; var valid = 0
            for (k in 0 until samples) {
                val t = 0.08f + 0.84f * k / (samples - 1)
                val px = a.x + dx * t; val py = a.y + dy * t
                if (px < 1 || py < 1 || px > edges.width - 2 || py > edges.height - 2) continue
                valid++
                var found = 0
                for (r in 0..radius) {
                    for (sgn in if (r == 0) intArrayOf(1) else intArrayOf(1, -1)) {
                        val x = (px + nx * r * sgn + 0.5f).toInt(); val y = (py + ny * r * sgn + 0.5f).toInt()
                        if (!edges.isEdge(x, y)) continue
                        val i = y * edges.width + x
                        val gx = edges.gx[i].toFloat(); val gy = edges.gy[i].toFloat()
                        val gm = sqrt(gx * gx + gy * gy)
                        if (gm < 1f) continue
                        val dot = (gx * nx + gy * ny) / gm
                        if (abs(dot) > 0.85f) { found = if (dot > 0) 1 else -1; break }
                    }
                    if (found != 0) break
                }
                if (found != 0) { hits++; if (found > 0) pos++ }
            }
            if (valid < samples / 3) { sides[s] = 0f; continue }
            val coverage = hits.toFloat() / valid
            val polarity = if (hits == 0) 0f else abs(2f * pos - hits) / hits
            sides[s] = coverage * (0.6f + 0.4f * polarity)
            if (sides[s] < failBelow) return Support(0f, sides[s], sides)
        }
        return Support(sides.average().toFloat(), sides.min(), sides)
    }

    private fun gauss(x: Float, sigma: Float): Float = exp(-(x * x) / (2 * sigma * sigma))

    private fun distanceFromPoint(l: SupportLine, x: Float, y: Float): Float = x * l.cosT + y * l.sinT - l.rho

    private fun intersect(a: SupportLine, b: SupportLine): Point? {
        val det = a.cosT * b.sinT - a.sinT * b.cosT
        if (abs(det) < 1e-4f) return null
        return Point((a.rho * b.sinT - b.rho * a.sinT) / det, (b.rho * a.cosT - a.rho * b.cosT) / det)
    }

    private fun angleDiff(t1: Float, t2: Float): Float {
        var d = abs(t1 - t2)
        if (d > PI / 2) d = PI.toFloat() - d
        return d
    }

    private fun meanTheta(t1: Float, t2: Float): Float {
        var b = t2
        if (abs(t1 - b) > PI / 2) b += if (b < t1) PI.toFloat() else -PI.toFloat()
        var m = (t1 + b) / 2f
        if (m < 0) m += PI.toFloat()
        if (m >= PI) m -= PI.toFloat()
        return m
    }
}

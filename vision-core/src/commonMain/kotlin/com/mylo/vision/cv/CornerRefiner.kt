package com.mylo.vision.cv

import com.mylo.vision.geometry.GeometryUtils
import com.mylo.vision.image.LumaSource
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sub-pixel refinement of a coarse quad on a (possibly much larger) luminance source: for each side,
 * search along the normal for the strongest intensity step, robustly fit a line through the hits
 * and intersect adjacent lines. Corners of rounded cards become the virtual sharp corners, which is
 * what a perspective warp needs.
 */
public object CornerRefiner {

    /**
     * @param quad coarse quad in [source] pixel coordinates.
     * @param searchRadius half search length along the normal, in source pixels.
     * @return refined quad, or the input when refinement is not reliable.
     */
    public fun refine(source: LumaSource, quad: Quad, searchRadius: Float, samplesPerSide: Int = 48): Quad {
        val c = quad.corners
        val lines = arrayOfNulls<FloatArray>(4) // (nx, ny, d): nx*x + ny*y = d
        for (s in 0 until 4) {
            val a = c[s]; val b = c[(s + 1) % 4]
            lines[s] = fitSide(source, a, b, searchRadius, samplesPerSide) ?: return quad
        }
        val out = ArrayList<Point>(4)
        for (i in 0 until 4) {
            // Corner i is the intersection of side (i-1) and side i.
            val l1 = lines[(i + 3) % 4]!!; val l2 = lines[i]!!
            val det = l1[0] * l2[1] - l1[1] * l2[0]
            if (abs(det) < 1e-6f) return quad
            val p = Point((l1[2] * l2[1] - l2[2] * l1[1]) / det, (l1[0] * l2[2] - l2[0] * l1[2]) / det)
            // Refinement must stay local.
            if (p.distanceTo(c[i]) > searchRadius * 2.5f) return quad
            out.add(p)
        }
        val q = Quad.fromList(out)
        return if (GeometryUtils.isConvex(q)) q else quad
    }

    private fun fitSide(src: LumaSource, a: Point, b: Point, radius: Float, n: Int): FloatArray? {
        val dx = b.x - a.x; val dy = b.y - a.y
        val len = sqrt(dx * dx + dy * dy)
        if (len < 4f) return null
        val nx = -dy / len; val ny = dx / len
        val step = 0.5f
        val steps = (radius / step).toInt()
        val xs = FloatArray(n); val ys = FloatArray(n); val ws = FloatArray(n)
        var m = 0
        // Determine the dominant polarity first so stray internal edges don't win.
        val signs = IntArray(n)
        val offs = FloatArray(n)
        val mags = FloatArray(n)
        for (k in 0 until n) {
            val t = 0.1f + 0.8f * k / (n - 1)
            val px = a.x + dx * t; val py = a.y + dy * t
            if (px < 1 || py < 1 || px > src.uprightWidth - 2 || py > src.uprightHeight - 2) { signs[k] = 0; continue }
            var best = 0f; var bestOff = 0f
            for (j in -steps..steps) {
                val o = j * step
                val d = src.sampleLuma(px + nx * (o + step), py + ny * (o + step)) -
                    src.sampleLuma(px + nx * (o - step), py + ny * (o - step))
                if (abs(d) > abs(best)) { best = d; bestOff = o }
            }
            signs[k] = if (best > 0) 1 else if (best < 0) -1 else 0
            offs[k] = bestOff; mags[k] = abs(best)
        }
        var pos = 0; var neg = 0
        for (k in 0 until n) { if (signs[k] > 0) pos++ else if (signs[k] < 0) neg++ }
        val polarity = if (pos >= neg) 1 else -1
        for (k in 0 until n) {
            if (signs[k] != polarity || mags[k] < 6f) continue
            val t = 0.1f + 0.8f * k / (n - 1)
            xs[m] = a.x + dx * t + nx * offs[k]
            ys[m] = a.y + dy * t + ny * offs[k]
            ws[m] = 1f
            m++
        }
        if (m < n / 3) return null
        var line = fitLine(xs, ys, ws, m) ?: return null
        // One reweighting pass to drop outliers (fingers, print near the border).
        repeat(2) {
            var kept = 0
            for (i in 0 until m) {
                val r = abs(line[0] * xs[i] + line[1] * ys[i] - line[2])
                ws[i] = if (r < 1.5f + radius * 0.08f) 1f else 0f
                if (ws[i] > 0) kept++
            }
            if (kept < n / 4) return null
            line = fitLine(xs, ys, ws, m) ?: return null
        }
        return line
    }

    /** Total least squares line fit, returns (nx, ny, d). */
    private fun fitLine(xs: FloatArray, ys: FloatArray, ws: FloatArray, m: Int): FloatArray? {
        var sw = 0f; var mx = 0f; var my = 0f
        for (i in 0 until m) { sw += ws[i]; mx += ws[i] * xs[i]; my += ws[i] * ys[i] }
        if (sw < 3f) return null
        mx /= sw; my /= sw
        var sxx = 0f; var syy = 0f; var sxy = 0f
        for (i in 0 until m) {
            val ex = xs[i] - mx; val ey = ys[i] - my
            sxx += ws[i] * ex * ex; syy += ws[i] * ey * ey; sxy += ws[i] * ex * ey
        }
        // Direction = principal eigenvector; normal is perpendicular.
        val theta = 0.5f * atan2(2f * sxy, sxx - syy)
        val dxv = cos(theta); val dyv = sin(theta)
        val nx = -dyv; val ny = dxv
        return floatArrayOf(nx, ny, nx * mx + ny * my)
    }
}

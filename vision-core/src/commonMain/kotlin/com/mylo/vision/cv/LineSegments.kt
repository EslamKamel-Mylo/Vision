package com.mylo.vision.cv

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * An infinite support line in normal form `x*cos(theta) + y*sin(theta) = rho`, theta in [0, PI),
 * built from one or more collinear edge segments.
 *
 * @property length total length (px) of the edge segments supporting the line.
 * @property tMin/tMax extent of the supporting segments along the line direction.
 */
public data class SupportLine(val theta: Float, val rho: Float, val length: Float, val tMin: Float, val tMax: Float) {
    val cosT: Float get() = cos(theta)
    val sinT: Float get() = sin(theta)
}

/**
 * Lightweight straight-segment extractor: traces Canny edge chains, splits them into straight
 * pieces (Douglas-Peucker), keeps long pieces and merges collinear ones into [SupportLine]s.
 *
 * Compared with a Hough transform this ignores text, guilloché print and barcode texture (which only
 * produce short pieces) and naturally re-joins a card edge interrupted by a finger.
 */
internal class SegmentDetector {
    private var visited = BooleanArray(0)
    private var chainX = IntArray(0)
    private var chainY = IntArray(0)
    private var traceX = IntArray(0)
    private var traceY = IntArray(0)

    fun detect(edges: EdgeMap, minSegmentLength: Float, maxLines: Int): List<SupportLine> {
        val w = edges.width; val h = edges.height; val n = w * h
        if (visited.size < n) { visited = BooleanArray(n); chainX = IntArray(n); chainY = IntArray(n) } else visited.fill(false, 0, n)
        val groups = ArrayList<Group>()
        val e = edges.edges
        if (traceX.size < min(n, 65536)) { traceX = IntArray(min(n, 65536)); traceY = IntArray(traceX.size) }
        val tmpX = traceX; val tmpY = traceY
        for (start in 0 until n) {
            if (e[start].toInt() == 0 || visited[start]) continue
            // Trace forward from start, then backward, giving one ordered chain.
            val fwd = trace(edges, start, tmpX, tmpY, 0)
            var len = 0
            for (k in fwd - 1 downTo 0) { chainX[len] = tmpX[k]; chainY[len] = tmpY[k]; len++ }
            // fwd[0] is start; trace again from start for the other direction.
            val back = trace(edges, start, tmpX, tmpY, 0, skipStartMark = true)
            for (k in 1 until back) { chainX[len] = tmpX[k]; chainY[len] = tmpY[k]; len++ }
            if (len >= minSegmentLength) split(0, len - 1, minSegmentLength, groups)
        }
        // Merge collinear groups (longest first).
        groups.sortByDescending { it.length }
        val merged = ArrayList<Group>()
        for (g in groups) {
            val line = g.line()
            val target = merged.firstOrNull { it.canMerge(line, g) }
            if (target != null) target.absorb(g) else merged.add(g)
        }
        return merged.map { it.toSupportLine() }.sortedByDescending { it.length }.take(maxLines)
    }

    /**
     * 8-connected walk that, at junctions, continues in the direction most aligned with the recent
     * heading, so straight borders stay in one chain even where print or fingers touch them.
     * Returns number of points written.
     */
    private fun trace(edges: EdgeMap, start: Int, xs: IntArray, ys: IntArray, from: Int, skipStartMark: Boolean = false): Int {
        val w = edges.width; val h = edges.height
        var cur = start
        var count = from
        if (!skipStartMark) visited[start] = true
        xs[count] = start % w; ys[count] = start / w; count++
        var hx = 0f; var hy = 0f // smoothed heading
        while (count < xs.size) {
            val cx = cur % w; val cy = cur / w
            var next = -1; var bestScore = -10f
            for (k in 0 until 8) {
                val nx = cx + DX[k]; val ny = cy + DY[k]
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                val j = ny * w + nx
                if (edges.edges[j].toInt() == 0 || visited[j]) continue
                val len = if (k < 4) 1f else 1.4142f
                // Without a heading yet prefer 4-neighbours; afterwards prefer straight continuation.
                val score = if (hx == 0f && hy == 0f) (if (k < 4) 1f else 0.5f) else (DX[k] * hx + DY[k] * hy) / len
                if (score > bestScore) { bestScore = score; next = j }
            }
            if (next < 0) break
            visited[next] = true
            val nx = next % w; val ny = next / w
            hx = 0.7f * hx + 0.3f * (nx - cx); hy = 0.7f * hy + 0.3f * (ny - cy)
            xs[count] = nx; ys[count] = ny; count++
            cur = next
        }
        return count
    }

    /** Iterative Douglas-Peucker split of chain[a..b] into straight pieces. */
    private fun split(a0: Int, b0: Int, minLen: Float, out: MutableList<Group>) {
        val stack = ArrayDeque<Long>()
        stack.addLast((a0.toLong() shl 32) or b0.toLong())
        while (stack.isNotEmpty()) {
            val v = stack.removeLast()
            val a = (v shr 32).toInt(); val b = (v and 0xFFFFFFFFL).toInt()
            if (b - a + 1 < minLen) continue
            val ax = chainX[a].toFloat(); val ay = chainY[a].toFloat()
            val bx = chainX[b].toFloat(); val by = chainY[b].toFloat()
            val dx = bx - ax; val dy = by - ay
            val l = sqrt(dx * dx + dy * dy)
            if (l < minLen * 0.7f) {
                // Chain folds back on itself (curved/noisy); split in the middle.
                if (b - a > 4) { val m = (a + b) / 2; stack.addLast((a.toLong() shl 32) or m.toLong()); stack.addLast(((m + 1).toLong() shl 32) or b.toLong()) }
                continue
            }
            var worst = 0f; var wi = -1
            for (i in a + 1 until b) {
                val d = abs((chainX[i] - ax) * dy - (chainY[i] - ay) * dx) / l
                if (d > worst) { worst = d; wi = i }
            }
            if (worst > 1.5f && wi > 0) {
                stack.addLast((a.toLong() shl 32) or wi.toLong())
                stack.addLast((wi.toLong() shl 32) or b.toLong())
            } else {
                val g = Group()
                for (i in a..b) g.add(chainX[i].toFloat(), chainY[i].toFloat())
                g.length = l
                out.add(g)
            }
        }
    }

    /** Running sums for a total-least-squares line fit; merging is just adding sums. */
    private class Group {
        var n = 0.0; var sx = 0.0; var sy = 0.0; var sxx = 0.0; var syy = 0.0; var sxy = 0.0
        var length = 0f
        var tMin = Float.MAX_VALUE; var tMax = -Float.MAX_VALUE
        private val pts = ArrayList<Float>() // endpoints only: x0,y0,x1,y1 of each member

        fun add(x: Float, y: Float) {
            n += 1; sx += x; sy += y; sxx += x * x; syy += y * y; sxy += x * y
            if (pts.size < 2) { pts.add(x); pts.add(y) } else if (pts.size >= 4) { pts[2] = x; pts[3] = y } else { pts.add(x); pts.add(y) }
        }

        fun line(): FloatArray { // theta, rho
            val mx = sx / n; val my = sy / n
            val cxx = sxx / n - mx * mx; val cyy = syy / n - my * my; val cxy = sxy / n - mx * my
            val dirAngle = 0.5 * atan2(2 * cxy, cxx - cyy)
            var theta = dirAngle + PI / 2 // normal
            while (theta < 0) theta += PI
            while (theta >= PI) theta -= PI
            val rho = mx * cos(theta) + my * sin(theta)
            return floatArrayOf(theta.toFloat(), rho.toFloat())
        }

        fun endpoints(): List<Pair<Float, Float>> = pts.chunked(2).map { it[0] to it[1] }

        fun canMerge(other: FloatArray, g: Group): Boolean {
            val mine = line()
            var dt = abs(mine[0] - other[0])
            if (dt > PI / 2) dt = (PI - dt).toFloat()
            if (dt > 3f * PI.toFloat() / 180f) return false
            val c = cos(mine[0]); val s = sin(mine[0])
            return g.endpoints().all { (x, y) -> abs(x * c + y * s - mine[1]) < 3f }
        }

        fun absorb(g: Group) {
            n += g.n; sx += g.sx; sy += g.sy; sxx += g.sxx; syy += g.syy; sxy += g.sxy
            length += g.length
            g.endpoints().forEach { (x, y) -> pts.add(x); pts.add(y) }
        }

        fun toSupportLine(): SupportLine {
            val l = line()
            val c = cos(l[0]); val s = sin(l[0])
            var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
            for ((x, y) in endpoints()) { val t = -x * s + y * c; if (t < lo) lo = t; if (t > hi) hi = t }
            return SupportLine(l[0], l[1], length, lo, hi)
        }
    }

    companion object {
        private val DX = intArrayOf(1, 0, -1, 0, 1, -1, -1, 1)
        private val DY = intArrayOf(0, 1, 0, -1, 1, 1, -1, -1)
    }
}

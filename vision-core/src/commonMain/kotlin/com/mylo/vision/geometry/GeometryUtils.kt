package com.mylo.vision.geometry

import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.sqrt

public object GeometryUtils {

    /**
     * Orders 4 arbitrary corner points into [Quad] document order (TL, TR, BR, BL), clockwise,
     * starting with a **long** edge so the quad reads as a landscape card. Of the two long edges
     * the upper one (smaller mean `y`) becomes the top edge. The remaining 180° ambiguity is
     * resolved later by the classifier (see [Quad.rotated180]).
     */
    public fun orderCorners(points: List<Point>): Quad {
        require(points.size == 4)
        val cx = points.sumOf { it.x.toDouble() }.toFloat() / 4f
        val cy = points.sumOf { it.y.toDouble() }.toFloat() / 4f
        // y grows downwards, so increasing atan2 is clockwise on screen.
        val cw = points.sortedBy { atan2((it.y - cy).toDouble(), (it.x - cx).toDouble()) }
        val len = FloatArray(4) { cw[it].distanceTo(cw[(it + 1) % 4]) }
        val longStart = if (len[0] + len[2] >= len[1] + len[3]) 0 else 1
        val alt = longStart + 2
        fun midY(i: Int) = (cw[i % 4].y + cw[(i + 1) % 4].y) / 2f
        fun midX(i: Int) = (cw[i % 4].x + cw[(i + 1) % 4].x) / 2f
        val start = when {
            abs(midY(longStart) - midY(alt)) > 1e-3f -> if (midY(longStart) < midY(alt)) longStart else alt
            else -> if (midX(longStart) < midX(alt)) longStart else alt
        }
        return Quad(cw[start % 4], cw[(start + 1) % 4], cw[(start + 2) % 4], cw[(start + 3) % 4])
    }

    public fun isConvex(q: Quad): Boolean {
        val c = q.corners
        var sign = 0
        for (i in 0 until 4) {
            val a = c[i]; val b = c[(i + 1) % 4]; val d = c[(i + 2) % 4]
            val cross = (b.x - a.x) * (d.y - b.y) - (b.y - a.y) * (d.x - b.x)
            if (abs(cross) < 1e-9f) return false
            val s = if (cross > 0) 1 else -1
            if (sign == 0) sign = s else if (s != sign) return false
        }
        return true
    }

    /** Interior angles in degrees, in corner order. */
    public fun interiorAngles(q: Quad): FloatArray {
        val c = q.corners
        return FloatArray(4) { i ->
            val p = c[i]; val prev = c[(i + 3) % 4]; val next = c[(i + 1) % 4]
            angleBetween(prev - p, next - p)
        }
    }

    public fun angleBetween(a: Point, b: Point): Float {
        val na = sqrt(a.x * a.x + a.y * a.y)
        val nb = sqrt(b.x * b.x + b.y * b.y)
        if (na < 1e-9f || nb < 1e-9f) return 0f
        val cos = ((a.x * b.x + a.y * b.y) / (na * nb)).coerceIn(-1f, 1f)
        return (acos(cos.toDouble()) * 180.0 / kotlin.math.PI).toFloat()
    }

    /** Intersection of the infinite lines (p1,p2) and (p3,p4), or null when (nearly) parallel. */
    public fun intersect(p1: Point, p2: Point, p3: Point, p4: Point): Point? {
        val d = (p1.x - p2.x) * (p3.y - p4.y) - (p1.y - p2.y) * (p3.x - p4.x)
        if (abs(d) < 1e-9f) return null
        val a = p1.x * p2.y - p1.y * p2.x
        val b = p3.x * p4.y - p3.y * p4.x
        return Point((a * (p3.x - p4.x) - (p1.x - p2.x) * b) / d, (a * (p3.y - p4.y) - (p1.y - p2.y) * b) / d)
    }

    /** Largest displacement of corresponding corners between two quads. */
    public fun maxCornerDisplacement(a: Quad, b: Quad): Float {
        val ca = a.corners; val cb = b.corners
        var m = 0f
        for (i in 0 until 4) m = maxOf(m, ca[i].distanceTo(cb[i]))
        return m
    }

    /**
     * Displacement between two quads that ignores corner labelling (same physical quad with a
     * different start corner or a 180° relabel counts as identical).
     */
    public fun quadDistance(a: Quad, b: Quad): Float {
        val ca = a.corners; val cb = b.corners
        var best = Float.MAX_VALUE
        for (shift in 0 until 4) {
            var m = 0f
            for (i in 0 until 4) m = maxOf(m, ca[i].distanceTo(cb[(i + shift) % 4]))
            if (m < best) best = m
        }
        return best
    }
}

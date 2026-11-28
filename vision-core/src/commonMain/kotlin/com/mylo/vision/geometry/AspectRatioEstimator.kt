package com.mylo.vision.geometry

import com.mylo.vision.model.Quad
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Estimates the **true** width/height ratio of a planar rectangle from its perspective projection
 * (Zhang & He, "Whiteboard scanning and image enhancement", 2007). Assumes square pixels and the
 * principal point at the image centre. Falls back to the mean-edge ratio when the projection is
 * nearly affine (focal length unobservable) or the estimate is implausible.
 *
 * This lets the detector tell an ID-1 card (1.586) apart from an A4 sheet (1.414) or a phone
 * (~2.0-2.2) even when the card is strongly tilted.
 */
public object AspectRatioEstimator {

    /** Simple ratio of mean long edges to mean short edges (always >= 1). */
    public fun apparentRatio(q: Quad): Float {
        val w = q.meanWidth(); val h = q.meanHeight()
        if (w <= 0f || h <= 0f) return 0f
        return max(w / h, h / w)
    }

    /**
     * Assumed focal length (fraction of the longest image side) used when it cannot be recovered
     * from the quad (one pair of edges parallel in the image). 0.75 ~ a 26 mm-equivalent phone main camera.
     */
    public var defaultFocalFactor: Float = 0.75f

    /**
     * @param imageWidth/imageHeight dimensions of the image the quad's pixel coordinates refer to.
     * @return estimated true ratio >= 1.
     */
    public fun estimate(q: Quad, imageWidth: Int, imageHeight: Int): Float {
        val u0 = imageWidth / 2.0; val v0 = imageHeight / 2.0
        // Zhang's notation: m1 = TL, m2 = TR, m3 = BL, m4 = BR.
        val m1 = doubleArrayOf(q.topLeft.x - u0, q.topLeft.y - v0, 1.0)
        val m2 = doubleArrayOf(q.topRight.x - u0, q.topRight.y - v0, 1.0)
        val m3 = doubleArrayOf(q.bottomLeft.x - u0, q.bottomLeft.y - v0, 1.0)
        val m4 = doubleArrayOf(q.bottomRight.x - u0, q.bottomRight.y - v0, 1.0)
        val d2 = dot(cross(m2, m4), m3)
        val d3 = dot(cross(m3, m4), m2)
        if (abs(d2) < 1e-9 || abs(d3) < 1e-9) return apparentRatio(q)
        val k2 = dot(cross(m1, m4), m3) / d2
        val k3 = dot(cross(m1, m4), m2) / d3
        val n2 = DoubleArray(3) { k2 * m2[it] - m1[it] }
        val n3 = DoubleArray(3) { k3 * m3[it] - m1[it] }

        val scale = max(imageWidth, imageHeight).toDouble()
        val n2xy = sqrt(n2[0] * n2[0] + n2[1] * n2[1])
        val n3xy = sqrt(n3[0] * n3[0] + n3[1] * n3[1])
        if (n2xy <= 0 || n3xy <= 0) return apparentRatio(q)
        // |n_z| * scale / |n_xy| measures how far from affine each direction is.
        val p2 = abs(n2[2]) * scale / n2xy
        val p3 = abs(n3[2]) * scale / n3xy
        var f2 = (defaultFocalFactor * scale).let { it * it }
        if (p2 > 0.02 && p3 > 0.02) {
            val est = -(n2[0] * n3[0] + n2[1] * n3[1]) / (n2[2] * n3[2])
            if (est > (0.3 * scale) * (0.3 * scale) && est < (3 * scale) * (3 * scale)) f2 = est
        }
        val num = (n2xy * n2xy) / f2 + n2[2] * n2[2]
        val den = (n3xy * n3xy) / f2 + n3[2] * n3[2]
        if (num <= 0 || den <= 0) return apparentRatio(q)
        val r = sqrt(num / den).toFloat()
        val result = if (r >= 1f) r else 1f / r
        // Guard against numerical blow-ups: never deviate wildly from the apparent ratio.
        val apparent = apparentRatio(q)
        return if (result > apparent * 1.6f || result < apparent / 1.6f) apparent else result
    }

    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    )

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}

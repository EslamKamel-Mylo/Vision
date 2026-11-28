package com.mylo.vision.geometry

import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import kotlin.math.abs

/** 3x3 projective transform, row-major. Maps (x, y) -> (x', y'). */
public class Homography internal constructor(internal val m: DoubleArray) {

    public fun map(x: Double, y: Double): Point {
        val w = m[6] * x + m[7] * y + m[8]
        return Point(((m[0] * x + m[1] * y + m[2]) / w).toFloat(), ((m[3] * x + m[4] * y + m[5]) / w).toFloat())
    }

    public companion object {
        /**
         * Homography mapping the axis-aligned rectangle `(0,0)-(width-1,height-1)` onto [quad]
         * (rectangle TL->quad TL, etc.). Used for inverse-mapping when warping.
         */
        public fun rectToQuad(width: Int, height: Int, quad: Quad): Homography {
            val w = (width - 1).toDouble(); val h = (height - 1).toDouble()
            return fromPoints(
                doubleArrayOf(0.0, 0.0, w, 0.0, w, h, 0.0, h),
                quad.corners.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) }.toDoubleArray(),
            )
        }

        /** Solves the 8 DOF homography from 4 point correspondences (src -> dst). */
        public fun fromPoints(src: DoubleArray, dst: DoubleArray): Homography {
            val a = Array(8) { DoubleArray(9) }
            for (i in 0 until 4) {
                val x = src[2 * i]; val y = src[2 * i + 1]
                val u = dst[2 * i]; val v = dst[2 * i + 1]
                a[2 * i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
                a[2 * i + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
            }
            // Gaussian elimination with partial pivoting.
            for (col in 0 until 8) {
                var piv = col
                for (r in col + 1 until 8) if (abs(a[r][col]) > abs(a[piv][col])) piv = r
                require(abs(a[piv][col]) > 1e-12) { "Degenerate quad" }
                val t = a[col]; a[col] = a[piv]; a[piv] = t
                for (r in 0 until 8) if (r != col) {
                    val f = a[r][col] / a[col][col]
                    if (f != 0.0) for (c in col until 9) a[r][c] -= f * a[col][c]
                }
            }
            val h = DoubleArray(9)
            for (i in 0 until 8) h[i] = a[i][8] / a[i][i]
            h[8] = 1.0
            return Homography(h)
        }
    }
}

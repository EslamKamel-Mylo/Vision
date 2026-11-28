package com.mylo.vision.cv

import com.mylo.vision.geometry.Homography
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.LumaFrame
import com.mylo.vision.image.LumaSource
import com.mylo.vision.image.bilinear
import com.mylo.vision.image.RgbImage
import com.mylo.vision.model.Quad

/**
 * Perspective rectification. Platform modules may provide accelerated implementations
 * (e.g. OpenCV `warpPerspective` on Android); [KotlinPerspectiveWarper] is the portable default.
 *
 * Quads are in **pixel** coordinates of the source (upright), in document order.
 */
public interface PerspectiveWarper {
    /** @param outsideColor ARGB colour for output pixels that map outside the source image. */
    public fun warpRgb(source: RgbImage, quad: Quad, outWidth: Int, outHeight: Int, outsideColor: Int = WHITE): RgbImage
    public fun warpLuma(source: LumaSource, quad: Quad, outWidth: Int, outHeight: Int): GrayImage
}

/** Opaque white (default fill outside the source). */
public const val WHITE: Int = -1

public object KotlinPerspectiveWarper : PerspectiveWarper {

    override fun warpRgb(source: RgbImage, quad: Quad, outWidth: Int, outHeight: Int, outsideColor: Int): RgbImage {
        val m = Homography.rectToQuad(outWidth, outHeight, quad).m
        val out = IntArray(outWidth * outHeight)
        val maxX = source.width - 0.5f; val maxY = source.height - 0.5f
        for (y in 0 until outHeight) {
            // Projective coordinates advance linearly along a row: one division per pixel, no matrix product.
            var nx = m[1] * y + m[2]; var ny = m[4] * y + m[5]; var nw = m[7] * y + m[8]
            val row = y * outWidth
            for (x in 0 until outWidth) {
                val sx = (nx / nw).toFloat(); val sy = (ny / nw).toFloat()
                out[row + x] = if (sx < -0.5f || sy < -0.5f || sx > maxX || sy > maxY) outsideColor else ImageOps.sampleRgb(source, sx, sy)
                nx += m[0]; ny += m[3]; nw += m[6]
            }
        }
        return RgbImage(outWidth, outHeight, out)
    }

    override fun warpLuma(source: LumaSource, quad: Quad, outWidth: Int, outHeight: Int): GrayImage {
        val m = Homography.rectToQuad(outWidth, outHeight, quad).m.copyOf()
        val out = ByteArray(outWidth * outHeight)
        // Fold the camera-buffer orientation (raw = A * upright + c) into the homography so raw pixels
        // are sampled directly, without a virtual call per pixel.
        val raw: ByteArray?; val rw: Int; val rh: Int; val stride: Int
        when (source) {
            is LumaFrame -> {
                val r0 = doubleArrayOf(source.ax.toDouble(), source.bx.toDouble(), source.cx.toDouble())
                val r1 = doubleArrayOf(source.ay.toDouble(), source.by.toDouble(), source.cy.toDouble())
                val a = DoubleArray(9)
                for (c in 0 until 3) {
                    a[c] = r0[0] * m[c] + r0[1] * m[3 + c] + r0[2] * m[6 + c]
                    a[3 + c] = r1[0] * m[c] + r1[1] * m[3 + c] + r1[2] * m[6 + c]
                    a[6 + c] = m[6 + c]
                }
                a.copyInto(m)
                raw = source.data; rw = source.width; rh = source.height; stride = source.rowStride
            }
            is GrayImage -> { raw = source.data; rw = source.width; rh = source.height; stride = source.width }
            else -> { raw = null; rw = 0; rh = 0; stride = 0 }
        }
        for (y in 0 until outHeight) {
            var nx = m[1] * y + m[2]; var ny = m[4] * y + m[5]; var nw = m[7] * y + m[8]
            val row = y * outWidth
            for (x in 0 until outWidth) {
                val sx = (nx / nw).toFloat(); val sy = (ny / nw).toFloat()
                val v = if (raw != null) bilinear(raw, rw, rh, stride, 0, sx, sy) else source.sampleLuma(sx, sy)
                out[row + x] = (v + 0.5f).toInt().coerceIn(0, 255).toByte()
                nx += m[0]; ny += m[3]; nw += m[6]
            }
        }
        return GrayImage(outWidth, outHeight, out)
    }
}

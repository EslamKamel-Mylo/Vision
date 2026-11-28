package com.mylo.vision.a4.capture

import com.mylo.vision.cv.KotlinPerspectiveWarper
import com.mylo.vision.cv.PerspectiveWarper
import com.mylo.vision.image.LumaSource
import com.mylo.vision.model.Quad
import kotlin.math.sqrt

/**
 * Compact content signature of a page, used to recognise "the same page is still in view" after a
 * capture (duplicate guard). The page is rectified to 192×256, box-averaged to 48×64 (≈ 4.4 mm cells
 * on A4, so text-line layout is captured but exact pixels are not), then z-normalised.
 * Contains no readable text; never stored.
 */
public object PageSignature {
    public const val WIDTH: Int = 48
    public const val HEIGHT: Int = 64

    public fun compute(source: LumaSource, quadPx: Quad, warper: PerspectiveWarper = KotlinPerspectiveWarper): FloatArray {
        val f = 4
        val big = warper.warpLuma(source, quadPx, WIDTH * f, HEIGHT * f)
        val out = FloatArray(WIDTH * HEIGHT)
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            var s = 0
            for (dy in 0 until f) for (dx in 0 until f) s += big[x * f + dx, y * f + dy]
            out[y * WIDTH + x] = s.toFloat() / (f * f)
        }
        big.data.fill(0)
        normalize(out)
        return out
    }

    /** Pearson correlation of two signatures, in [-1, 1]. */
    public fun correlation(a: FloatArray, b: FloatArray): Float {
        require(a.size == b.size) { "Signature size mismatch" }
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s / a.size
    }

    private fun normalize(v: FloatArray) {
        val mean = v.average().toFloat()
        var sq = 0f
        for (i in v.indices) { v[i] -= mean; sq += v[i] * v[i] }
        val std = sqrt(sq / v.size)
        if (std < 1e-3f) { v.fill(0f); return }
        for (i in v.indices) v[i] /= std
    }
}

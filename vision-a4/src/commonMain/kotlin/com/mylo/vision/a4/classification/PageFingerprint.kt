package com.mylo.vision.a4.classification

import com.mylo.vision.image.GrayImage
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Coarse layout descriptor of a rectified page: the ink density on a [PageFingerprint.LONG] x
 * [PageFingerprint.SHORT] grid (≈ √2, so each cell is square on an A-series page), lighting-normalised
 * and standardised (zero mean, unit length). Two fingerprints of the same printed form correlate
 * strongly whatever is handwritten on it; different forms do not. Comparing is a dot product (Pearson r).
 *
 * [values] are row-major, `values[y * width + x]`. A blank page has an all-zero fingerprint.
 */
public class Fingerprint(public val width: Int, public val height: Int, public val values: FloatArray) {
    init {
        require(values.size == width * height) { "fingerprint size mismatch" }
    }

    public val isLandscape: Boolean get() = width > height

    /** Pearson correlation in [-1, 1]; 0 when the grids differ in shape or either page is blank. */
    public fun correlation(other: Fingerprint): Float {
        if (other.width != width || other.height != height) return 0f
        var s = 0f
        for (i in values.indices) s += values[i] * other.values[i]
        return s
    }

    /** This fingerprint as it would be measured on the page rotated clockwise by [degrees] (multiple of 90). */
    public fun rotated(degrees: Int): Fingerprint {
        val d = ((degrees % 360) + 360) % 360
        require(d % 90 == 0) { "Rotation must be a multiple of 90" }
        val w = width; val h = height; val src = values
        return when (d) {
            0 -> this
            180 -> Fingerprint(w, h, FloatArray(w * h) { src[w * h - 1 - it] })
            90 -> Fingerprint(h, w, FloatArray(w * h).also { o -> for (y in 0 until h) for (x in 0 until w) o[x * h + (h - 1 - y)] = src[y * w + x] })
            else -> Fingerprint(h, w, FloatArray(w * h).also { o -> for (y in 0 until h) for (x in 0 until w) o[(w - 1 - x) * h + y] = src[y * w + x] })
        }
    }
}

public object PageFingerprint {
    /** Grid cells along the page's long and short side. */
    public const val LONG: Int = 40
    public const val SHORT: Int = 28

    /** Working pixels per cell side. */
    private const val CELL = 8
    /** Border strip ignored on every side (fraction of the side): absorbs crop error and desk slivers. */
    private const val MARGIN = 0.015f
    /** Background block = 2x2 cells. */
    private const val BLOCK = 2 * CELL
    /** Ink below this relative darkness is paper texture / noise. */
    private const val INK_FLOOR = 0.12f

    /**
     * Fingerprint of a tightly cropped page in its own orientation (landscape grid for a landscape image).
     * Any resolution works; ≥ 400 px on the long side is plenty.
     */
    public fun compute(page: GrayImage): Fingerprint {
        val landscape = page.width >= page.height
        val gw = if (landscape) LONG else SHORT
        val gh = if (landscape) SHORT else LONG
        val ww = gw * CELL; val wh = gh * CELL
        val work = areaResize(page, ww, wh)
        val bg = background(work, ww, wh)
        val cells = FloatArray(gw * gh)
        val bw = (ww + BLOCK - 1) / BLOCK
        for (y in 0 until wh) {
            val by = y / BLOCK
            for (x in 0 until ww) {
                val b = bg[by * bw + x / BLOCK]
                val v = work[y * ww + x]
                var ink = (b - v) / max(b, 40f)
                if (ink < INK_FLOOR) ink = 0f
                cells[(y / CELL) * gw + x / CELL] += min(ink, 1f)
            }
        }
        val n = (CELL * CELL).toFloat()
        for (i in cells.indices) cells[i] = sqrt(cells[i] / n)
        standardise(cells)
        return Fingerprint(gw, gh, cells)
    }

    /** Subtracts the mean and scales to unit length (all zeros when there is no structure). */
    internal fun standardise(v: FloatArray) {
        var mean = 0f
        for (x in v) mean += x
        mean /= v.size
        var norm = 0f
        for (i in v.indices) { v[i] -= mean; norm += v[i] * v[i] }
        norm = sqrt(norm)
        if (norm < 1e-4f) v.fill(0f) else for (i in v.indices) v[i] /= norm
    }

    /** Area-averaged resize of the page's inner region (minus [MARGIN]) to ww x wh, as floats. */
    private fun areaResize(src: GrayImage, ww: Int, wh: Int): FloatArray {
        val sw = src.width; val sh = src.height
        val x0 = sw * MARGIN; val x1 = sw * (1 - MARGIN)
        val y0 = sh * MARGIN; val y1 = sh * (1 - MARGIN)
        // Integral image over the source (Long: a 4096 x 4096 page would overflow Int).
        val iw = sw + 1
        val integral = LongArray(iw * (sh + 1))
        for (y in 0 until sh) {
            var row = 0L
            val base = y * sw
            for (x in 0 until sw) {
                row += src.data[base + x].toInt() and 0xFF
                integral[(y + 1) * iw + x + 1] = integral[y * iw + x + 1] + row
            }
        }
        val out = FloatArray(ww * wh)
        val sx = (x1 - x0) / ww; val sy = (y1 - y0) / wh
        for (y in 0 until wh) {
            val ya = (y0 + y * sy).toInt().coerceIn(0, sh - 1)
            val yb = max(ya + 1, (y0 + (y + 1) * sy).toInt().coerceIn(1, sh))
            for (x in 0 until ww) {
                val xa = (x0 + x * sx).toInt().coerceIn(0, sw - 1)
                val xb = max(xa + 1, (x0 + (x + 1) * sx).toInt().coerceIn(1, sw))
                val sum = integral[yb * iw + xb] - integral[ya * iw + xb] - integral[yb * iw + xa] + integral[ya * iw + xa]
                out[y * ww + x] = sum.toFloat() / ((xb - xa) * (yb - ya))
            }
        }
        return out
    }

    /**
     * Paper level per [BLOCK]: the 90th percentile of each block, then the max over its 3x3 neighbours
     * so blocks fully covered by print (QR codes, stamps, dense text) borrow the surrounding paper.
     */
    private fun background(img: FloatArray, w: Int, h: Int): FloatArray {
        val bw = (w + BLOCK - 1) / BLOCK; val bh = (h + BLOCK - 1) / BLOCK
        val p90 = FloatArray(bw * bh)
        val buf = FloatArray(BLOCK * BLOCK)
        for (by in 0 until bh) for (bx in 0 until bw) {
            var n = 0
            for (y in by * BLOCK until min(h, (by + 1) * BLOCK)) for (x in bx * BLOCK until min(w, (bx + 1) * BLOCK)) buf[n++] = img[y * w + x]
            buf.sort(0, n)
            p90[by * bw + bx] = buf[((n - 1) * 0.9f).toInt()]
        }
        val out = FloatArray(bw * bh)
        for (by in 0 until bh) for (bx in 0 until bw) {
            var m = 0f
            for (dy in -1..1) for (dx in -1..1) {
                val yy = by + dy; val xx = bx + dx
                if (yy in 0 until bh && xx in 0 until bw) m = max(m, p90[yy * bw + xx])
            }
            out[by * bw + bx] = m
        }
        return out
    }
}

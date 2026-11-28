package com.mylo.vision.classification

import com.mylo.vision.image.GrayImage
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Coarse layout fingerprint of a rectified card: mean luminance of a [COLS] x [ROWS] grid,
 * z-scored across cells. Personal content (face, name, numbers) is far below this resolution;
 * what remains is the printed layout (portrait block, text columns, digit row, barcode band),
 * which is fixed by the card design.
 *
 * Rotating the card by 180° simply reverses the descriptor.
 *
 * The classifier uses the [detrended] form: a least-squares plane across the grid is removed first,
 * so a light gradient over a hand-held card (lamp on one side, shadow of the hand) does not swamp
 * the layout. Measured leave-one-out on 21 real fronts: weakest correlation 0.34 -> 0.57, while
 * backs stay <= 0.37 and background quads <= 0.33.
 */
public object LayoutDescriptor {
    public const val COLS: Int = 16
    public const val ROWS: Int = 10

    public fun compute(card: GrayImage, margin: Float = 0.02f, raw: Boolean = false): FloatArray {
        val out = FloatArray(COLS * ROWS)
        val w = card.width; val h = card.height
        for (r in 0 until ROWS) for (c in 0 until COLS) {
            val x0 = (w * (margin + (1 - 2 * margin) * c / COLS)).toInt()
            val x1 = (w * (margin + (1 - 2 * margin) * (c + 1) / COLS)).toInt()
            val y0 = (h * (margin + (1 - 2 * margin) * r / ROWS)).toInt()
            val y1 = (h * (margin + (1 - 2 * margin) * (r + 1) / ROWS)).toInt()
            var s = 0L; var n = 0
            for (y in y0 until y1) for (x in x0 until x1) { s += card[x, y]; n++ }
            out[r * COLS + c] = if (n == 0) 0f else s.toFloat() / n
        }
        return if (raw) out else zScore(out)
    }

    /** [compute] with the illumination plane removed, z-scored. Use this for classification. */
    public fun computeDetrended(card: GrayImage, margin: Float = 0.02f): FloatArray = detrend(compute(card, margin, raw = true))

    /**
     * Removes the best-fit plane `a + b*col + c*row` (smooth illumination gradient) and z-scores.
     * Linear and sign-preserving, so `detrend(zScore(d)) == detrend(d)`.
     */
    public fun detrend(d: FloatArray): FloatArray {
        val cx = (COLS - 1) / 2f; val cy = (ROWS - 1) / 2f
        var sxx = 0f; var syy = 0f; var sxv = 0f; var syv = 0f; var sv = 0f
        for (i in d.indices) {
            val x = i % COLS - cx; val y = i / COLS - cy
            sxx += x * x; syy += y * y; sxv += x * d[i]; syv += y * d[i]; sv += d[i]
        }
        val a = sv / d.size; val bx = sxv / sxx; val by = syv / syy
        return zScore(FloatArray(d.size) { i -> d[i] - (a + bx * (i % COLS - cx) + by * (i / COLS - cy)) })
    }

    /**
     * Grid cells covered by the portrait (columns 0-3, rows 0-5 of an upright front). Their content
     * is personal (hair, hijab, clothing colour), not layout: a light shirt alone dropped a genuine
     * front from 0.66 to 0.39 correlation, because the template's strongest cells are the dark
     * clothing under a typical portrait.
     */
    public val PORTRAIT_MASK: BooleanArray = BooleanArray(COLS * ROWS) { i -> i % COLS <= 3 && i / COLS <= 5 }

    /**
     * Correlation that tolerates unusual portraits: the better of the full-grid correlation and the
     * correlation with the [mask]ed cells left out (both re-z-scored). [b] is the template frame.
     * Measured leave-one-out on 24 real fronts: weakest typical front 0.43 -> 0.59; backs stay <= 0.34
     * and background quads <= 0.36.
     */
    public fun robustCorrelation(a: FloatArray, b: FloatArray, mask: BooleanArray = PORTRAIT_MASK): Float {
        val full = correlation(a, b)
        val keep = a.indices.filter { !mask[it] }
        val ma = zScore(FloatArray(keep.size) { a[keep[it]] })
        val mb = zScore(FloatArray(keep.size) { b[keep[it]] })
        return maxOf(full, correlation(ma, mb))
    }

    public fun rotate180(d: FloatArray): FloatArray = d.reversedArray()

    /** Pearson correlation of two z-scored descriptors, in [-1, 1]. */
    public fun correlation(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s / a.size
    }

    public fun zScore(v: FloatArray): FloatArray {
        val mean = v.average().toFloat()
        var ss = 0f
        for (x in v) ss += (x - mean) * (x - mean)
        val sd = max(1e-3f, sqrt(ss / v.size))
        return FloatArray(v.size) { (v[it] - mean) / sd }
    }
}

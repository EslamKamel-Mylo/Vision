package com.mylo.vision.a4.processing

import com.mylo.vision.a4.model.DocumentOutputMode
import com.mylo.vision.a4.model.TextLineDirection
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.RgbImage
import com.mylo.vision.processing.ImageEnhancer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Enhancement stages. All are conservative: they change global tone and lighting, never remove
 * marks (no binarisation, no inpainting, no aggressive denoising), so signatures, stamps and
 * handwriting stay as captured.
 */
public data class EnhancementSettings(
    val enabled: Boolean = true,
    /** Gray-world on the paper pixels, channel gains clamped to [0.8, 1.25] (COLOR). */
    val whiteBalance: Boolean = true,
    /** Linear luminance stretch between the [contrastClipPercent] percentiles (gain ≤ 1.6). */
    val adaptiveContrast: Boolean = true,
    val contrastClipPercent: Float = 0.5f,
    /** Gamma towards a mid-tone median, only for clearly dark/bright pages. */
    val brightnessCorrection: Boolean = false,
    /** 3×3 Gaussian blended 50 % (off by default: can soften fine print). */
    val noiseReduction: Boolean = false,
    /** Unsharp mask. */
    val sharpen: Boolean = true,
    val sharpenAmount: Float = 0.3f,
    /**
     * DOCUMENT mode: divide by the estimated paper illumination (shadows and uneven light flattened).
     * Also applied to COLOR when [shadowReductionInColor] is on (scales all channels equally).
     */
    val shadowReduction: Boolean = true,
    val shadowReductionInColor: Boolean = false,
    /** DOCUMENT mode: paper that is already close to white is lifted to white; ink is untouched. */
    val backgroundCleanup: Boolean = true,
    /** Target paper luminance after shadow reduction. */
    val paperTarget: Int = 242,
)

/** Output modes and individual stages for rectified pages. Stateless. */
public object DocumentEnhancer {

    public fun enhance(img: RgbImage, mode: DocumentOutputMode, s: EnhancementSettings = EnhancementSettings()): RgbImage {
        if (!s.enabled) return if (mode == DocumentOutputMode.COLOR) img else grayscale(img)
        var out = img
        if (s.noiseReduction) out = ImageEnhancer.denoise(out).also { if (out !== img) out.wipe() }
        out = when (mode) {
            DocumentOutputMode.COLOR -> {
                var c = out
                if (s.shadowReduction && s.shadowReductionInColor) c = flattenIllumination(c, s.paperTarget, color = true)
                if (s.whiteBalance || s.adaptiveContrast) c = ImageEnhancer.colorAndContrast(c, s.whiteBalance, s.adaptiveContrast, s.contrastClipPercent)
                c
            }
            DocumentOutputMode.GRAYSCALE -> {
                var g = grayscale(out)
                if (s.adaptiveContrast) g = ImageEnhancer.stretchContrast(g, s.contrastClipPercent)
                g
            }
            DocumentOutputMode.DOCUMENT -> {
                var g = grayscale(out)
                if (s.shadowReduction) g = flattenIllumination(g, s.paperTarget, color = false)
                if (s.adaptiveContrast) g = ImageEnhancer.stretchContrast(g, s.contrastClipPercent)
                if (s.backgroundCleanup) g = cleanBackground(g)
                g
            }
        }
        if (s.brightnessCorrection) out = ImageEnhancer.correctBrightness(out)
        if (s.sharpen && s.sharpenAmount > 0f) out = ImageEnhancer.unsharp(out, s.sharpenAmount)
        return out
    }

    /** Luminance as a gray ARGB image (so the same encoders apply). */
    public fun grayscale(img: RgbImage): RgbImage {
        val out = IntArray(img.width * img.height)
        for (i in out.indices) { val l = RgbImage.luma(img.pixels[i]); out[i] = (0xFF shl 24) or (l shl 16) or (l shl 8) or l }
        return RgbImage(img.width, img.height, out)
    }

    /**
     * Shadow / uneven-light reduction: estimates the paper brightness per block (90th percentile, so
     * text does not count), smooths the block grid, interpolates it bilinearly and rescales each pixel
     * so the paper becomes [target]. Ink keeps its contrast relative to the local paper.
     */
    public fun flattenIllumination(img: RgbImage, target: Int, color: Boolean): RgbImage {
        val w = img.width; val h = img.height
        val bs = max(16, max(w, h) / 40)
        val gx = (w + bs - 1) / bs; val gy = (h + bs - 1) / bs
        val grid = FloatArray(gx * gy)
        val hist = IntArray(256)
        for (by in 0 until gy) for (bx in 0 until gx) {
            hist.fill(0); var n = 0
            for (y in by * bs until min(h, (by + 1) * bs)) for (x in bx * bs until min(w, (bx + 1) * bs)) { hist[RgbImage.luma(img.pixels[y * w + x])]++; n++ }
            var acc = 0; var p90 = 255
            val t = (n * 0.9f).toInt()
            for (v in 0 until 256) { acc += hist[v]; if (acc > t) { p90 = v; break } }
            grid[by * gx + bx] = p90.toFloat()
        }
        // Blocks that are mostly ink (a logo, a signature) under-estimate the paper: lift them to the
        // median of their neighbourhood, then smooth.
        val fixed = grid.copyOf()
        for (by in 0 until gy) for (bx in 0 until gx) {
            val nb = ArrayList<Float>(9)
            for (dy in -1..1) for (dx in -1..1) { val x = bx + dx; val y = by + dy; if (x in 0 until gx && y in 0 until gy) nb += grid[y * gx + x] }
            nb.sort()
            fixed[by * gx + bx] = max(grid[by * gx + bx], nb[nb.size / 2])
        }
        val smooth = FloatArray(fixed.size)
        for (by in 0 until gy) for (bx in 0 until gx) {
            var s = 0f; var c = 0
            for (dy in -1..1) for (dx in -1..1) { val x = bx + dx; val y = by + dy; if (x in 0 until gx && y in 0 until gy) { s += fixed[y * gx + x]; c++ } }
            smooth[by * gx + bx] = max(24f, s / c)
        }
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val fy = ((y + 0.5f) / bs - 0.5f).coerceIn(0f, (gy - 1).toFloat())
            val y0 = fy.toInt(); val y1 = min(gy - 1, y0 + 1); val ty = fy - y0
            for (x in 0 until w) {
                val fx = ((x + 0.5f) / bs - 0.5f).coerceIn(0f, (gx - 1).toFloat())
                val x0 = fx.toInt(); val x1 = min(gx - 1, x0 + 1); val tx = fx - x0
                val top = smooth[y0 * gx + x0] * (1 - tx) + smooth[y0 * gx + x1] * tx
                val bot = smooth[y1 * gx + x0] * (1 - tx) + smooth[y1 * gx + x1] * tx
                val gain = target / (top * (1 - ty) + bot * ty)
                val p = img.pixels[y * w + x]
                out[y * w + x] = if (color) {
                    val r = (((p shr 16) and 0xFF) * gain).roundToInt().coerceIn(0, 255)
                    val g = (((p shr 8) and 0xFF) * gain).roundToInt().coerceIn(0, 255)
                    val b = ((p and 0xFF) * gain).roundToInt().coerceIn(0, 255)
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                } else {
                    val l = (RgbImage.luma(p) * gain).roundToInt().coerceIn(0, 255)
                    (0xFF shl 24) or (l shl 16) or (l shl 8) or l
                }
            }
        }
        return RgbImage(w, h, out)
    }

    /**
     * Soft background cleanup: tones above 215 are lifted progressively so paper (≈ 235–250) becomes
     * white, while anything darker than 215 (all ink, pencil, stamps) is unchanged.
     */
    public fun cleanBackground(img: RgbImage): RgbImage {
        val lut = IntArray(256) { v -> if (v <= 215) v else (215 + (v - 215) * 40 / 25).coerceAtMost(255) }
        val out = IntArray(img.pixels.size)
        for (i in out.indices) {
            val p = img.pixels[i]
            out[i] = (0xFF shl 24) or (lut[(p shr 16) and 0xFF] shl 16) or (lut[(p shr 8) and 0xFF] shl 8) or lut[p and 0xFF]
        }
        return RgbImage(img.width, img.height, out)
    }

    /** Rotates by 0/90/180/270 degrees clockwise. */
    public fun rotate(img: RgbImage, degrees: Int): RgbImage {
        val d = ((degrees % 360) + 360) % 360
        require(d % 90 == 0) { "Rotation must be a multiple of 90" }
        val w = img.width; val h = img.height; val src = img.pixels
        return when (d) {
            0 -> RgbImage(w, h, src.copyOf())
            180 -> ImageOps.rotate180(img)
            90 -> RgbImage(h, w, IntArray(w * h).also { o -> for (y in 0 until h) for (x in 0 until w) o[x * h + (h - 1 - y)] = src[y * w + x] })
            else -> RgbImage(h, w, IntArray(w * h).also { o -> for (y in 0 until h) for (x in 0 until w) o[(w - 1 - x) * h + y] = src[y * w + x] })
        }
    }

    /** Downscaled copy whose long side is at most [longSide] (area averaging). */
    public fun fit(img: RgbImage, longSide: Int): RgbImage {
        val l = max(img.width, img.height)
        if (l <= longSide) return img
        val s = longSide.toFloat() / l
        return ImageOps.resize(img, max(1, (img.width * s).roundToInt()), max(1, (img.height * s).roundToInt()))
    }

    /**
     * Direction of the text lines, from ink projection profiles of a ≤ 600 px copy: horizontal text
     * makes the row profile alternate strongly (lines vs. gaps) while the column profile stays flat.
     * Returns UNKNOWN for pages with little ink or ambiguous structure. Language independent.
     */
    public fun textLineDirection(img: RgbImage): TextLineDirection {
        val small = fit(img, 600)
        val g = small.toGray()
        if (small !== img) small.wipe()
        val dir = textLineDirection(g)
        g.data.fill(0)
        return dir
    }

    public fun textLineDirection(g: GrayImage): TextLineDirection {
        val w = g.width; val h = g.height
        val hist = IntArray(256)
        for (i in 0 until w * h) hist[g.data[i].toInt() and 0xFF]++
        var acc = 0; var paper = 255
        for (v in 0 until 256) { acc += hist[v]; if (acc > w * h * 0.85f) { paper = v; break } }
        val inkThreshold = paper - 60
        if (inkThreshold < 20) return TextLineDirection.UNKNOWN
        val mx = (w * 0.06f).toInt(); val my = (h * 0.06f).toInt()
        val rows = FloatArray(h); val cols = FloatArray(w)
        var ink = 0
        for (y in my until h - my) for (x in mx until w - mx) {
            if ((g.data[y * w + x].toInt() and 0xFF) < inkThreshold) { rows[y]++; cols[x]++; ink++ }
        }
        val area = (w - 2 * mx) * (h - 2 * my)
        if (ink < area * 0.004f) return TextLineDirection.UNKNOWN
        val r = profileStructure(rows, my, h - my)
        val c = profileStructure(cols, mx, w - mx)
        return when {
            // Synthetic text: rows 0.31 vs columns 0.016. Require a clear 2x dominance and real structure.
            r > c * 2f && r > 0.1f -> TextLineDirection.HORIZONTAL
            c > r * 2f && c > 0.1f -> TextLineDirection.VERTICAL
            else -> TextLineDirection.UNKNOWN
        }
    }

    /** Mean absolute difference between neighbouring profile bins, relative to the mean (line/gap alternation). */
    private fun profileStructure(p: FloatArray, from: Int, to: Int): Float {
        if (to - from < 8) return 0f
        // 3-bin smoothing removes glyph-level noise.
        var mean = 0f
        for (i in from until to) mean += p[i]
        mean /= (to - from)
        if (mean <= 0f) return 0f
        var diff = 0f; var n = 0
        var prev = (p[from] + p[from + 1] + p[from + 2]) / 3f
        for (i in from + 2 until to - 1) {
            val cur = (p[i - 1] + p[i] + p[i + 1]) / 3f
            diff += kotlin.math.abs(cur - prev); n++
            prev = cur
        }
        return diff / n / mean
    }
}

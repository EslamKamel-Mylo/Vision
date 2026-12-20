package com.mylo.vision.processing

import com.mylo.vision.api.EnhancementConfig
import com.mylo.vision.image.RgbImage
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Conservative, individually testable enhancement steps for the rectified card. Defaults avoid
 * destroying fine security print and text: gains are clamped and sharpening is mild.
 */
public object ImageEnhancer {

    public fun enhance(img: RgbImage, cfg: EnhancementConfig): RgbImage {
        if (!cfg.enabled) return img
        var out = img
        if (cfg.denoise) out = denoise(out)
        if (cfg.whiteBalance || cfg.contrast) out = colorAndContrast(out, cfg.whiteBalance, cfg.contrast, cfg.contrastClipPercent)
        if (cfg.brightness) out = correctBrightness(out)
        if (cfg.sharpen) out = unsharp(out, cfg.sharpenAmount)
        return out
    }

    /**
     * White balance and contrast stretch fused into one pass through three 256-entry lookup tables
     * (one histogram pass, one mapping pass, no per-pixel allocation). Same maths as
     * [whiteBalance] followed by [stretchContrast].
     */
    public fun colorAndContrast(img: RgbImage, balance: Boolean, contrast: Boolean, clipPercent: Float): RgbImage {
        val n = img.width * img.height
        val px = img.pixels
        val hist = IntArray(256)
        for (i in 0 until n) hist[RgbImage.luma(px[i])]++
        var gr = 1f; var gg = 1f; var gb = 1f
        if (balance) {
            val lo = percentile(hist, n, 0.5f); val hi = percentile(hist, n, 0.98f)
            var r = 0L; var g = 0L; var b = 0L; var c = 0
            for (i in 0 until n) {
                val p = px[i]; val l = RgbImage.luma(p)
                if (l !in lo..hi) continue
                r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF; c++
            }
            if (c > 0 && r > 0 && g > 0 && b > 0) {
                val avg = (r + g + b) / (3.0 * c)
                gr = (avg / (r.toDouble() / c)).coerceIn(0.92, 1.08).toFloat()  // same for gg, gb
                gg = (avg / (g.toDouble() / c)).coerceIn(0.92, 1.08).toFloat()
                gb = (avg / (b.toDouble() / c)).coerceIn(0.92, 1.08).toFloat()
            }
        }
        var gain = 1f; var offset = 0f
        if (contrast) {
            // Luma histogram after white balance (approximation: balance barely moves luma percentiles).
            val lo = percentile(hist, n, clipPercent / 100f); val hi = percentile(hist, n, 1f - clipPercent / 100f)
            if (hi - lo >= 10) { gain = min(1.6f, 255f / (hi - lo)); offset = lo.toFloat() }
        }
        val lr = IntArray(256) { ((it * gr - offset) * gain + 0.5f).toInt().coerceIn(0, 255) }
        val lg = IntArray(256) { ((it * gg - offset) * gain).toInt().coerceIn(0, 255) }
        val lb = IntArray(256) { ((it * gb - offset) * gain).toInt().coerceIn(0, 255) }
        val out = IntArray(n)
        for (i in 0 until n) {
            val p = px[i]
            out[i] = (0xFF shl 24) or (lr[(p shr 16) and 0xFF] shl 16) or (lg[(p shr 8) and 0xFF] shl 8) or lb[p and 0xFF]
        }
        return RgbImage(img.width, img.height, out)
    }

    /** Gray-world on the bright half of the image (the card background), gains clamped to [0.8, 1.25]. */
    public fun whiteBalance(img: RgbImage): RgbImage {
        val n = img.width * img.height
        val hist = IntArray(256)
        for (i in 0 until n) hist[RgbImage.luma(img.pixels[i])]++
        val lo = percentile(hist, n, 0.5f); val hi = percentile(hist, n, 0.98f)
        var r = 0.0; var g = 0.0; var b = 0.0; var c = 0
        for (i in 0 until n) {
            val p = img.pixels[i]
            val l = RgbImage.luma(p)
            if (l !in lo..hi) continue
            r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF; c++
        }
        if (c == 0) return img
        val avg = (r + g + b) / (3.0 * c)
        val gr = (avg / (r / c)).coerceIn(0.8, 1.25).toFloat()
        val gg = (avg / (g / c)).coerceIn(0.8, 1.25).toFloat()
        val gb = (avg / (b / c)).coerceIn(0.8, 1.25).toFloat()
        return map(img) { rr, ggg, bb -> Triple(rr * gr, ggg * gg, bb * gb) }
    }

    /** Linear luminance stretch between the [clipPercent] percentiles, applied to all channels (hue preserved). */
    public fun stretchContrast(img: RgbImage, clipPercent: Float): RgbImage {
        val n = img.width * img.height
        val hist = IntArray(256)
        for (i in 0 until n) hist[RgbImage.luma(img.pixels[i])]++
        val lo = percentile(hist, n, clipPercent / 100f)
        val hi = percentile(hist, n, 1f - clipPercent / 100f)
        if (hi - lo < 10) return img
        val gain = min(1.6f, 255f / (hi - lo))
        val offset = lo.toFloat()
        return map(img) { r, g, b -> Triple((r - offset) * gain, (g - offset) * gain, (b - offset) * gain) }
    }

    /** Gamma correction pulling the median luminance towards 150 (only for clearly dark/bright images). */
    public fun correctBrightness(img: RgbImage): RgbImage {
        val n = img.width * img.height
        val hist = IntArray(256)
        for (i in 0 until n) hist[RgbImage.luma(img.pixels[i])]++
        val median = percentile(hist, n, 0.5f).coerceIn(10, 245)
        if (median in 110..190) return img
        val gamma = (kotlin.math.ln(150.0 / 255) / kotlin.math.ln(median / 255.0)).coerceIn(0.6, 1.6)
        val lut = FloatArray(256) { (255.0 * (it / 255.0).pow(gamma)).toFloat() }
        return map(img) { r, g, b -> Triple(lut[r.toInt()], lut[g.toInt()], lut[b.toInt()]) }
    }

    /** 3x3 Gaussian blended 50% with the original: removes sensor noise, keeps text edges. */
    public fun denoise(img: RgbImage): RgbImage {
        val blurred = gaussian3(img)
        val out = IntArray(img.pixels.size)
        for (i in out.indices) out[i] = blend(img.pixels[i], blurred[i], 0.5f)
        return RgbImage(img.width, img.height, out)
    }

    /** Unsharp mask: out = in + amount * (in - blur). */
    public fun unsharp(img: RgbImage, amount: Float): RgbImage {
        val blurred = gaussian3(img)
        val out = IntArray(img.pixels.size)
        for (i in out.indices) {
            val p = img.pixels[i]; val q = blurred[i]
            fun ch(s: Int): Int {
                val a = (p shr s) and 0xFF; val b = (q shr s) and 0xFF
                return (a + amount * (a - b)).toInt().coerceIn(0, 255)
            }
            out[i] = (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
        return RgbImage(img.width, img.height, out)
    }

    private fun gaussian3(img: RgbImage): IntArray {
        val w = img.width; val h = img.height; val src = img.pixels
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var r = 0; var g = 0; var b = 0
            for (dy in -1..1) for (dx in -1..1) {
                val k = (if (dx == 0) 2 else 1) * (if (dy == 0) 2 else 1)
                val p = src[min(h - 1, max(0, y + dy)) * w + min(w - 1, max(0, x + dx))]
                r += k * ((p shr 16) and 0xFF); g += k * ((p shr 8) and 0xFF); b += k * (p and 0xFF)
            }
            out[y * w + x] = (0xFF shl 24) or ((r shr 4) shl 16) or ((g shr 4) shl 8) or (b shr 4)
        }
        return out
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = (((a shr s) and 0xFF) * (1 - t) + ((b shr s) and 0xFF) * t).toInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Applies a per-channel mapping through lookup tables (no per-pixel allocation). */
    private inline fun map(img: RgbImage, f: (Float, Float, Float) -> Triple<Float, Float, Float>): RgbImage {
        val lr = IntArray(256); val lg = IntArray(256); val lb = IntArray(256)
        for (v in 0 until 256) {
            val vf = v.toFloat()
            val (r, g, b) = f(vf, vf, vf) // channels are independent in every mapping used here
            lr[v] = r.toInt().coerceIn(0, 255); lg[v] = g.toInt().coerceIn(0, 255); lb[v] = b.toInt().coerceIn(0, 255)
        }
        val out = IntArray(img.pixels.size)
        for (i in out.indices) {
            val p = img.pixels[i]
            out[i] = (0xFF shl 24) or (lr[(p shr 16) and 0xFF] shl 16) or (lg[(p shr 8) and 0xFF] shl 8) or lb[p and 0xFF]
        }
        return RgbImage(img.width, img.height, out)
    }

    private fun percentile(hist: IntArray, n: Int, p: Float): Int {
        val target = (n * p).toInt(); var acc = 0
        for (v in 0 until 256) { acc += hist[v]; if (acc > target) return v }
        return 255
    }
}

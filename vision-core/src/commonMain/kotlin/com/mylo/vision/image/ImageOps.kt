package com.mylo.vision.image

import kotlin.math.ceil
import kotlin.math.max

public object ImageOps {

    /** Integer downscale factor so that the longest upright side is `<= maxSide`. */
    public fun downscaleFactor(source: LumaSource, maxSide: Int): Int {
        val longest = max(source.uprightWidth, source.uprightHeight)
        return max(1, ceil(longest.toDouble() / maxSide).toInt())
    }

    /**
     * Box-filter downscale by an integer [factor] into an upright [GrayImage]. Works directly on raw
     * camera buffers (rotation is applied during sampling, no intermediate rotated copy).
     */
    public fun downscale(source: LumaSource, factor: Int, reuse: GrayImage? = null): GrayImage {
        val ow = max(1, source.uprightWidth / factor)
        val oh = max(1, source.uprightHeight / factor)
        val out = if (reuse != null && reuse.width == ow && reuse.height == oh) reuse else GrayImage(ow, oh)
        val dst = out.data
        when (source) {
            is LumaFrame -> downscaleFrame(source, factor, ow, oh, dst)
            is GrayImage -> downscaleGray(source.data, source.width, source.width, factor, ow, oh, dst)
            is RgbImage -> {
                val area = factor * factor
                for (oy in 0 until oh) for (ox in 0 until ow) {
                    var s = 0
                    for (dy in 0 until factor) {
                        val row = (oy * factor + dy) * source.width
                        for (dx in 0 until factor) s += RgbImage.luma(source.pixels[row + ox * factor + dx])
                    }
                    dst[oy * ow + ox] = (s / area).toByte()
                }
            }
            else -> for (oy in 0 until oh) for (ox in 0 until ow) {
                val c = factor / 2f
                dst[oy * ow + ox] = source.sampleLuma(ox * factor + c, oy * factor + c).toInt().toByte()
            }
        }
        return out
    }

    private fun downscaleGray(src: ByteArray, w: Int, stride: Int, f: Int, ow: Int, oh: Int, dst: ByteArray) {
        val area = f * f
        for (oy in 0 until oh) for (ox in 0 until ow) {
            var s = 0
            for (dy in 0 until f) {
                val row = (oy * f + dy) * stride + ox * f
                for (dx in 0 until f) s += src[row + dx].toInt() and 0xFF
            }
            dst[oy * ow + ox] = (s / area).toByte()
        }
    }

    private var rowSums = IntArray(0)
    private var rawSmall = ByteArray(0)

    /**
     * Two passes, both cache friendly and integer only: (1) box-average the raw buffer in its own
     * orientation, streaming rows sequentially; (2) rotate/mirror the small result into [dst].
     * Not thread-safe (shared scratch buffers); frames are analysed on one thread.
     */
    private fun downscaleFrame(frame: LumaFrame, f: Int, ow: Int, oh: Int, dst: ByteArray) {
        val rotated = frame.rotationDegrees % 180 != 0
        val sw = if (rotated) oh else ow   // small image size in raw orientation
        val sh = if (rotated) ow else oh
        if (rowSums.size < sw) rowSums = IntArray(sw)
        if (rawSmall.size < sw * sh) rawSmall = ByteArray(sw * sh)
        val sums = rowSums; val small = rawSmall
        val data = frame.data; val stride = frame.rowStride
        val area = f * f
        for (by in 0 until sh) {
            sums.fill(0, 0, sw)
            for (dy in 0 until f) {
                var idx = (by * f + dy) * stride
                for (bx in 0 until sw) {
                    var s = 0
                    for (dx in 0 until f) s += data[idx++].toInt() and 0xFF
                    sums[bx] += s
                }
            }
            val row = by * sw
            for (bx in 0 until sw) small[row + bx] = (sums[bx] / area).toByte()
        }
        // Map each upright output pixel to the small raw image (same affine as LumaFrame, scaled).
        val mirror = frame.mirrored
        when (frame.rotationDegrees) {
            0 -> for (oy in 0 until oh) { val o = oy * ow; val r = oy * sw
                for (ox in 0 until ow) dst[o + ox] = small[r + if (mirror) ow - 1 - ox else ox] }
            90 -> for (oy in 0 until oh) { val o = oy * ow
                for (ox in 0 until ow) { val u = if (mirror) ow - 1 - ox else ox; dst[o + ox] = small[(sh - 1 - u) * sw + oy] } }
            180 -> for (oy in 0 until oh) { val o = oy * ow; val r = (sh - 1 - oy) * sw
                for (ox in 0 until ow) { val u = if (mirror) ow - 1 - ox else ox; dst[o + ox] = small[r + sw - 1 - u] } }
            else -> for (oy in 0 until oh) { val o = oy * ow
                for (ox in 0 until ow) { val u = if (mirror) ow - 1 - ox else ox; dst[o + ox] = small[u * sw + sw - 1 - oy] } }
        }
    }

    /** Bilinear resize of an RGB image (used to bound memory of large captures). */
    public fun resize(src: RgbImage, newW: Int, newH: Int): RgbImage {
        val out = IntArray(newW * newH)
        val sx = src.width.toFloat() / newW
        val sy = src.height.toFloat() / newH
        if (sx >= 2f || sy >= 2f) {
            // Area averaging for strong downscale (avoids aliasing).
            for (y in 0 until newH) {
                val y0 = (y * sy).toInt(); val y1 = max(y0 + 1, ((y + 1) * sy).toInt()).coerceAtMost(src.height)
                for (x in 0 until newW) {
                    val x0 = (x * sx).toInt(); val x1 = max(x0 + 1, ((x + 1) * sx).toInt()).coerceAtMost(src.width)
                    var r = 0; var g = 0; var b = 0; var n = 0
                    for (yy in y0 until y1) {
                        val row = yy * src.width
                        for (xx in x0 until x1) {
                            val p = src.pixels[row + xx]
                            r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF; n++
                        }
                    }
                    out[y * newW + x] = (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
                }
            }
        } else {
            for (y in 0 until newH) for (x in 0 until newW) {
                out[y * newW + x] = sampleRgb(src, (x + 0.5f) * sx - 0.5f, (y + 0.5f) * sy - 0.5f)
            }
        }
        return RgbImage(newW, newH, out)
    }

    /** Bilinear ARGB sample. */
    public fun sampleRgb(src: RgbImage, x: Float, y: Float): Int {
        val w = src.width; val h = src.height
        val xc = x.coerceIn(0f, (w - 1).toFloat())
        val yc = y.coerceIn(0f, (h - 1).toFloat())
        val x0 = xc.toInt(); val y0 = yc.toInt()
        val x1 = if (x0 + 1 < w) x0 + 1 else x0
        val y1 = if (y0 + 1 < h) y0 + 1 else y0
        val fx = xc - x0; val fy = yc - y0
        val p = src.pixels
        val a = p[y0 * w + x0]; val b = p[y0 * w + x1]; val c = p[y1 * w + x0]; val d = p[y1 * w + x1]
        fun ch(shift: Int): Int {
            val va = (a shr shift) and 0xFF; val vb = (b shr shift) and 0xFF
            val vc = (c shr shift) and 0xFF; val vd = (d shr shift) and 0xFF
            val top = va + (vb - va) * fx
            val bot = vc + (vd - vc) * fx
            return (top + (bot - top) * fy + 0.5f).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    public fun rotate180(src: RgbImage): RgbImage {
        val n = src.width * src.height
        val out = IntArray(n)
        for (i in 0 until n) out[i] = src.pixels[n - 1 - i]
        return RgbImage(src.width, src.height, out)
    }

    public fun rotate180(src: GrayImage): GrayImage {
        val n = src.width * src.height
        val out = ByteArray(n)
        for (i in 0 until n) out[i] = src.data[n - 1 - i]
        return GrayImage(src.width, src.height, out)
    }
}

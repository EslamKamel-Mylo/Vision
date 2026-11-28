package com.mylo.vision.cv

import com.mylo.vision.image.GrayImage
import kotlin.math.abs
import kotlin.math.max

/**
 * Output of the edge stage, all in analysis-image pixel space.
 * @property edges 1 for edge pixels, 0 otherwise.
 * @property gx/gy Sobel gradients of the blurred image.
 */
public class EdgeMap(
    public val width: Int,
    public val height: Int,
    public val edges: ByteArray,
    public val gx: ShortArray,
    public val gy: ShortArray,
    public val blurred: GrayImage,
) {
    public fun isEdge(x: Int, y: Int): Boolean = x in 0 until width && y in 0 until height && edges[y * width + x].toInt() != 0
}

public data class EdgeParams(
    /** Gaussian blur kernel size (odd; 3 or 5). */
    val blurKernel: Int = 5,
    /** High Canny threshold = max(minHighThreshold, magnitude percentile). L1 Sobel magnitude units. */
    val highPercentile: Float = 0.90f,
    val minHighThreshold: Int = 60,
    val lowRatio: Float = 0.4f,
)

/** Blur + Sobel + Canny. Platform backends (OpenCV) can replace the portable implementation. */
public interface EdgeDetector {
    public fun detect(gray: GrayImage, params: EdgeParams): EdgeMap
}

/**
 * Portable Canny implementation (L1 gradient, 4-sector NMS, hysteresis). Keeps its work buffers
 * between calls, **including the arrays of the returned [EdgeMap]**, which is only valid until the
 * next [detect] call. Not thread-safe: use one instance per analysis thread.
 */
public class KotlinEdgeDetector : EdgeDetector {
    private var cap = 0
    private var tmp = IntArray(0)
    private var mag = IntArray(0)
    private var stack = IntArray(0)
    private var gxBuf = ShortArray(0)
    private var gyBuf = ShortArray(0)
    private var edgeBuf = ByteArray(0)
    private var blurBuf = ByteArray(0)

    private fun ensure(n: Int) {
        if (n > cap) {
            cap = n
            tmp = IntArray(n); mag = IntArray(n); stack = IntArray(n)
            gxBuf = ShortArray(n); gyBuf = ShortArray(n); edgeBuf = ByteArray(n); blurBuf = ByteArray(n)
        }
    }

    override fun detect(gray: GrayImage, params: EdgeParams): EdgeMap {
        val w = gray.width; val h = gray.height; val n = w * h
        ensure(n)
        val blurred = gaussian(gray, params.blurKernel)
        val b = blurred.data
        val gx = gxBuf; val gy = gyBuf
        gx.fill(0, 0, n); gy.fill(0, 0, n)
        val hist = IntArray(2048)
        val m = mag
        for (i in 0 until n) m[i] = 0
        for (y in 1 until h - 1) {
            val r0 = (y - 1) * w; val r1 = y * w; val r2 = (y + 1) * w
            for (x in 1 until w - 1) {
                val p00 = b[r0 + x - 1].toInt() and 0xFF; val p01 = b[r0 + x].toInt() and 0xFF; val p02 = b[r0 + x + 1].toInt() and 0xFF
                val p10 = b[r1 + x - 1].toInt() and 0xFF; val p12 = b[r1 + x + 1].toInt() and 0xFF
                val p20 = b[r2 + x - 1].toInt() and 0xFF; val p21 = b[r2 + x].toInt() and 0xFF; val p22 = b[r2 + x + 1].toInt() and 0xFF
                val sx = (p02 + 2 * p12 + p22) - (p00 + 2 * p10 + p20)
                val sy = (p20 + 2 * p21 + p22) - (p00 + 2 * p01 + p02)
                gx[r1 + x] = sx.toShort(); gy[r1 + x] = sy.toShort()
                val mm = abs(sx) + abs(sy)
                m[r1 + x] = mm
                hist[if (mm > 2047) 2047 else mm]++
            }
        }
        // Auto threshold from the magnitude distribution (ignoring flat pixels).
        val nonZero = (n - hist[0]).coerceAtLeast(1)
        val target = (nonZero * params.highPercentile).toInt()
        var acc = 0; var pct = 2047
        for (v in 1 until 2048) { acc += hist[v]; if (acc >= target) { pct = v; break } }
        val high = max(params.minHighThreshold, pct)
        val low = (high * params.lowRatio).toInt()

        // Non-maximum suppression -> tmp: 0 none, 1 weak, 2 strong.
        val t = tmp
        val tan22 = 13573 // tan(22.5°) * 2^15
        for (i in 0 until n) t[i] = 0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val mm = m[i]
            if (mm < low) continue
            val ax = abs(gx[i].toInt()); val ay = abs(gy[i].toInt())
            val keep = if (ay * 32768 <= ax * tan22) {
                mm > m[i - 1] && mm >= m[i + 1]
            } else if (ax * 32768 <= ay * tan22) {
                mm > m[i - w] && mm >= m[i + w]
            } else if ((gx[i] > 0) == (gy[i] > 0)) {
                mm > m[i - w - 1] && mm >= m[i + w + 1]
            } else {
                mm > m[i - w + 1] && mm >= m[i + w - 1]
            }
            if (keep) t[i] = if (mm >= high) 2 else 1
        }
        // Hysteresis.
        val edges = edgeBuf
        edges.fill(0, 0, n)
        val st = stack
        var sp = 0
        for (i in 0 until n) if (t[i] == 2 && edges[i].toInt() == 0) {
            edges[i] = 1; st[sp++] = i
            while (sp > 0) {
                val c = st[--sp]
                val cy = c / w; val cx = c - cy * w
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = cx + dx; val ny = cy + dy
                    if (nx <= 0 || ny <= 0 || nx >= w - 1 || ny >= h - 1) continue
                    val j = ny * w + nx
                    if (t[j] != 0 && edges[j].toInt() == 0) { edges[j] = 1; st[sp++] = j }
                }
            }
        }
        return EdgeMap(w, h, edges, gx, gy, blurred)
    }

    private fun gaussian(src: GrayImage, k: Int): GrayImage {
        val w = src.width; val h = src.height
        val kernel = if (k >= 5) intArrayOf(1, 4, 6, 4, 1) else intArrayOf(1, 2, 1)
        val r = kernel.size / 2
        val sum = kernel.sum()
        val s = src.data
        val tmpRow = tmp
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var a = 0
                for (j in -r..r) {
                    val xx = (x + j).coerceIn(0, w - 1)
                    a += (s[row + xx].toInt() and 0xFF) * kernel[j + r]
                }
                tmpRow[row + x] = a
            }
        }
        val out = blurBuf
        val norm = sum * sum
        for (y in 0 until h) for (x in 0 until w) {
            var a = 0
            for (j in -r..r) {
                val yy = (y + j).coerceIn(0, h - 1)
                a += tmpRow[yy * w + x] * kernel[j + r]
            }
            out[y * w + x] = ((a + norm / 2) / norm).toByte()
        }
        return GrayImage(w, h, out)
    }
}

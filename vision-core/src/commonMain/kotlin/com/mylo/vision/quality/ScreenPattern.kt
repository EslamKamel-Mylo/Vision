package com.mylo.vision.quality

import com.mylo.vision.image.GrayImage
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Recapture ("photo of a screen") cue. A camera pointed at a laptop / phone / tablet screen samples the
 * screen's regular pixel grid; the result is a strictly periodic pattern (the grid itself, or the moiré
 * it aliases into) present **everywhere** on the card at **one** frequency. A printed card's text,
 * photo and guilloché give each row its own, different peaks.
 *
 * Measure: Hann-windowed spectra of [LINES] rows and [LINES] columns of the rectified card. In each
 * line, a frequency is a "hit" when its peak stands [LINE_PEAK_RATIO]× above the median of its
 * neighbourhood (periods 2.2–23 px). The score is the largest fraction of lines sharing a hit at the
 * same frequency (±1 bin), rows and columns separately: 0–1, low for print, near 1 for a screen.
 * A heuristic: calibrate the threshold on your own captures.
 */
internal object ScreenPattern {
    private const val N = 256
    private const val LINES = 48
    private const val K_MIN = 11          // period ≤ 23 px: below text-line / layout spacing
    private const val K_MAX = 116         // period ≥ 2.2 px: above sensor / demosaic noise at Nyquist
    private const val NEIGHBOURHOOD = 9
    private const val LINE_PEAK_RATIO = 12f
    /** Bins per harmonic order a peak may deviate from n × fundamental and still count as a harmonic. */
    private const val HARMONIC_TOLERANCE = 0.15f
    private const val MAX_HARMONIC = 8

    private val window = FloatArray(N) { (0.5 - 0.5 * cos(2 * PI * it / (N - 1))).toFloat() }
    private val cosTable = FloatArray(N / 2) { cos(2 * PI * it / N).toFloat() }
    private val sinTable = FloatArray(N / 2) { -sin(2 * PI * it / N).toFloat() }

    fun score(card: GrayImage, margin: Float = 0.08f): Float {
        val w = card.width; val h = card.height
        val x0 = (w * margin).toInt(); val x1 = (w * (1 - margin)).toInt()
        val y0 = (h * margin).toInt(); val y1 = (h * (1 - margin)).toInt()
        val re = FloatArray(N); val im = FloatArray(N); val power = FloatArray(N / 2)
        val tmp = FloatArray(2 * NEIGHBOURHOOD + 2)
        var best = 0f
        if (x1 - x0 >= N) {
            val hits = IntArray(N / 2)
            val sx = x0 + (x1 - x0 - N) / 2
            for (i in 0 until LINES) {
                val y = y0 + (y1 - y0 - 1) * i / (LINES - 1)
                for (k in 0 until N) re[k] = (card.data[y * w + sx + k].toInt() and 0xFF).toFloat()
                lineHits(re, im, power, tmp, hits)
            }
            best = max(best, coverage(hits))
        }
        if (y1 - y0 >= N) {
            val hits = IntArray(N / 2)
            val sy = y0 + (y1 - y0 - N) / 2
            for (i in 0 until LINES) {
                val x = x0 + (x1 - x0 - 1) * i / (LINES - 1)
                for (k in 0 until N) re[k] = (card.data[(sy + k) * w + x].toInt() and 0xFF).toFloat()
                lineHits(re, im, power, tmp, hits)
            }
            best = max(best, coverage(hits))
        }
        return best
    }

    /** Marks this line's strong narrow peaks in [hits] (a peak also marks its two neighbour bins). */
    private fun lineHits(re: FloatArray, im: FloatArray, p: FloatArray, tmp: FloatArray, hits: IntArray) {
        var mean = 0f
        for (v in re) mean += v
        mean /= N
        for (k in 0 until N) { re[k] = (re[k] - mean) * window[k]; im[k] = 0f }
        fft(re, im)
        for (k in 0 until N / 2) p[k] = re[k] * re[k] + im[k] * im[k]
        // Regular layout (text-line spacing, table rules) has a strong fundamental below the band and
        // harmonics inside it; those are print, not a screen grid.
        var k0 = 0
        for (k in 3 until K_MIN) if (p[k] >= p[k - 1] && p[k] >= p[k + 1] && (k0 == 0 || p[k] > p[k0])) k0 = k
        // Only a clear fundamental counts: well above the low band's typical level.
        if (k0 != 0) {
            for (j in 2..K_MIN + 4) tmp[j - 2] = p[j]
            tmp.sort(0, K_MIN + 3)
            if (p[k0] < LINE_PEAK_RATIO * max(tmp[(K_MIN + 3) / 2], 1e-3f)) k0 = 0
        }
        val fundamental = if (k0 == 0) 0f else {
            val a = p[k0 - 1]; val b = p[k0]; val c = p[k0 + 1]
            val den = a - 2 * b + c
            k0 + if (den != 0f) (0.5f * (a - c) / den).coerceIn(-0.5f, 0.5f) else 0f
        }
        var lastMarked = -2
        for (k in K_MIN..K_MAX) {
            if (p[k] < p[k - 1] || p[k] < p[k + 1]) continue
            var n = 0
            for (j in k - NEIGHBOURHOOD - 1..k + NEIGHBOURHOOD + 1) {
                if (j in k - 1..k + 1 || j < 1 || j >= p.size) continue
                tmp[n++] = p[j]
            }
            tmp.sort(0, n)
            val median = max(tmp[n / 2], 1e-3f)
            // A tone between two bins splits its energy: count the stronger neighbour too.
            if ((p[k] + max(p[k - 1], p[k + 1])) / median < LINE_PEAK_RATIO) continue
            if (fundamental > 0f) {
                val ratio = k / fundamental
                val harmonic = ratio.roundToInt()
                if (harmonic in 2..MAX_HARMONIC && abs(k - harmonic * fundamental) <= 0.6f + HARMONIC_TOLERANCE * harmonic) continue
            }
            for (j in max(k - 1, lastMarked + 1)..k + 1) hits[j]++
            lastMarked = k + 1
        }
    }

    private fun coverage(hits: IntArray): Float {
        var best = 0
        for (k in K_MIN..K_MAX) best = max(best, hits[k])
        return min(1f, best.toFloat() / LINES)
    }

    /** In-place iterative radix-2 FFT, N = 256. */
    private fun fft(re: FloatArray, im: FloatArray) {
        var j = 0
        for (i in 1 until N) {
            var bit = N shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= N) {
            val half = len / 2; val step = N / len
            var i = 0
            while (i < N) {
                for (k in 0 until half) {
                    val c = cosTable[k * step]; val s = sinTable[k * step]
                    val a = i + k; val b = a + half
                    val xr = re[b] * c - im[b] * s
                    val xi = re[b] * s + im[b] * c
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                }
                i += len
            }
            len = len shl 1
        }
    }
}

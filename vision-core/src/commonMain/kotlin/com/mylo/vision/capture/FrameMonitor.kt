package com.mylo.vision.capture

import com.mylo.vision.image.GrayImage
import kotlin.math.abs

/** Whole-frame conditions of a live frame, measured whether or not a card was found. */
public data class FrameConditions(
    /** Mean luminance of the frame (0–255). */
    val meanLuma: Float,
    /** Smoothed global motion: mean |Δluma| between consecutive coarse thumbnails, per 33 ms. */
    val motion: Float,
    val isDark: Boolean,
    val isShaking: Boolean,
) {
    public companion object {
        public val UNKNOWN: FrameConditions = FrameConditions(128f, 0f, isDark = false, isShaking = false)
    }
}

/**
 * Cheap per-frame scene monitor on the downscaled analysis image: a 40×30 block-mean thumbnail gives
 * the mean luminance and, against the previous thumbnail, how much the whole picture moved. The
 * exposure difference between frames is removed, so auto-exposure ramps do not count as shake.
 */
public class FrameMonitor(private val darkLuma: Float, private val shakeThreshold: Float) {
    private val cur = FloatArray(GX * GY)
    private val prev = FloatArray(GX * GY)
    private var hasPrev = false
    private var prevMean = 0f
    private var prevAtMs = 0L
    private var smoothed = 0f

    public fun reset() {
        hasPrev = false
        smoothed = 0f
    }

    public fun update(gray: GrayImage, nowMs: Long): FrameConditions {
        val w = gray.width; val h = gray.height
        if (w < GX || h < GY) return FrameConditions.UNKNOWN
        var total = 0f
        for (j in 0 until GY) {
            val ya = h * j / GY; val yb = h * (j + 1) / GY
            for (i in 0 until GX) {
                val xa = w * i / GX; val xb = w * (i + 1) / GX
                // Sample every other pixel in both directions: plenty for a 40×30 average.
                var s = 0; var n = 0
                var y = ya
                while (y < yb) {
                    val r = y * w
                    var x = xa
                    while (x < xb) { s += gray.data[r + x].toInt() and 0xFF; n++; x += 2 }
                    y += 2
                }
                val m = if (n == 0) 0f else s.toFloat() / n
                cur[j * GX + i] = m
                total += m
            }
        }
        val mean = total / (GX * GY)
        if (hasPrev) {
            val shift = mean - prevMean
            var diff = 0f
            for (k in cur.indices) diff += abs(cur[k] - prev[k] - shift)
            diff /= cur.size
            // Normalise to a 33 ms frame gap so paced (slower) analysis reads the same hand motion.
            val dt = (nowMs - prevAtMs).coerceIn(15L, 250L)
            val perFrame = diff * 33f / dt
            smoothed = if (smoothed == 0f) perFrame else smoothed * 0.5f + perFrame * 0.5f
        }
        cur.copyInto(prev)
        prevMean = mean; prevAtMs = nowMs; hasPrev = true
        val dark = darkLuma > 0f && mean < darkLuma
        // Dark frames are noisy and nearly textureless: motion is not measurable there.
        val shaking = !dark && shakeThreshold > 0f && smoothed > shakeThreshold
        return FrameConditions(mean, smoothed, dark, shaking)
    }

    private companion object {
        const val GX = 40
        const val GY = 30
    }
}

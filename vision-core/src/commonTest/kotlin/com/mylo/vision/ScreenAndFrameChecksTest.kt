package com.mylo.vision

import com.mylo.vision.api.QualityConfig
import com.mylo.vision.capture.FrameMonitor
import com.mylo.vision.image.GrayImage
import com.mylo.vision.quality.QualityMetrics
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScreenAndFrameChecksTest {
    private val threshold = QualityConfig().screenPatternThreshold

    /** A rectified card at the quality measure size: noisy background, text lines, a photo, wavy guilloché. */
    private fun card(seed: Int = 3, guilloche: Boolean = true): GrayImage {
        val w = 512; val h = 322
        val img = GrayImage(w, h)
        val random = kotlin.random.Random(seed)
        fun rnd(): Int = random.nextInt(0, 0x8000)
        for (y in 0 until h) for (x in 0 until w) {
            var v = 200 + (x - w / 2) * 10 / w + (rnd() % 9) - 4
            // Guilloché: interlaced wavy lines whose spacing drifts across the card.
            if (guilloche) {
                val phase = y / (3.2 + 1.4 * sin(x / 70.0)) + 3.0 * sin(x / 23.0 + y / 41.0)
                v -= (10 * (0.5 + 0.5 * cos(2 * PI * phase))).toInt()
            }
            // Portrait block.
            if (x in 30..150 && y in 60..250) v = 90 + ((x - 30) * 50 / 120) + ((y - 60) * 30 / 190) + (rnd() % 7)
            img.data[y * w + x] = v.coerceIn(0, 255).toByte()
        }
        // Text lines with irregular glyph strokes.
        for (line in 0 until 7) {
            val y0 = 50 + line * 34
            var x = 190
            while (x < 480) {
                val gw = 3 + rnd() % 9; val gh = 10 + rnd() % 9
                for (yy in y0 until y0 + gh) for (xx in x until minOf(x + gw, 490)) img.data[yy * w + xx] = (30 + rnd() % 30).toByte()
                x += gw + 2 + rnd() % 7
            }
        }
        return img
    }

    /** The same card as seen through a camera pointed at a screen: aliased pixel grid + moiré bands. */
    private fun onScreen(src: GrayImage, period: Double, angleDeg: Double, amplitude: Double): GrayImage {
        val out = GrayImage(src.width, src.height)
        val a = angleDeg * PI / 180
        for (y in 0 until src.height) for (x in 0 until src.width) {
            val t = (x * cos(a) + y * sin(a)) / period
            val v = (src.data[y * src.width + x].toInt() and 0xFF) * (1 + amplitude * sin(2 * PI * t))
            out.data[y * src.width + x] = v.toInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    @Test
    fun printedCardsScoreBelowTheScreenThreshold() {
        val scores = (1..8).flatMap { seed -> listOf(true, false).map { g -> "seed=$seed guilloche=$g" to QualityMetrics.screenPattern(card(seed, g)) } }
        // Keep a wide margin: real cards must stay far below the threshold.
        for ((name, score) in scores) assertTrue(score <= threshold * 0.7f, "printed card $name scored $score")
    }

    @Test
    fun screenPatternsAreFlagged() {
        val base = card()
        // Fine pixel-grid patterns are caught at 4 % contrast, broad moiré bands from 8 %.
        val cases = listOf(2.6 to 0.0, 3.3 to 8.0, 5.0 to 20.0).map { Triple(it.first, it.second, 0.04) } +
            listOf(2.6 to 0.0, 3.3 to 8.0, 5.0 to 20.0, 9.0 to 70.0, 14.0 to 3.0).map { Triple(it.first, it.second, 0.08) }
        for ((period, angle, amp) in cases) {
            val score = QualityMetrics.screenPattern(onScreen(base, period, angle, amplitude = amp))
            assertTrue(score >= threshold, "screen period=$period angle=$angle amplitude=$amp scored only $score")
        }
    }

    @Test
    fun darkFramesAreReportedWithoutACard() {
        val monitor = FrameMonitor(darkLuma = 40f, shakeThreshold = 9f)
        val dark = Synthetic.flat(640, 480, 18)
        assertTrue(monitor.update(dark, 0).isDark)
        val normal = Synthetic.flat(640, 480, 120)
        assertFalse(FrameMonitor(40f, 9f).update(normal, 0).isDark)
    }

    @Test
    fun shakeIsDetectedButExposureChangesAreNot() {
        val scene = card(seed = 9) // any textured scene
        fun shifted(dx: Int, gain: Int = 0): GrayImage {
            val out = GrayImage(scene.width, scene.height)
            for (y in 0 until scene.height) for (x in 0 until scene.width) {
                val sx = (x + dx).coerceIn(0, scene.width - 1)
                out.data[y * scene.width + x] = ((scene.data[y * scene.width + sx].toInt() and 0xFF) + gain).coerceIn(0, 255).toByte()
            }
            return out
        }
        val steady = FrameMonitor(40f, 9f)
        var c = steady.update(scene, 0)
        for (i in 1..4) c = steady.update(shifted(0, gain = i * 6), i * 33L) // auto-exposure ramp, no motion
        assertFalse(c.isShaking, "exposure ramp read as shake: motion=${c.motion}")

        val shaky = FrameMonitor(40f, 9f)
        var d = shaky.update(scene, 0)
        for (i in 1..4) d = shaky.update(shifted(if (i % 2 == 0) 0 else 24), i * 33L)
        assertTrue(d.isShaking, "hand shake not detected: motion=${d.motion}")
    }
}

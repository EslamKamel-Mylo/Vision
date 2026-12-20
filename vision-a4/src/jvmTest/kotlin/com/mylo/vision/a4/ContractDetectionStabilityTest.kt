package com.mylo.vision.a4

import com.mylo.vision.a4.detection.A4PageDetector
import com.mylo.vision.a4.detection.A4SourceKind
import com.mylo.vision.geometry.GeometryUtils
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.RgbImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.sqrt
import kotlin.test.Test

/**
 * Real photos, live-sized, shifted by a few pixels like a hand-held camera: is a page found on every
 * frame, and how much does the reported outline move (fraction of the frame diagonal; the auto-capture
 * engine needs ≤ 0.008 between frames)? `./gradlew :vision-a4:jvmTest --tests '*ContractDetectionStabilityTest*' -Pa4.dataset.dir=<folder>`
 */
class ContractDetectionStabilityTest {
    @Test fun outlineIsFoundAndSteadyUnderJitter() {
        val dir = System.getProperty("a4.dataset.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }
            ?: run { println("a4.dataset.dir not set; skipping"); return }
        val files = dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png") }.sortedBy { it.name }.toList()
        var found = 0; var steady = 0
        for (f in files) {
            val b = ImageIO.read(f) ?: continue
            val px = IntArray(b.width * b.height); b.getRGB(0, 0, b.width, b.height, px, 0, b.width)
            val s = 1280f / maxOf(b.width, b.height)
            val live = ImageOps.resize(RgbImage(b.width, b.height, px), (b.width * s).toInt(), (b.height * s).toInt()).toGray()
            for ((label, cfg) in listOf("before" to com.mylo.vision.a4.detection.A4DetectionConfig(completeHalfPages = false), "now" to com.mylo.vision.a4.detection.A4DetectionConfig())) {
            val detector = A4PageDetector(cfg)
            var prev: com.mylo.vision.model.Quad? = null
            var maxMove = 0f; var hits = 0; var conf = 0f
            val shifts = listOf(0 to 0, 1 to -1, 2 to 1, -1 to 2, -2 to 0, 0 to -2, 1 to 1, -1 to -1)
            for ((dx, dy) in shifts) {
                val out = detector.detect(shift(live, dx, dy), A4SourceKind.LIVE_FRAME)
                val q = out.quadPx
                if (System.getProperty("a4.verbose") != null && label == "now") println("STABQ ${f.name} ($dx,$dy) conf=${out.result?.confidence} ${(q ?: out.bestRejected?.quadPx)?.corners?.joinToString { "%.0f,%.0f".format(it.x, it.y) }}")
                if (out.result != null && q != null) {
                    hits++; conf += out.result!!.confidence
                    prev?.let { maxMove = maxOf(maxMove, GeometryUtils.quadDistance(it, q) / sqrt((live.width * live.width + live.height * live.height).toFloat())) }
                    prev = q
                }
            }
            if (hits == shifts.size) found++
            if (hits == shifts.size && maxMove <= 0.008f) steady++
            println("STAB $label ${f.name}: found $hits/${shifts.size} conf=${"%.2f".format(if (hits > 0) conf / hits else 0f)} maxMove=${"%.4f".format(maxMove)}${if (hits == shifts.size && maxMove <= 0.008f) "" else "   <-- not steady"}")
            }
        }
        println("STAB SUMMARY: all frames found $found/${files.size}, steady $steady/${files.size}")
    }

    private fun shift(src: GrayImage, dx: Int, dy: Int): GrayImage {
        val out = GrayImage(src.width, src.height)
        for (y in 0 until src.height) for (x in 0 until src.width) out[x, y] = src[(x - dx).coerceIn(0, src.width - 1), (y - dy).coerceIn(0, src.height - 1)]
        return out
    }
}

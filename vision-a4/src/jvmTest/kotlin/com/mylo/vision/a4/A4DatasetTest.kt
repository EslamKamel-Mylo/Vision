package com.mylo.vision.a4

import com.mylo.vision.a4.detection.A4PageDetector
import com.mylo.vision.image.RgbImage
import java.awt.BasicStroke
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Runs the detector on real photos. Skipped unless `-Pa4.dataset.dir=<folder>` (or `A4_DATASET_DIR`)
 * is set; photos are never committed. Files whose name contains `neg` must be rejected (books,
 * ID cards, Letter paper, screens...); all others must contain one complete A4 page.
 * With `-Pa4.debug.dir=<folder>` an overlay of the detected corners is written per photo.
 *
 * Note: ImageIO ignores EXIF orientation, so store photos upright.
 */
class A4DatasetTest {
    private val dir = System.getProperty("a4.dataset.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }
    private val debugDir = System.getProperty("a4.debug.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.also { it.mkdirs() }

    @Test fun realPhotos() {
        val root = dir ?: run { println("A4 dataset not configured; skipping"); return }
        val files = root.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png") }.sortedBy { it.path }.toList()
        val detector = A4PageDetector()
        var tp = 0; var fn = 0; var tn = 0; var fp = 0
        val failures = ArrayList<String>()
        val times = ArrayList<Double>()
        for (f in files) {
            val buffered = ImageIO.read(f) ?: continue
            val px = IntArray(buffered.width * buffered.height)
            buffered.getRGB(0, 0, buffered.width, buffered.height, px, 0, buffered.width)
            val img = RgbImage(buffered.width, buffered.height, px)
            val outcome = detector.detect(img)
            times += outcome.elapsedMs
            val negative = "neg" in f.name.lowercase()
            val found = outcome.result?.takeIf { it.isComplete } != null
            when {
                negative && !found -> tn++
                negative -> { fp++; failures += "FP ${f.name} conf=${outcome.result?.confidence}" }
                found -> tp++
                else -> { fn++; failures += "FN ${f.name} best=${outcome.bestRejected}" }
            }
            println("${f.name}: ${if (found) "page" else "none"} conf=${outcome.result?.confidence} aspect=${outcome.result?.estimatedAspectRatio} ${"%.1f".format(outcome.elapsedMs)}ms")
            debugDir?.let { d -> drawOverlay(buffered, outcome.quadPx?.corners?.map { it.x to it.y }); ImageIO.write(buffered, "jpg", File(d, f.nameWithoutExtension + "_a4.jpg")) }
        }
        val sorted = times.sorted()
        println("A4 dataset: positives $tp/${tp + fn}, negatives rejected $tn/${tn + fp}; median ${sorted.getOrNull(sorted.size / 2)} ms (JVM, still images)")
        failures.forEach(::println)
        assertEquals(0, fn + fp, "dataset failures:\n" + failures.joinToString("\n"))
    }

    private fun drawOverlay(img: BufferedImage, corners: List<Pair<Float, Float>>?) {
        if (corners == null) return
        val g = img.createGraphics()
        g.color = Color.GREEN
        g.stroke = BasicStroke(maxOf(3f, img.width / 300f))
        for (i in 0 until 4) {
            val a = corners[i]; val b = corners[(i + 1) % 4]
            g.drawLine(a.first.toInt(), a.second.toInt(), b.first.toInt(), b.second.toInt())
        }
        g.dispose()
    }
}

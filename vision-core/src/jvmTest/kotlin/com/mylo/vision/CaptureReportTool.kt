package com.mylo.vision

import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.model.ScanResult
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test

/**
 * Report-only tool: runs `processImage` on every dataset photo and prints whether it was captured
 * (Success) or why not. Never asserts; skipped without -Pnid.dataset.dir.
 */
class CaptureReportTool {
    @Test fun captureReport() = runBlocking {
        val all = TestImages.samples().ifEmpty { return@runBlocking }
        val scanner = EgyptianIdScanner.create()
        var ok = 0
        for (s in all) {
            val r = scanner.processImage(s.file.readBytes())
            val line = when (r) {
                is ScanResult.Success -> {
                    ok++
                    val d = r.document
                    TestImages.debugDir?.let { File(it, "${s.name}_final.jpg").writeBytes(d.image) }
                    "OK   side=${d.side} conf=${"%.2f".format(d.classificationConfidence)} q=${"%.2f".format(d.quality.overallScore)}"
                }
                is ScanResult.Failure -> "FAIL ${r.error}"
            }
            TestImages.debugDir?.let { dir -> statusOverlay(s.file, r, File(dir, "${s.name}_status.png")) }
            println("[capture] ${s.name.padEnd(34)} exp=${s.expectedSide.name.padEnd(7)} $line")
        }
        println("[capture] captured $ok/${all.size}")
    }

    /** Photo with the detected outline: green = captured, orange = found but rejected, red banner = not found. */
    private fun statusOverlay(file: File, r: ScanResult, out: File) {
        val src = javax.imageio.ImageIO.read(file)
        val scale = minOf(1.0, 900.0 / maxOf(src.width, src.height))
        val w = (src.width * scale).toInt(); val h = (src.height * scale).toInt()
        val img = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(src, 0, 0, w, h, null)
        val det = when (r) { is ScanResult.Success -> r.detection; is ScanResult.Failure -> r.detection }
        val color = when { r is ScanResult.Success -> java.awt.Color(0, 200, 80); det != null -> java.awt.Color(255, 150, 0); else -> java.awt.Color(230, 40, 40) }
        det?.corners?.let { c ->
            val xs = IntArray(4) { (c[it].x * w).toInt() }; val ys = IntArray(4) { (c[it].y * h).toInt() }
            g.stroke = java.awt.BasicStroke(maxOf(4f, w / 150f))
            g.color = color; g.drawPolygon(xs, ys, 4)
            g.color = java.awt.Color.RED; val rr = maxOf(6, w / 90); g.fillOval(xs[0] - rr, ys[0] - rr, 2 * rr, 2 * rr) // card's top-left
        }
        val label = when (r) {
            is ScanResult.Success -> "${r.document.side}  captured"
            is ScanResult.Failure -> (det?.side?.let { "$it  " } ?: "") + when (val e = r.error) {
                is com.mylo.vision.model.ScanError.LowQuality -> "rejected: " + e.quality.issues.joinToString(", ") { it.name.lowercase().replace('_', ' ') }
                com.mylo.vision.model.ScanError.DocumentIncomplete -> "rejected: not fully visible"
                com.mylo.vision.model.ScanError.NoDocumentFound -> "no ID found"
                else -> e.toString()
            }
        }
        val fs = maxOf(18, w / 22)
        g.font = java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.BOLD, fs)
        g.color = color; g.fillRect(0, h - fs * 2, w, fs * 2)
        g.color = java.awt.Color.WHITE; g.drawString(label, fs / 2, h - fs / 2 - fs / 4)
        g.dispose()
        javax.imageio.ImageIO.write(img, "png", out)
    }
}

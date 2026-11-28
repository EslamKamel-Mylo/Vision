package com.mylo.vision

import com.mylo.vision.api.ScannerConfig
import com.mylo.vision.pipeline.DocumentDetector
import com.mylo.vision.pipeline.SourceKind
import java.awt.Color
import java.awt.image.BufferedImage
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test

/** Dumps edge maps + Hough lines for visual debugging. Only runs when nid.debug.dir is set. */
class EdgeDebugTest {
    @Test
    fun dumpEdges() {
        if (TestImages.debugDir == null) return
        val filter = System.getProperty("nid.debug.filter").orEmpty()
        val det = DocumentDetector(ScannerConfig())
        for (s in TestImages.samples().filter { smp -> filter.isEmpty() || filter.split(",").any { f -> smp.name.contains(f) } }) {
            val img = TestImages.load(s.file)
            det.detect(img, SourceKind.CAPTURE)
            val e = det.quadDetector.lastEdgeMap ?: continue
            val b = BufferedImage(e.width, e.height, BufferedImage.TYPE_INT_RGB)
            for (y in 0 until e.height) for (x in 0 until e.width) b.setRGB(x, y, if (e.edges[y * e.width + x].toInt() != 0) 0xFFFFFF else 0)
            val g = b.createGraphics()
            det.quadDetector.lastLines.forEachIndexed { i, l ->
                g.color = Color.getHSBColor(i / 30f, 1f, 1f)
                val c = l.cosT; val sn = l.sinT
                val x0 = c * l.rho; val y0 = sn * l.rho
                g.drawLine((x0 - l.tMin * sn).toInt(), (y0 + l.tMin * c).toInt(), (x0 - l.tMax * sn).toInt(), (y0 + l.tMax * c).toInt())
            }
            g.dispose()
            TestImages.saveDebug("${s.name}_edges", b)
            println("[edges] ${s.name} lines=${det.quadDetector.lastLines.size} len=${det.quadDetector.lastLines.map { it.length.toInt() }}")
        }
    }
}

class CandidateDebugTest {
    @Test
    fun dumpCandidates() {
        val filter = System.getProperty("nid.debug.filter").orEmpty()
        if (filter.isEmpty()) return
        val cfg = ScannerConfig()
        val qd = com.mylo.vision.cv.QuadDetector(cfg.detection, cfg.documentProfile.aspectRatio)
        for (s in TestImages.samples().filter { smp -> filter.split(",").any { f -> smp.name.contains(f) } }) {
            val img = TestImages.load(s.file)
            val f = com.mylo.vision.image.ImageOps.downscaleFactor(img, 640)
            val g = com.mylo.vision.image.ImageOps.downscale(img, f)
            val c = qd.detect(g, 30)
            println("[cand] ${s.name} n=${c.size} pairs-related rejects=${qd.rejects.toList()} lines=${qd.lastLines.size}")
            c.forEach { println("   score=%.2f sup=%.2f min=%.2f ar=%.3f area=%.3f tl=(%.0f,%.0f) br=(%.0f,%.0f)".format(it.score, it.edgeSupport, it.minSideSupport, it.aspectRatio, it.areaRatio, it.quad.topLeft.x, it.quad.topLeft.y, it.quad.bottomRight.x, it.quad.bottomRight.y)) }
        }
    }
}

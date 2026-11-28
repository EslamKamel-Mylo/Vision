package com.mylo.vision

import com.mylo.vision.api.ScannerConfig
import com.mylo.vision.cv.CornerRefiner
import com.mylo.vision.cv.KotlinPerspectiveWarper
import com.mylo.vision.cv.QuadDetector
import com.mylo.vision.image.ImageOps
import com.mylo.vision.model.Point
import kotlin.test.Test

/** Debug only (needs nid.debug.filter + nid.debug.dir): saves rectified crops of every candidate with classifier scores. */
class CandidateCropDebugTool {
    @Test fun dumpCandidateCrops() {
        val filter = System.getProperty("nid.debug.filter").orEmpty()
        if (filter.isEmpty() || TestImages.debugDir == null) return
        val cfg = ScannerConfig()
        val mode = System.getProperty("nid.template").orEmpty()
        val sensitive = mode.startsWith("sens")
        val pp = mode.split(":")
        val qd = if (sensitive) QuadDetector(cfg.detection, cfg.documentProfile.aspectRatio, edgeParams = com.mylo.vision.cv.EdgeParams(highPercentile = pp.getOrNull(1)?.toFloat() ?: 0.85f, minHighThreshold = pp.getOrNull(2)?.toInt() ?: 30))
        else QuadDetector(cfg.detection, cfg.documentProfile.aspectRatio)
        val cls = cfg.documentProfile.createClassifier()
        for (s in TestImages.samples().filter { smp -> filter.split(",").any { f -> smp.name.contains(f) } }) {
            val img = TestImages.load(s.file)
            val f = ImageOps.downscaleFactor(img, 640)
            val g = ImageOps.downscale(img, f)
            val off = (f - 1) / 2f
            println("[crop] ${s.name} ${img.width}x${img.height} factor=$f")
            qd.detect(g, 10, maxLines = if (sensitive) 50 else 30).forEachIndexed { i, c ->
                var q = c.quad.map { Point(it.x * f + off, it.y * f + off) }
                q = CornerRefiner.refine(img, q, searchRadius = 2f * f + 2f)
                val crop = KotlinPerspectiveWarper.warpLuma(img, q, cls.inputWidth, cls.inputHeight)
                val r = cls.classify(crop)
                val ft = r.features
                println("   #$i area=%.2f geo=%.2f ar=%.3f -> %s lik=%.2f l0=%.2f l180=%.2f f0=%.2f f180=%.2f b0=%.2f band=%.2f photo=%.0f ref=%.0f".format(
                    c.areaRatio, c.score, c.aspectRatio, r.side, r.documentLikelihood, ft["layout0"], ft["layout180"], ft["front0"], ft["front180"], ft["back0"], ft["bandCoverage"], ft["photoMean"], ft["refMean"]))
                TestImages.saveDebug("${s.name}_cand$i", TestImages.toBuffered(crop))
            }
        }
    }
}

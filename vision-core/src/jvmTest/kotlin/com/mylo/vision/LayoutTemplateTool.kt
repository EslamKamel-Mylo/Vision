package com.mylo.vision

import com.mylo.vision.api.ScannerConfig
import com.mylo.vision.classification.EgyptianNidClassifier
import com.mylo.vision.classification.LayoutDescriptor
import com.mylo.vision.image.ImageOps
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.cv.CornerRefiner
import com.mylo.vision.cv.KotlinPerspectiveWarper
import com.mylo.vision.cv.QuadDetector
import com.mylo.vision.model.Point
import kotlin.test.Test

/**
 * Calibration tool (not a regression test): builds the mean front-layout template from the dataset
 * and reports **leave-one-out** orientation accuracy and correlation separation against
 * backs and non-card background quads. Run with -Pnid.dataset.dir=... -Pnid.template=true.
 */
class LayoutTemplateTool {
    @Test
    fun buildTemplate() {
        if (System.getProperty("nid.template") != "true") return
        val cfg = ScannerConfig()
        val qd = QuadDetector(cfg.detection, cfg.documentProfile.aspectRatio)
        val cls = EgyptianNidClassifier()
        val fronts = ArrayList<Pair<String, FloatArray>>()
        val backs = ArrayList<FloatArray>()
        val negatives = ArrayList<FloatArray>()
        for (s in TestImages.samples()) {
            val img = TestImages.load(s.file)
            val f = ImageOps.downscaleFactor(img, 640)
            val g = ImageOps.downscale(img, f)
            val cands = qd.detect(g, 10)
            if (cands.isEmpty()) continue
            val off = (f - 1) / 2f
            cands.forEachIndexed { idx, c ->
                val quad = CornerRefiner.refine(img, c.quad.map { Point(it.x * f + off, it.y * f + off) }, 2f * f + 2f)
                val crop = KotlinPerspectiveWarper.warpLuma(img, quad, 320, 202)
                val r = cls.classify(crop)
                val d = LayoutDescriptor.computeDetrended(normalizeForLayout(crop))
                if (idx == 0 && s.expectedSide == DocumentSide.FRONT) {
                    val l0 = r.features["layout0"] ?: 0f; val l180 = r.features["layout180"] ?: 0f
                    // Only confidently oriented crops seed the template (no manual labels).
                    if (maxOf(l0, l180) > 0.3f && kotlin.math.abs(l0 - l180) > 0.08f) fronts += s.name to (if (l180 > l0) LayoutDescriptor.rotate180(d) else d)
                    else println("[template] skip ambiguous ${s.name}")
                } else if (idx == 0 && s.expectedSide == DocumentSide.BACK) {
                    backs += if (r.rotated180) LayoutDescriptor.rotate180(d) else d
                } else if (idx > 0 && c.areaRatio < 0.5f && r.documentLikelihood < 0.2f) {
                    negatives += d
                }
            }
        }
        fun mean(list: List<FloatArray>): FloatArray {
            val m = FloatArray(LayoutDescriptor.COLS * LayoutDescriptor.ROWS)
            list.forEach { d -> for (i in m.indices) m[i] += d[i] / list.size }
            return LayoutDescriptor.zScore(m)
        }
        // Leave-one-out: orientation + correlation with a template that never saw the sample.
        var orientOk = 0
        val looCorr = ArrayList<Float>()
        for ((name, d) in fronts) {
            val t = mean(fronts.filter { it.first != name }.map { it.second })
            val c0 = LayoutDescriptor.correlation(d, t)
            val c180 = LayoutDescriptor.correlation(LayoutDescriptor.rotate180(d), t)
            if (c0 > c180) orientOk++
            looCorr += c0
            println("[template] LOO $name corr0=%.3f corr180=%.3f".format(c0, c180))
        }
        val t = mean(fronts.map { it.second })
        val backCorr = backs.map { maxOf(LayoutDescriptor.correlation(it, t), LayoutDescriptor.correlation(LayoutDescriptor.rotate180(it), t)) }
        val negCorr = negatives.map { maxOf(LayoutDescriptor.correlation(it, t), LayoutDescriptor.correlation(LayoutDescriptor.rotate180(it), t)) }
        println("[template] fronts=${fronts.size} LOO orientation $orientOk/${fronts.size}; LOO corr min=%.3f mean=%.3f".format(looCorr.min(), looCorr.average()))
        println("[template] backs max corr=%.3f mean=%.3f (n=${backs.size})".format(backCorr.max(), backCorr.average()))
        println("[template] negatives max corr=%.3f mean=%.3f (n=${negatives.size})".format(negCorr.maxOrNull() ?: 0f, negCorr.average()))
        println("[template] KOTLIN floatArrayOf(" + t.joinToString(", ") { "%.3ff".format(it) } + ")")

        // Optional extra generation template from reference scans (nid.reference.dir, files nid_front*.png).
        val refFiles = java.io.File(System.getProperty("nid.reference.dir").orEmpty()).listFiles { f -> f.name.startsWith("nid_front") }.orEmpty()
        for (rf in refFiles) {
            val img = TestImages.load(rf)
            val m = 10 // drop the scan's thin black frame
            val inner = com.mylo.vision.image.RgbImage(img.width - 2 * m, img.height - 2 * m, IntArray((img.width - 2 * m) * (img.height - 2 * m)) { i -> img.pixels[(m + i / (img.width - 2 * m)) * img.width + m + i % (img.width - 2 * m)] })
            val gray = ImageOps.resize(inner, 320, 202).toGray()
            val rt = LayoutDescriptor.computeDetrended(normalizeForLayout(gray))
            val vsGen1 = LayoutDescriptor.correlation(rt, t)
            val negR = negatives.map { maxOf(LayoutDescriptor.correlation(it, rt), LayoutDescriptor.correlation(LayoutDescriptor.rotate180(it), rt)) }
            val backR = backs.map { maxOf(LayoutDescriptor.correlation(it, rt), LayoutDescriptor.correlation(LayoutDescriptor.rotate180(it), rt)) }
            val frontR = fronts.map { LayoutDescriptor.correlation(it.second, rt) }
            println("[template] REF ${rf.name}: corr with gen1 template=%.3f; negatives max=%.3f backs max=%.3f dataset-fronts mean=%.3f".format(vsGen1, negR.maxOrNull() ?: 0f, backR.max(), frontR.average()))
            println("[template] REFKOTLIN floatArrayOf(" + rt.joinToString(", ") { "%.3ff".format(it) } + ")")
        }
    }

    /** Same percentile stretch the classifier applies before computing the descriptor. */
    private fun normalizeForLayout(src: com.mylo.vision.image.GrayImage): com.mylo.vision.image.GrayImage {
        val n = src.width * src.height
        val hist = IntArray(256)
        for (i in 0 until n) hist[src.data[i].toInt() and 0xFF]++
        fun pct(p: Float): Int { val t = (n * p).toInt(); var a = 0; for (v in 0 until 256) { a += hist[v]; if (a > t) return v }; return 255 }
        val lo = pct(0.02f); val hi = pct(0.98f); val range = maxOf(1, hi - lo)
        return com.mylo.vision.image.GrayImage(src.width, src.height, ByteArray(n) { i -> (((src.data[i].toInt() and 0xFF) - lo) * 255 / range).coerceIn(0, 255).toByte() })
    }
}

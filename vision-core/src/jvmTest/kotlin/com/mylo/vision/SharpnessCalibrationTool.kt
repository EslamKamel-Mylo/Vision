package com.mylo.vision

import com.mylo.vision.api.ScannerConfig
import com.mylo.vision.image.GrayImage
import com.mylo.vision.pipeline.DocumentDetector
import com.mylo.vision.pipeline.SourceKind
import com.mylo.vision.quality.QualityMetrics
import com.mylo.vision.cv.KotlinPerspectiveWarper
import kotlin.test.Test

/** Calibration tool: sharpness metrics on real crops and synthetically blurred copies. */
class SharpnessCalibrationTool {
    private fun blur(src: GrayImage, r: Int): GrayImage {
        if (r == 0) return src
        val out = GrayImage(src.width, src.height)
        for (y in 0 until src.height) for (x in 0 until src.width) {
            var s = 0; var n = 0
            for (dy in -r..r) for (dx in -r..r) { val xx = (x + dx).coerceIn(0, src.width - 1); val yy = (y + dy).coerceIn(0, src.height - 1); s += src[xx, yy]; n++ }
            out[x, y] = s / n
        }
        return out
    }

    @Test fun calibrate() {
        if (System.getProperty("nid.template") != "true") return
        val det = DocumentDetector(ScannerConfig())
        for (s in TestImages.samples()) {
            val img = TestImages.load(s.file)
            val q = det.detect(img, SourceKind.CAPTURE).quadPx ?: continue
            val card = KotlinPerspectiveWarper.warpLuma(img, q, 512, 323)
            val row = (0..3).joinToString("  ") { r ->
                val b = blur(card, r)
                "r$r lap=%6.0f reblur=%.3f".format(QualityMetrics.laplacianVariance(b), QualityMetrics.reblurBlur(b))
            }
            println("[sharp] ${s.name.padEnd(24)} $row")
        }
    }
}

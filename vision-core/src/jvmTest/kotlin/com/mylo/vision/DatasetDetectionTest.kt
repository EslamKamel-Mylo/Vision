package com.mylo.vision

import com.mylo.vision.api.ScannerConfig
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.pipeline.DocumentDetector
import com.mylo.vision.pipeline.SourceKind
import com.mylo.vision.cv.KotlinPerspectiveWarper
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Runs the full detector on the real photo dataset (if configured with -Pnid.dataset.dir).
 * Prints a per-image report (no personal data) and asserts aggregate accuracy.
 */
class DatasetDetectionTest {

    @Test
    fun detectsAndClassifiesRealPhotos() {
        val samples = TestImages.samples()
        if (samples.isEmpty()) {
            println("[dataset] nid.dataset.dir not set or empty - skipping dataset test")
            return
        }
        val side = System.getProperty("nid.analysis.side")?.toIntOrNull() ?: 640
        val detector = DocumentDetector(ScannerConfig(detection = com.mylo.vision.api.DetectionConfig(analysisMaxSide = side)))
        println("[dataset] analysisMaxSide=$side")
        var detected = 0; var sideOk = 0; var labelled = 0
        val times = ArrayList<Double>()
        for (s in samples) {
            val img = TestImages.load(s.file)
            detector.detect(img, SourceKind.CAPTURE) // warm-up for timing
            val out = detector.detect(img, SourceKind.CAPTURE)
            times += out.elapsedMs
            val r = out.result
            val f = out.classification?.features.orEmpty()
            val feat = f.entries.filter { it.key in setOf("back0","back180","front0","front180","photoMean","refMean","photoTexture","digitsCoverage","bandCoverage") }.joinToString(" ") { "${it.key}=${"%.2f".format(it.value)}" }
            val q = r?.quality
            println(
                "[dataset] ${s.name.padEnd(28)} exp=${s.expectedSide.name.padEnd(5)} got=${r?.side?.name?.padEnd(7) ?: "NONE   "} " +
                    "conf=${"%.2f".format(r?.confidence ?: out.classification?.documentLikelihood ?: 0f)} " +
                    "geo=${"%.2f".format(out.candidate?.score ?: 0f)} ar=${"%.3f".format(out.candidate?.aspectRatio ?: 0f)} " +
                    "cands=${out.candidatesEvaluated} t=${"%.1f".format(out.elapsedMs)}ms " +
                    "q=${q?.overallScore?.fmt()}[sh=${q?.sharpnessScore?.fmt()} br=${q?.brightnessScore?.fmt()} gl=${q?.glareScore?.fmt()} un=${q?.uniformityScore?.fmt()} re=${q?.resolutionScore?.fmt()} ${q?.issues}] $feat",
            )
            if (r != null) detected++
            if (s.expectedSide != DocumentSide.UNKNOWN) {
                labelled++
                if (r?.side == s.expectedSide) sideOk++
            }
            TestImages.debugDir?.let {
                TestImages.saveDebug("${s.name}_overlay", TestImages.overlay(img, out.quadPx ?: out.candidate?.quad, "${r?.side} ${"%.2f".format(r?.confidence ?: 0f)}"))
                out.quadPx?.let { q -> TestImages.saveDebug("${s.name}_crop", TestImages.toBuffered(KotlinPerspectiveWarper.warpRgb(img, q, 640, 404))) }
            }
        }
        val avg = times.average()
        // Stage breakdown on the last 8 images (LIVE_FRAME mode).
        val agg = LinkedHashMap<String, Double>()
        samples.takeLast(8).forEach { smp -> val im = TestImages.load(smp.file); repeat(3) { detector.detect(im) }; detector.detect(im).stageMs.forEach { (k, v) -> agg[k] = (agg[k] ?: 0.0) + v / 8 } }
        println("[dataset] stage avg ms: " + agg.entries.joinToString { "${it.key}=${"%.1f".format(it.value)}" })
        println("[dataset] detected $detected/${samples.size}, side correct $sideOk/$labelled, avg detect ${"%.1f".format(avg)} ms (JVM)")
        assertTrue(detected >= samples.size * 0.9, "Detection rate too low: $detected/${samples.size}")
        assertTrue(sideOk >= labelled * 0.9, "Side accuracy too low: $sideOk/$labelled")
    }

    private fun Float.fmt() = "%.2f".format(this)
}

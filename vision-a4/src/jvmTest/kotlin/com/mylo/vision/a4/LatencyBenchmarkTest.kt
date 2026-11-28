package com.mylo.vision.a4

import com.mylo.vision.a4.detection.A4DetectionConfig
import com.mylo.vision.a4.detection.A4PageDetector
import com.mylo.vision.a4.detection.A4SourceKind
import com.mylo.vision.a4.processing.A4CropConfig
import com.mylo.vision.a4.processing.A4PageProcessor
import com.mylo.vision.a4.processing.PageOutputConfig
import com.mylo.vision.a4.processing.PageProcessingResult
import com.mylo.vision.a4.quality.PageQualityConfig
import com.mylo.vision.image.platformImageCodec
import com.mylo.vision.model.OutputFormat
import kotlin.math.sqrt
import kotlin.test.Test

/**
 * Desktop JVM latency of the two slow steps the user reported (hold-still frames, capture processing),
 * old vs new defaults. Relative numbers only: phones are several times slower.
 */
class LatencyBenchmarkTest {
    private fun median(xs: List<Double>) = xs.sorted()[xs.size / 2]

    @Test fun liveFrameAndCaptureProcessing() {
        // Live frame while holding still: quality is measured on every frame.
        val live = A4Synthetic.scene(960, 1280, A4Synthetic.rotatedRect(480f, 640f, 660f, 660f * sqrt(2f), 2f))
        for ((label, measure) in listOf("old live quality @800px" to 800, "new live quality @480px" to 480)) {
            val d = A4PageDetector(A4DetectionConfig(quality = PageQualityConfig(liveMeasureLongSide = measure)))
            repeat(5) { d.detect(live, A4SourceKind.LIVE_FRAME) } // JIT warm-up
            val t = (0 until 15).map { d.detect(live, A4SourceKind.LIVE_FRAME).elapsedMs }
            println("$label: median ${"%.1f".format(median(t))} ms/frame")
        }
        // 8 MP capture (3264 x 2448 upright portrait), page filling most of it.
        val codec = platformImageCodec()
        val capture = codec.encode(
            A4Synthetic.toRgb(A4Synthetic.scene(2448, 3264, A4Synthetic.rotatedRect(1224f, 1632f, 2100f, 2100f * sqrt(2f), 2f))),
            OutputFormat.JPEG, 92,
        )
        for ((label, maxLong) in listOf("old output 3508px" to 3508, "new output 2480px" to 2480)) {
            val p = A4PageProcessor(A4CropConfig(maxOutputLongSide = maxLong), PageOutputConfig(maxLongSide = maxLong))
            repeat(2) { p.process(capture.copyOf(), null, manual = false) }
            val runs = (0 until 3).map { (p.process(capture.copyOf(), null, manual = false) as PageProcessingResult.Success).timings }
            val r = runs.sortedBy { it.totalMs }[1]
            println("$label: total ${"%.0f".format(r.totalMs)} ms (decode ${"%.0f".format(r.decodeMs)}, crop ${"%.0f".format(r.cropMs)}, enhance ${"%.0f".format(r.enhanceMs)}, encode ${"%.0f".format(r.encodeMs)})")
        }
    }
}

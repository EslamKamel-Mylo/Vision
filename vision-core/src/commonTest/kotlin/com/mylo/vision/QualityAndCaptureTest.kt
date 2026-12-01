package com.mylo.vision

import com.mylo.vision.api.AutoCaptureConfig
import com.mylo.vision.api.DetectionConfig
import com.mylo.vision.api.QualityConfig
import com.mylo.vision.capture.AutoCaptureEngine
import com.mylo.vision.capture.StabilityTracker
import com.mylo.vision.image.GrayImage
import com.mylo.vision.model.DocumentDetectionResult
import com.mylo.vision.model.DocumentQuality
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.DocumentType
import com.mylo.vision.model.Point
import com.mylo.vision.model.QualityIssue
import com.mylo.vision.model.Quad
import com.mylo.vision.model.ScanError
import com.mylo.vision.model.ScanFeedback
import com.mylo.vision.model.ScannerState
import com.mylo.vision.quality.QualityEvaluator
import com.mylo.vision.quality.QualityMetrics
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QualityAndCaptureTest {

    private fun texturedCard(w: Int = 512, h: Int = 323, base: Int = 180, amp: Int = 60): GrayImage {
        // Random text-like rectangles on a flat background (aperiodic, like printed fields).
        val g = GrayImage(w, h)
        g.data.fill((base + amp / 2).coerceIn(0, 255).toByte())
        var s = 12345
        fun rnd(n: Int): Int { s = s * 1103515245 + 12345; return ((s ushr 16) and 0x7FFF) % n }
        repeat(900) {
            val x0 = rnd(w - 12); val y0 = rnd(h - 12); val bw = 1 + rnd(10); val bh = 2 + rnd(9)
            val v = base - amp / 2 + rnd(amp / 3 + 1)
            for (y in y0 until y0 + bh) for (x in x0 until x0 + bw) g[x, y] = v
        }
        return g
    }

    private fun boxBlur(src: GrayImage, r: Int): GrayImage {
        val out = GrayImage(src.width, src.height)
        for (y in 0 until src.height) for (x in 0 until src.width) {
            var s = 0; var n = 0
            for (dy in -r..r) for (dx in -r..r) {
                val xx = x + dx; val yy = y + dy
                if (xx in 0 until src.width && yy in 0 until src.height) { s += src[xx, yy]; n++ }
            }
            out[x, y] = s / n
        }
        return out
    }

    @Test fun blurLowersLaplacianVariance() {
        val sharp = texturedCard()
        val blurred = boxBlur(sharp, 3)
        assertTrue(QualityMetrics.laplacianVariance(sharp) > 10 * QualityMetrics.laplacianVariance(blurred))
        assertTrue(QualityMetrics.reblurBlur(blurred) > QualityMetrics.reblurBlur(sharp) + 0.15f)
    }

    @Test fun glareCountsOnlySaturatedBlobs() {
        val card = texturedCard(base = 200, amp = 40)
        assertEquals(0f, QualityMetrics.glareFraction(card))
        for (y in 100 until 180) for (x in 200 until 320) card[x, y] = 255
        assertTrue(QualityMetrics.glareFraction(card) > 0.04f)
        // Bright but unsaturated pastel background is not glare.
        assertEquals(0f, QualityMetrics.glareFraction(Synthetic.flat(512, 323, 238)))
        // A thin saturated strip (printed white band / barcode quiet zone) is not obscuring glare.
        val strip = texturedCard(base = 200, amp = 40)
        for (y in 170 until 186) for (x in 0 until 512) strip[x, y] = 255
        assertEquals(0f, QualityMetrics.glareFraction(strip))
    }

    @Test fun completenessDropsWhenCornerLeavesFrame() {
        val inside = listOf(Point(50f, 50f), Point(500f, 50f), Point(500f, 300f), Point(50f, 300f))
        assertEquals(1f, QualityMetrics.completeness(inside, 640, 480, 0.01f))
        val cut = listOf(Point(-5f, 50f), Point(500f, 50f), Point(500f, 300f), Point(50f, 300f))
        assertEquals(0f, QualityMetrics.completeness(cut, 640, 480, 0.01f))
    }

    @Test fun evaluatorReportsIssues() {
        val eval = QualityEvaluator(QualityConfig())
        val quad = Quad(Point(50f, 50f), Point(600f, 50f), Point(600f, 400f), Point(50f, 400f))
        val good = eval.evaluate(texturedCard(), quad, 1000, 800, 900f, 480, 0.01f)
        assertTrue(good.isAcceptable, "issues: ${good.issues}")
        val dark = eval.evaluate(texturedCard(base = 25, amp = 20), quad, 1000, 800, 900f, 480, 0.01f)
        assertTrue(QualityIssue.TOO_DARK in dark.issues)
        val blurry = eval.evaluate(boxBlur(texturedCard(), 4), quad, 1000, 800, 900f, 480, 0.01f)
        assertTrue(QualityIssue.BLURRY in blurry.issues)
        val small = eval.evaluate(texturedCard(), quad, 1000, 800, 200f, 480, 0.01f)
        assertTrue(QualityIssue.LOW_RESOLUTION in small.issues)
        listOf(good.sharpnessScore, good.brightnessScore, good.glareScore, good.overallScore).forEach { assertTrue(it in 0f..1f) }
    }

    @Test fun stabilityRequiresConsecutiveStillFrames() {
        val t = StabilityTracker(requiredFrames = 3, threshold = 0.01f)
        val q = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.6f), Point(0.2f, 0.6f))
        repeat(3) { assertFalse(t.update(q, 1f)) }
        assertTrue(t.update(q, 1f))
        assertFalse(t.update(q.map { Point(it.x + 0.05f, it.y) }, 1f), "movement resets stability")
        // Tiny jitter below threshold keeps counting.
        val q2 = q.map { Point(it.x + 0.05f, it.y) }
        repeat(3) { t.update(q2.map { Point(it.x + 0.001f, it.y) }, 1f) }
        assertTrue(t.isStable)
    }

    private fun detection(complete: Boolean = true, quality: DocumentQuality? = goodQuality(), x: Float = 0f, side: DocumentSide = DocumentSide.FRONT) =
        DocumentDetectionResult(
            DocumentType.EGYPTIAN_NATIONAL_ID, side,
            listOf(Point(0.2f + x, 0.3f), Point(0.8f + x, 0.3f), Point(0.8f + x, 0.68f), Point(0.2f + x, 0.68f)),
            com.mylo.vision.model.Rect(0.2f, 0.3f, 0.8f, 0.68f), 0.9f, 0.9f, 0.9f, complete, quality, 1280, 720,
        )

    private fun goodQuality(issues: Set<QualityIssue> = emptySet()) = DocumentQuality(1f, 1f, 1f, 1f, 1f, 1f, 1f, issues.isEmpty(), issues)

    private fun engine(now: () -> Long = { 10_000L }, side: DocumentSide? = null) =
        AutoCaptureEngine(AutoCaptureConfig(requireStableFrames = 3), DetectionConfig(), side, now).also { it.start() }

    @Test fun stabilityAllowanceScalesWithTimeBetweenFrames() {
        // 2 % of the diagonal per frame: too much at 30 fps (1.2 % allowance), steady at 6 fps (≈ 3×).
        fun quad(dx: Float) = Quad(Point(0.2f + dx, 0.3f), Point(0.8f + dx, 0.3f), Point(0.8f + dx, 0.68f), Point(0.2f + dx, 0.68f))
        val fast = StabilityTracker(3, 0.012f)
        val slow = StabilityTracker(3, 0.012f)
        for (i in 0 until 6) {
            fast.update(quad(i * 0.02f), 16f / 9f, elapsedMs = 33)
            slow.update(quad(i * 0.02f), 16f / 9f, elapsedMs = 160)
        }
        assertFalse(fast.isStable)
        assertTrue(slow.isStable)
    }

    @Test fun darkOrShakySceneWithoutCardSaysWhy() {
        val dark = com.mylo.vision.capture.FrameConditions(15f, 0f, isDark = true, isShaking = false)
        val shaky = com.mylo.vision.capture.FrameConditions(120f, 20f, isDark = false, isShaking = true)
        assertEquals(ScanFeedback.TOO_DARK, engine().onFrame(null, dark).status.feedback)
        assertEquals(ScanFeedback.TOO_SHAKY, engine().onFrame(null, shaky).status.feedback)
        assertEquals(ScanFeedback.POINT_AT_ID, engine().onFrame(null).status.feedback)
    }

    @Test fun screenHintNeedsTwoFramesAndNeverCaptures() {
        val e = engine()
        val screen = detection(quality = goodQuality(setOf(QualityIssue.SCREEN)))
        val first = e.onFrame(screen)
        assertEquals(ScannerState.LOW_QUALITY, first.status.state)
        assertTrue(first.status.feedback != ScanFeedback.SCREEN_DETECTED, "one frame must not show the hint")
        val states = (0 until 8).map { e.onFrame(screen) }
        assertTrue(states.all { it.status.feedback == ScanFeedback.SCREEN_DETECTED && !it.triggerCapture })
        // A real card afterwards is captured normally.
        assertTrue((0 until 8).map { e.onFrame(detection()) }.any { it.triggerCapture })
    }

    @Test fun capturesOnceAfterStableFrames() {
        val e = engine()
        val states = (0 until 6).map { e.onFrame(detection()) }
        assertEquals(ScannerState.DOCUMENT_UNSTABLE, states[0].status.state)
        val triggers = states.count { it.triggerCapture }
        assertEquals(1, triggers, "exactly one capture")
        assertEquals(ScannerState.CAPTURING, e.status.state)
        // Frames during capture are ignored.
        assertFalse(e.onFrame(detection()).triggerCapture)
        e.onProcessing(); assertEquals(ScannerState.PROCESSING, e.status.state)
        e.onSuccess(detection()); assertEquals(ScannerState.SUCCESS, e.status.state)
        assertFalse(e.onFrame(detection()).triggerCapture, "no capture after success until restart")
        e.reset(); assertEquals(ScannerState.SEARCHING, e.status.state)
    }

    @Test fun movingCardNeverCaptures() {
        val e = engine()
        repeat(20) { i -> assertFalse(e.onFrame(detection(x = (i % 2) * 0.05f)).triggerCapture) }
        assertEquals(ScannerState.DOCUMENT_UNSTABLE, e.status.state)
    }

    @Test fun incompleteAndLowQualityBlockCapture() {
        val e = engine()
        repeat(6) { assertFalse(e.onFrame(detection(complete = false)).triggerCapture) }
        assertEquals(ScannerState.DOCUMENT_INCOMPLETE, e.status.state)
        assertEquals(ScanFeedback.MOVE_INTO_FRAME, e.status.feedback)
        repeat(6) { assertFalse(e.onFrame(detection(quality = goodQuality(setOf(QualityIssue.GLARE)))).triggerCapture) }
        assertEquals(ScannerState.LOW_QUALITY, e.status.state)
        assertEquals(ScanFeedback.REDUCE_GLARE, e.status.feedback)
    }

    @Test fun briefDropoutsAreToleratedButLongLossResets() {
        val e = engine()
        e.onFrame(detection()); e.onFrame(null)
        assertEquals(ScannerState.DOCUMENT_UNSTABLE, e.status.state)
        repeat(5) { e.onFrame(null) }
        assertEquals(ScannerState.SEARCHING, e.status.state)
    }

    @Test fun wrongSideIsReported() {
        val e = engine(side = DocumentSide.BACK)
        repeat(5) { assertFalse(e.onFrame(detection(side = DocumentSide.FRONT)).triggerCapture) }
        assertEquals(ScanFeedback.WRONG_SIDE, e.status.feedback)
    }

    @Test fun retryableFailureReturnsToSearching() {
        val e = engine()
        repeat(4) { e.onFrame(detection()) }
        e.onProcessing()
        e.onFailure(ScanError.NoDocumentFound, retryable = true)
        assertEquals(ScannerState.SEARCHING, e.status.state)
        e.onFailure(ScanError.Internal("x"), retryable = false)
        assertEquals(ScannerState.ERROR, e.status.state)
    }

    @Test fun cooldownPreventsRapidRecapture() {
        var now = 0L
        val e = engine(now = { now })
        repeat(4) { e.onFrame(detection()) }
        assertEquals(ScannerState.CAPTURING, e.status.state)
        e.onFailure(ScanError.NoDocumentFound, retryable = true)
        now = 100
        val again = (0 until 6).map { e.onFrame(detection()) }
        assertTrue(again.none { it.triggerCapture })
        assertEquals(ScannerState.READY_TO_CAPTURE, e.status.state)
        now = 5_000
        assertTrue(e.onFrame(detection()).triggerCapture)
    }
}

package com.mylo.vision.a4

import com.mylo.vision.a4.capture.A4AutoCaptureConfig
import com.mylo.vision.a4.capture.A4AutoCaptureEngine
import com.mylo.vision.a4.capture.CaptureDecision
import com.mylo.vision.a4.model.A4DetectionResult
import com.mylo.vision.a4.model.ContractScannerState
import com.mylo.vision.a4.model.PageOrientation
import com.mylo.vision.a4.model.PageQuality
import com.mylo.vision.a4.model.PageQualityIssue
import com.mylo.vision.a4.model.ScanHint
import com.mylo.vision.model.Point
import com.mylo.vision.model.Rect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoCaptureEngineTest {
    private var time = 0L
    // Frame-count semantics for these tests (requireStableMs = 0); the time rule has its own test.
    private val cfg = A4AutoCaptureConfig(requireStableFrames = 5, requireStableMs = 0, cooldownMs = 1000, pageCapturedHoldMs = 500)
    private fun engine(auto: Boolean = true) = A4AutoCaptureEngine(cfg, auto) { time }.also { it.start() }

    private val good = PageQuality(1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, true, emptySet())
    private fun result(dx: Float = 0f, complete: Boolean = true, quality: PageQuality? = good, confidence: Float = 0.9f) = A4DetectionResult(
        corners = listOf(Point(0.2f + dx, 0.1f), Point(0.8f + dx, 0.1f), Point(0.8f + dx, 0.9f), Point(0.2f + dx, 0.9f)),
        boundingBox = Rect(0.2f, 0.1f, 0.8f, 0.9f), orientation = PageOrientation.PORTRAIT, confidence = confidence,
        isComplete = complete, quality = quality, estimatedAspectRatio = 1.414f, frameWidth = 960, frameHeight = 1280,
    )

    private fun A4AutoCaptureEngine.feed(n: Int, r: () -> A4DetectionResult?, sig: FloatArray? = null): List<CaptureDecision> =
        (0 until n).map { time += 40; onFrame(r(), sig) }

    private fun sig(seed: Int) = FloatArray(64) { if ((it * 7 + seed * 13) % 5 < 2) 1f else -0.6667f }.also { v ->
        val m = v.average().toFloat(); var s = 0f; for (i in v.indices) { v[i] -= m; s += v[i] * v[i] }
        val sd = kotlin.math.sqrt(s / v.size); for (i in v.indices) v[i] /= sd
    }

    @Test fun stablePageTriggersExactlyOnce() {
        val e = engine()
        val d = e.feed(12, { result() })
        assertEquals(1, d.count { it.triggerCapture })
        // stable frames: first frame has no predecessor, then 5 stable frames are needed.
        assertTrue(d[5].triggerCapture, "trigger expected on frame 6, got ${d.indexOfFirst { it.triggerCapture }}")
        assertEquals(ContractScannerState.CAPTURING, e.state)
        assertTrue(d.drop(6).all { it.state == ContractScannerState.CAPTURING && !it.triggerCapture })
    }

    @Test fun holdIsTimeBasedNotFrameCountBased() {
        val timed = A4AutoCaptureEngine(A4AutoCaptureConfig(requireStableFrames = 3, requireStableMs = 400), true) { time }.also { it.start() }
        // Slow phone: 200 ms per analysed frame -> 3 stable frames take 600 ms (> 400): capture on frame 4.
        val slow = (0 until 10).map { time += 200; timed.onFrame(result()) }
        assertEquals(3, slow.indexOfFirst { it.triggerCapture })
        // Fast phone: 30 ms per frame -> needs the 400 ms, not just 3 frames.
        val fast = A4AutoCaptureEngine(A4AutoCaptureConfig(requireStableFrames = 3, requireStableMs = 400), true) { time }.also { it.start() }
        val f = (0 until 30).map { time += 30; fast.onFrame(result()) }
        val i = f.indexOfFirst { it.triggerCapture }
        assertTrue(i in 13..15, "fast phone should capture after ~400 ms, got frame $i")
    }

    @Test fun oneBadQualityFrameDoesNotRestartTheHold() {
        val e = engine()
        val glare = good.copy(glareScore = 0f, isAcceptable = false, issues = setOf(PageQualityIssue.GLARE))
        e.feed(4, { result() })
        val bad = e.feed(1, { result(quality = glare) }).single()
        assertEquals(ContractScannerState.LOW_QUALITY, bad.state)
        assertTrue(bad.stabilityProgress > 0.5f, "progress kept: ${bad.stabilityProgress}")
        assertTrue(e.feed(1, { result() }).single().triggerCapture, "good frame right after should capture")
    }

    @Test fun movingPageIsUnstable() {
        val e = engine()
        var x = 0f
        val d = e.feed(20, { x += 0.03f; result(dx = x % 0.2f) })
        assertTrue(d.none { it.triggerCapture })
        assertTrue(d.drop(1).all { it.state == ContractScannerState.DOCUMENT_UNSTABLE })
    }

    @Test fun incompletePageNeverCaptures() {
        val d = engine().feed(15, { result(complete = false) })
        assertTrue(d.none { it.triggerCapture })
        assertTrue(d.all { it.state == ContractScannerState.DOCUMENT_INCOMPLETE && it.hint == ScanHint.SHOW_WHOLE_PAGE })
    }

    @Test fun lowQualityBlocksCaptureWithHint() {
        val glare = good.copy(glareScore = 0f, isAcceptable = false, issues = setOf(PageQualityIssue.GLARE))
        val d = engine().feed(15, { result(quality = glare) })
        assertTrue(d.none { it.triggerCapture })
        assertEquals(ContractScannerState.LOW_QUALITY, d.last().state)
        assertEquals(ScanHint.AVOID_GLARE, d.last().hint)
    }

    @Test fun lostPageFallsBackToSearching() {
        val e = engine()
        e.feed(3, { result() })
        val d = e.feed(5, { null })
        assertEquals(ContractScannerState.SEARCHING, d.last().state)
        assertEquals(0f, d.last().stabilityProgress)
    }

    @Test fun samePageIsNotCapturedTwiceButNextPageIs() {
        val e = engine()
        val a = sig(1); val b = sig(2)
        e.feed(8, { result() }, a)
        e.onProcessing(); e.onPageCaptured(a)
        assertEquals(ContractScannerState.PAGE_CAPTURED, e.state)
        time += 600
        val same = e.feed(30, { result() }, a)
        assertTrue(same.none { it.triggerCapture }, "same page captured twice")
        assertEquals(ScanHint.NEXT_PAGE, same.last().hint)
        val next = e.feed(15, { result() }, b)
        assertEquals(1, next.count { it.triggerCapture }, "next page not captured")
    }

    @Test fun pageRemovedAndPutBackCanBeCapturedAgain() {
        val e = engine()
        val a = sig(1)
        e.feed(8, { result() }, a); e.onProcessing(); e.onPageCaptured(a)
        time += 600
        e.feed(6, { null })
        assertEquals(1, e.feed(10, { result() }, a).count { it.triggerCapture })
    }

    @Test fun failureAppliesCooldown() {
        val e = engine()
        e.feed(8, { result() })
        e.onProcessing(); e.onCaptureFailed(retryable = true)
        assertEquals(ContractScannerState.SEARCHING, e.state)
        // Stable again within the cooldown: READY but no trigger.
        val within = (0 until 7).map { time += 10; e.onFrame(result()) }
        assertTrue(within.none { it.triggerCapture })
        time += 1000
        assertTrue(e.onFrame(result()).triggerCapture)
    }

    @Test fun autoCaptureDisabledOnlyReportsReady() {
        val d = engine(auto = false).feed(12, { result() })
        assertTrue(d.none { it.triggerCapture })
        assertEquals(ContractScannerState.READY_TO_CAPTURE, d.last().state)
    }

    @Test fun manualCaptureAndBlocking() {
        val e = engine()
        assertTrue(e.requestManualCapture())
        assertFalse(e.requestManualCapture(), "second manual capture while capturing")
        e.onProcessing(); e.onPageCaptured(null)
        e.setBlocked(true)
        time += 600
        assertEquals(ScanHint.MAX_PAGES_REACHED, e.onFrame(result()).hint)
        assertFalse(e.requestManualCapture())
    }
}

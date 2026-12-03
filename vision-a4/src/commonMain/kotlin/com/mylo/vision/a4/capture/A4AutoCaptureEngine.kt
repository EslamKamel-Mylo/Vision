package com.mylo.vision.a4.capture

import com.mylo.vision.a4.model.A4DetectionResult
import com.mylo.vision.a4.model.ContractScannerState
import com.mylo.vision.a4.model.ContractScannerState.CAPTURING
import com.mylo.vision.a4.model.ContractScannerState.DOCUMENT_DETECTED
import com.mylo.vision.a4.model.ContractScannerState.DOCUMENT_INCOMPLETE
import com.mylo.vision.a4.model.ContractScannerState.DOCUMENT_UNSTABLE
import com.mylo.vision.a4.model.ContractScannerState.ERROR
import com.mylo.vision.a4.model.ContractScannerState.INITIALIZING
import com.mylo.vision.a4.model.ContractScannerState.LOW_QUALITY
import com.mylo.vision.a4.model.ContractScannerState.PAGE_CAPTURED
import com.mylo.vision.a4.model.ContractScannerState.PROCESSING
import com.mylo.vision.a4.model.ContractScannerState.READY_TO_CAPTURE
import com.mylo.vision.a4.model.ContractScannerState.SEARCHING
import com.mylo.vision.a4.model.PageQualityIssue
import com.mylo.vision.a4.model.ScanHint
import com.mylo.vision.geometry.GeometryUtils
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Auto-capture tuning. Defaults are reasoned starting points (not yet tuned on live footage).
 */
public data class A4AutoCaptureConfig(
    /**
     * Capture once the page has been steady for [requireStableMs] **and** at least this many
     * consecutive frames. Time-based so the hold lasts the same on slow and fast phones
     * (8 frames used to mean 1–1.6 s at the 5–8 fps a phone analyses at).
     */
    val requireStableFrames: Int = 3,
    val requireStableMs: Long = 500,
    /**
     * Max corner movement between consecutive frames, fraction of the frame diagonal (hand-held jitter).
     * 0.8 % ≈ 6 px on a 640×480 analysis frame: well above the detector's corner noise (1–2 px).
     */
    val stabilityThreshold: Float = 0.008f,
    /**
     * Max distance the corners may wander from where they were when the steady hold began, fraction of
     * the frame diagonal. Bounds slow drift that passes the per-frame check on a fast phone (at 30 fps,
     * 0.5 % per frame is a 15 %/s sweep that blurs the still).
     */
    val maxDrift: Float = 0.012f,
    /** Max relative change of the page area between consecutive frames. */
    val maxAreaChange: Float = 0.04f,
    /** Frames without a page tolerated before dropping back to SEARCHING. */
    val lostFrameTolerance: Int = 3,
    /** Detection confidence required to count a frame towards capture. */
    val minimumConfidence: Float = 0.6f,
    /** Minimum time between two automatic capture attempts (also after a failed attempt), ms. */
    val cooldownMs: Long = 1200,
    /** How long PAGE_CAPTURED is shown before searching for the next page, ms. */
    val pageCapturedHoldMs: Long = 500,
    /**
     * Two page signatures with a correlation at or above this are the same page: it is not captured
     * again until a different page (or no page) is seen. Duplicate-capture guard.
     */
    val samePageCorrelation: Float = 0.80f,
) {
    init {
        require(requireStableFrames >= 1) { "requireStableFrames must be >= 1" }
        require(requireStableMs >= 0) { "requireStableMs must be >= 0" }
        require(stabilityThreshold > 0f && maxAreaChange > 0f && maxDrift > 0f)
        require(samePageCorrelation in 0f..1f)
    }
}

/**
 * Tracks the four corners across consecutive frames. Label-independent (a corner relabel is not motion).
 * Distances are in pixels of the frame the corners were normalized to, relative to its diagonal.
 */
public class PageStabilityTracker(private val config: A4AutoCaptureConfig) {
    private var last: Quad? = null
    private var anchor: Quad? = null
    private var lastArea = 0f
    public var stableFrames: Int = 0
        private set
    private var lastTime = 0L
    private var stableSince = 0L
    /** Movement of the last update, fraction of the diagonal (diagnostics). */
    public var lastMovement: Float = 0f
        private set

    /** Time (ms) the page has been steady, 0 when it is not. */
    public fun stableMs(now: Long): Long = if (stableFrames > 0) now - stableSince else 0L

    /** @return true when the page did not move more than the thresholds since the previous frame. */
    public fun update(result: A4DetectionResult, now: Long = 0L): Boolean {
        val w = result.frameWidth.toFloat(); val h = result.frameHeight.toFloat()
        val quad = Quad.fromList(result.corners.map { Point(it.x * w, it.y * h) })
        val diag = sqrt(w * w + h * h)
        val prev = last
        val area = quad.area()
        last = quad
        val stable = if (prev == null) false else {
            lastMovement = GeometryUtils.quadDistance(prev, quad) / diag
            val areaChange = abs(area - lastArea) / max(lastArea, 1f)
            // The hold is measured from where the page was when it began (the previous frame for a new hold).
            val from = if (stableFrames == 0) prev else anchor ?: prev
            val drift = GeometryUtils.quadDistance(from, quad) / diag
            lastMovement <= config.stabilityThreshold && areaChange <= config.maxAreaChange && drift <= config.maxDrift
        }
        lastArea = area
        // The steady period starts at the previous frame (the first of the steady pair).
        if (stable && stableFrames == 0) { stableSince = lastTime; anchor = prev }
        stableFrames = if (stable) stableFrames + 1 else 0
        lastTime = now
        return stable
    }

    public fun reset() {
        last = null; anchor = null; stableFrames = 0; lastMovement = 0f; stableSince = 0L
    }
}

/** Output of one engine step. */
public data class CaptureDecision(
    val state: ContractScannerState,
    val hint: ScanHint,
    val stabilityProgress: Float,
    /** True exactly once per capture: the caller must take the high-resolution still now. */
    val triggerCapture: Boolean = false,
)

/**
 * Pure, clock-injected auto-capture state machine (no threads, no camera): feed it one
 * [A4DetectionResult] per analysed frame and it decides when to capture.
 *
 * Capture requires, on [A4AutoCaptureConfig.requireStableFrames] consecutive frames: a page with
 * confidence ≥ minimum, all four corners visible, an acceptable [com.mylo.vision.a4.model.PageQuality]
 * (resolution included), corners and area stable, the cooldown elapsed, and a page that is **not**
 * the one captured last (signature correlation below [A4AutoCaptureConfig.samePageCorrelation]).
 *
 * Exactly one capture is triggered per page: while CAPTURING / PROCESSING frames are ignored, and
 * after PAGE_CAPTURED the same page in view is reported with [ScanHint.NEXT_PAGE] instead of being
 * captured again.
 *
 * Not thread-safe; the owner serialises calls.
 */
public class A4AutoCaptureEngine(
    private val config: A4AutoCaptureConfig = A4AutoCaptureConfig(),
    private val autoCaptureEnabled: Boolean = true,
    private val clock: () -> Long,
) {
    private val stability = PageStabilityTracker(config)
    public var state: ContractScannerState = INITIALIZING
        private set
    private var hint = ScanHint.NONE
    private var lostFrames = 0
    private var lastAttemptAt = Long.MIN_VALUE / 2
    private var capturedAt = 0L
    private var lastCapturedSignature: FloatArray? = null
    private var blocked = false
    private var differentPageFrames = 0

    public val current: CaptureDecision get() = CaptureDecision(state, hint, progress())

    public fun start() {
        state = SEARCHING; hint = ScanHint.POINT_AT_PAGE
        stability.reset(); lostFrames = 0
    }

    /** Stop accepting automatic captures (e.g. max pages reached). Manual capture is refused too. */
    public fun setBlocked(value: Boolean, hint: ScanHint = ScanHint.MAX_PAGES_REACHED) {
        blocked = value
        blockedHint = hint
    }

    private var blockedHint = ScanHint.MAX_PAGES_REACHED

    /**
     * One analysed frame.
     * @param signature content signature of the detected page (see [PageSignature]); enables the
     *   duplicate guard. Null disables it for this frame.
     * @param wrongDocument the page in view was recognised as a different document than the one the
     *   guided sequence expects: it is held (no capture) with [ScanHint.WRONG_DOCUMENT].
     * @param differentDocument the page in view was recognised as another document than the last capture:
     *   it is certainly a new page, so the duplicate guard is cleared at once (two different forms can
     *   have similar coarse layouts, e.g. the two sides of one contract sheet).
     */
    public fun onFrame(result: A4DetectionResult?, signature: FloatArray? = null, wrongDocument: Boolean = false, differentDocument: Boolean = false): CaptureDecision {
        val now = clock()
        lastNow = now
        when (state) {
            INITIALIZING, CAPTURING, PROCESSING, ERROR -> return current
            PAGE_CAPTURED -> {
                if (now - capturedAt < config.pageCapturedHoldMs) return current
                state = SEARCHING; stability.reset()
            }
            else -> Unit
        }
        if (blocked) return set(SEARCHING, blockedHint, resetStability = true)

        if (result == null || result.confidence < config.minimumConfidence) {
            lostFrames++
            if (lostFrames > config.lostFrameTolerance || state == SEARCHING) {
                // The previous page left the view: the next detection may be the same page again (re-placed).
                if (lostFrames > config.lostFrameTolerance) lastCapturedSignature = null
                return set(SEARCHING, ScanHint.POINT_AT_PAGE, resetStability = true)
            }
            return current
        }
        lostFrames = 0

        if (differentDocument && lastCapturedSignature != null) {
            lastCapturedSignature = null; differentPageFrames = 0
            stability.reset()
        }
        val prior = lastCapturedSignature
        if (prior != null && signature != null) {
            if (PageSignature.correlation(prior, signature) >= config.samePageCorrelation) {
                differentPageFrames = 0
                stability.update(result, now)
                return set(DOCUMENT_DETECTED, ScanHint.NEXT_PAGE, resetStability = false, progressOverride = 0f)
            }
            // Clear the guard only after several consecutive frames showing a different page, so one
            // noisy signature of the same page (motion blur, a hand) cannot cause a duplicate capture.
            if (++differentPageFrames < DIFFERENT_PAGE_FRAMES) {
                stability.update(result, now)
                return set(DOCUMENT_DETECTED, ScanHint.NEXT_PAGE, resetStability = false, progressOverride = 0f)
            }
            // A different page: its stability is counted from now on, not across the page change.
            lastCapturedSignature = null; differentPageFrames = 0
            stability.reset()
        }

        if (!result.isComplete) return set(DOCUMENT_INCOMPLETE, ScanHint.SHOW_WHOLE_PAGE, resetStability = true)
        if (wrongDocument) return set(DOCUMENT_DETECTED, ScanHint.WRONG_DOCUMENT, resetStability = true)

        val stable = stability.update(result, now)
        val quality = result.quality
        val qualityHint = quality?.let { hintFor(it.issues) } ?: ScanHint.NONE
        if (quality != null && !quality.isAcceptable) {
            // Keep the steadiness progress (one flickering quality frame must not restart the hold);
            // capture only fires on a frame whose quality is acceptable.
            return set(LOW_QUALITY, qualityHint, resetStability = false)
        }
        if (!stable) return set(if (stability.lastMovement > 0f) DOCUMENT_UNSTABLE else DOCUMENT_DETECTED, ScanHint.HOLD_STILL, resetStability = false)

        if (stability.stableFrames < config.requireStableFrames || stability.stableMs(now) < config.requireStableMs) {
            return set(DOCUMENT_DETECTED, ScanHint.HOLD_STILL, resetStability = false)
        }
        if (!autoCaptureEnabled || now - lastAttemptAt < config.cooldownMs) return set(READY_TO_CAPTURE, ScanHint.HOLD_STILL, resetStability = false)

        lastAttemptAt = now
        state = CAPTURING; hint = ScanHint.HOLD_STILL
        return CaptureDecision(READY_TO_CAPTURE, ScanHint.HOLD_STILL, 1f, triggerCapture = true)
    }

    /** Manual shutter. @return false when a capture is already running or capture is blocked. */
    public fun requestManualCapture(): Boolean {
        if (blocked || state in setOf(INITIALIZING, CAPTURING, PROCESSING, ERROR)) return false
        lastAttemptAt = clock()
        state = CAPTURING; hint = ScanHint.HOLD_STILL
        return true
    }

    /** The still was taken; processing starts. */
    public fun onProcessing() {
        if (state == CAPTURING) state = PROCESSING
    }

    /** The page was added. [signature] (of the captured page) arms the duplicate guard. */
    public fun onPageCaptured(signature: FloatArray?) {
        lastCapturedSignature = signature; differentPageFrames = 0
        capturedAt = clock()
        state = PAGE_CAPTURED; hint = ScanHint.NEXT_PAGE
        stability.reset(); lostFrames = 0
    }

    /**
     * A page captured earlier (and already left behind by [onPageCaptured]) failed to process in the
     * background: disarm the duplicate guard so the same page can be captured again right away.
     */
    public fun forgetCapturedPage() {
        lastCapturedSignature = null; differentPageFrames = 0
        if (state == PAGE_CAPTURED) { state = SEARCHING; hint = ScanHint.POINT_AT_PAGE; stability.reset() }
    }

    /** Capture or processing failed. Retryable failures go back to searching after the cooldown. */
    public fun onCaptureFailed(retryable: Boolean) {
        stability.reset()
        lastAttemptAt = clock()
        state = if (retryable) SEARCHING else ERROR
        hint = if (retryable) ScanHint.POINT_AT_PAGE else ScanHint.NONE
    }

    /** Re-arms the engine (e.g. after an error, or when the UI returns to the camera). */
    public fun restart(keepDuplicateGuard: Boolean = true) {
        if (!keepDuplicateGuard) lastCapturedSignature = null
        start()
    }

    public fun stop() {
        state = INITIALIZING; stability.reset()
    }

    private fun set(s: ContractScannerState, h: ScanHint, resetStability: Boolean, progressOverride: Float? = null): CaptureDecision {
        if (resetStability) stability.reset()
        state = s; hint = h
        return CaptureDecision(s, h, progressOverride ?: progress())
    }

    private var lastNow = 0L

    private fun progress(): Float {
        val byFrames = stability.stableFrames.toFloat() / config.requireStableFrames
        val byTime = if (config.requireStableMs <= 0) 1f else stability.stableMs(lastNow).toFloat() / config.requireStableMs
        return minOf(byFrames, byTime).coerceIn(0f, 1f)
    }

    private companion object {
        const val DIFFERENT_PAGE_FRAMES = 3
    }

    private fun hintFor(issues: Set<PageQualityIssue>): ScanHint = when {
        PageQualityIssue.INCOMPLETE in issues -> ScanHint.SHOW_WHOLE_PAGE
        PageQualityIssue.LOW_RESOLUTION in issues -> ScanHint.MOVE_CLOSER
        PageQualityIssue.GLARE in issues -> ScanHint.AVOID_GLARE
        PageQualityIssue.TOO_DARK in issues -> ScanHint.MORE_LIGHT
        PageQualityIssue.TOO_BRIGHT in issues -> ScanHint.LESS_LIGHT
        PageQualityIssue.SHADOW in issues -> ScanHint.AVOID_SHADOW
        PageQualityIssue.BLURRY in issues -> ScanHint.IMPROVE_FOCUS
        PageQualityIssue.LOW_CONTRAST in issues -> ScanHint.MORE_LIGHT
        else -> ScanHint.NONE
    }
}

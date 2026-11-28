package com.mylo.vision.capture

import com.mylo.vision.api.AutoCaptureConfig
import com.mylo.vision.api.DetectionConfig
import com.mylo.vision.model.DocumentDetectionResult
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.QualityIssue
import com.mylo.vision.model.ScanFeedback
import com.mylo.vision.model.ScannerState
import com.mylo.vision.model.ScannerStatus

/**
 * Pure state machine deciding, frame by frame, whether the document can be captured.
 * No threading, no camera: feed it detections and it returns the new status plus whether a
 * capture must be triggered **now** (emitted exactly once per document).
 *
 * Transitions (live phase):
 * ```
 * SEARCHING ──detection──▶ DOCUMENT_DETECTED ─┬─ incomplete ─▶ DOCUMENT_INCOMPLETE
 *     ▲                                       ├─ low quality ─▶ LOW_QUALITY
 *     │ lost > tolerance                      ├─ moving ──────▶ DOCUMENT_UNSTABLE
 *     └───────────────────────────────────────┴─ stable N ────▶ READY_TO_CAPTURE ─▶ CAPTURING
 * CAPTURING ─▶ PROCESSING ─▶ SUCCESS | (retryable failure ─▶ SEARCHING) | ERROR
 * ```
 * Frames received while CAPTURING/PROCESSING/SUCCESS are ignored, which prevents double captures.
 */
public class AutoCaptureEngine(
    private val capture: AutoCaptureConfig,
    private val detection: DetectionConfig,
    private val requiredSide: DocumentSide? = null,
    private val clock: () -> Long,
) {
    public data class Decision(val status: ScannerStatus, val triggerCapture: Boolean)

    private val tracker = StabilityTracker(capture.requireStableFrames, capture.stabilityThreshold)
    private var lostFrames = 0
    private var lastCaptureAt = Long.MIN_VALUE / 2
    private var lastDetection: DocumentDetectionResult? = null

    public var status: ScannerStatus = ScannerStatus(ScannerState.INITIALIZING)
        private set

    public fun start() {
        reset()
        status = ScannerStatus(ScannerState.SEARCHING, ScanFeedback.POINT_AT_ID)
    }

    public fun reset() {
        tracker.reset()
        lostFrames = 0
        lastDetection = null
        status = ScannerStatus(ScannerState.SEARCHING, ScanFeedback.POINT_AT_ID)
    }

    /** Feeds one analysed frame. `detection == null` means nothing card-like was found. */
    public fun onFrame(detection: DocumentDetectionResult?): Decision {
        if (status.state in BUSY_STATES) return Decision(status, false)
        if (detection == null) {
            lostFrames++
            if (lostFrames > capture.lostFrameTolerance || lastDetection == null) {
                tracker.reset()
                lastDetection = null
                return emit(ScannerStatus(ScannerState.SEARCHING, ScanFeedback.POINT_AT_ID))
            }
            // Brief dropout: keep the previous state but don't advance stability.
            return Decision(status, false)
        }
        lostFrames = 0
        lastDetection = detection
        val aspect = detection.frameWidth.toFloat() / detection.frameHeight
        tracker.update(detection.quad, aspect)
        val progress = tracker.progress

        if (requiredSide != null && detection.side != DocumentSide.UNKNOWN && detection.side != requiredSide) {
            tracker.reset()
            return emit(ScannerStatus(ScannerState.DOCUMENT_DETECTED, ScanFeedback.WRONG_SIDE, detection))
        }
        if (!detection.isComplete) {
            tracker.reset()
            return emit(ScannerStatus(ScannerState.DOCUMENT_INCOMPLETE, ScanFeedback.MOVE_INTO_FRAME, detection))
        }
        val quality = detection.quality
        if (quality != null && !quality.isAcceptable) {
            return emit(ScannerStatus(ScannerState.LOW_QUALITY, feedbackFor(quality.issues), detection, progress))
        }
        if (detection.classificationConfidence < this.detection.minimumClassificationConfidence) {
            return emit(ScannerStatus(ScannerState.DOCUMENT_DETECTED, ScanFeedback.HOLD_STILL, detection, progress))
        }
        if (!tracker.isStable) {
            return emit(ScannerStatus(ScannerState.DOCUMENT_UNSTABLE, ScanFeedback.HOLD_STILL, detection, progress))
        }
        val now = clock()
        if (!capture.enabled || now - lastCaptureAt < capture.cooldownMs) {
            return emit(ScannerStatus(ScannerState.READY_TO_CAPTURE, ScanFeedback.HOLD_STILL, detection, 1f))
        }
        lastCaptureAt = now
        status = ScannerStatus(ScannerState.CAPTURING, ScanFeedback.CAPTURING, detection, 1f)
        return Decision(status, true)
    }

    /** Manual trigger (e.g. a fallback shutter button); honours the same single-capture guard. */
    public fun requestManualCapture(): Boolean {
        if (status.state in BUSY_STATES) return false
        lastCaptureAt = clock()
        status = ScannerStatus(ScannerState.CAPTURING, ScanFeedback.CAPTURING, lastDetection, 1f)
        return true
    }

    public fun onProcessing(): ScannerStatus = emit(status.copy(state = ScannerState.PROCESSING, feedback = ScanFeedback.PROCESSING)).status

    public fun onSuccess(detection: DocumentDetectionResult): ScannerStatus =
        emit(ScannerStatus(ScannerState.SUCCESS, ScanFeedback.DONE, detection, 1f)).status

    /** A retryable failure (blurry capture, document moved) returns to SEARCHING; fatal ones go to ERROR. */
    public fun onFailure(error: com.mylo.vision.model.ScanError, retryable: Boolean): ScannerStatus {
        tracker.reset()
        return if (retryable) {
            emit(ScannerStatus(ScannerState.SEARCHING, ScanFeedback.POINT_AT_ID, error = error)).status
        } else {
            emit(ScannerStatus(ScannerState.ERROR, ScanFeedback.FAILED, error = error)).status
        }
    }

    private fun emit(s: ScannerStatus): Decision {
        status = s
        return Decision(s, false)
    }

    private fun feedbackFor(issues: Set<QualityIssue>): ScanFeedback = when {
        QualityIssue.INCOMPLETE in issues -> ScanFeedback.MOVE_INTO_FRAME
        QualityIssue.LOW_RESOLUTION in issues -> ScanFeedback.MOVE_CLOSER
        QualityIssue.GLARE in issues -> ScanFeedback.REDUCE_GLARE
        QualityIssue.TOO_DARK in issues -> ScanFeedback.TOO_DARK
        QualityIssue.TOO_BRIGHT in issues -> ScanFeedback.TOO_BRIGHT
        QualityIssue.BLURRY in issues -> ScanFeedback.TOO_BLURRY
        else -> ScanFeedback.HOLD_STILL
    }

    private companion object {
        val BUSY_STATES = setOf(ScannerState.CAPTURING, ScannerState.PROCESSING, ScannerState.SUCCESS, ScannerState.ERROR)
    }
}

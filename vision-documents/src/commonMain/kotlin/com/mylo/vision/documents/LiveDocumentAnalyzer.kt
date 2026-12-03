package com.mylo.vision.documents

import com.mylo.vision.a4.capture.A4AutoCaptureEngine
import com.mylo.vision.a4.capture.PageSignature
import com.mylo.vision.a4.detection.A4PageDetector
import com.mylo.vision.a4.detection.A4SourceKind
import com.mylo.vision.a4.model.ContractScannerState
import com.mylo.vision.a4.model.PageQualityIssue
import com.mylo.vision.a4.model.ScanHint
import com.mylo.vision.capture.AutoCaptureEngine
import com.mylo.vision.image.LumaSource
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.QualityIssue
import com.mylo.vision.model.ScanFeedback
import com.mylo.vision.model.ScannerState
import com.mylo.vision.pipeline.DocumentDetector
import com.mylo.vision.pipeline.SourceKind
import kotlin.time.TimeSource

/**
 * Live-frame analyzer for one capture step (e.g. "NID front", "contract page"). Feed it the frames of
 * your own camera; it detects the document, tracks stability and quality, and says when to capture.
 *
 * Usage with CameraX (`ImageAnalysis`, `STRATEGY_KEEP_ONLY_LATEST`, YUV_420_888):
 * ```
 * val y = image.planes[0]
 * val state = analyzer.analyze(LumaFrame(image.width, image.height, yBytes, y.rowStride, image.imageInfo.rotationDegrees))
 * if (state.shouldCapture) takePicture()   // then analyzer.onCaptureHandled(accepted)
 * ```
 * iOS: the Y plane of an NV12 `CVPixelBuffer` with `rotationDegrees = 90` for a portrait UI.
 *
 * Not thread-safe: use it from one analysis thread. Create one per step (cheap).
 */
public class LiveDocumentAnalyzer internal constructor(
    public val kind: DocumentKind,
    private val nid: Pair<DocumentDetector, AutoCaptureEngine>?,
    private val a4: Pair<A4PageDetector, A4AutoCaptureEngine>?,
    private val warper: com.mylo.vision.cv.PerspectiveWarper,
) {
    private var lastSignature: FloatArray? = null
    private var capturedSignature: FloatArray? = null

    init {
        nid?.second?.start()
        a4?.second?.start()
    }

    public fun analyze(frame: LumaSource): LiveDocumentState {
        val t0 = TimeSource.Monotonic.markNow()
        return if (nid != null) analyzeNid(frame, t0) else analyzeA4(frame, t0)
    }

    /**
     * Call after a capture triggered by [LiveDocumentState.shouldCapture] (or a manual shutter) was
     * handled. [accepted] = the image was kept. For A4 pages an accepted capture arms the duplicate
     * guard: the same page stays in view without being captured again until a different page appears.
     */
    public fun onCaptureHandled(accepted: Boolean) {
        nid?.second?.start()
        a4?.second?.let { e ->
            if (accepted) { e.onProcessing(); e.onPageCaptured(capturedSignature ?: lastSignature) } else e.onCaptureFailed(retryable = true)
        }
        capturedSignature = null
    }

    /** Back to searching; forgets the duplicate guard. */
    public fun reset() {
        nid?.second?.start()
        a4?.second?.restart(keepDuplicateGuard = false)
        lastSignature = null; capturedSignature = null
    }

    private fun ms(t0: TimeSource.Monotonic.ValueTimeMark) = t0.elapsedNow().inWholeMicroseconds / 1000.0

    private fun analyzeNid(frame: LumaSource, t0: TimeSource.Monotonic.ValueTimeMark): LiveDocumentState {
        val (detector, engine) = nid!!
        val d = detector.detect(frame, SourceKind.LIVE_FRAME).result
        val decision = engine.onFrame(d)
        val s = decision.status
        val hint = when (s.feedback) {
            ScanFeedback.POINT_AT_ID, ScanFeedback.FAILED -> DocumentHint.POINT_AT_DOCUMENT
            ScanFeedback.MOVE_CLOSER -> DocumentHint.MOVE_CLOSER
            ScanFeedback.MOVE_INTO_FRAME -> DocumentHint.SHOW_WHOLE_DOCUMENT
            ScanFeedback.HOLD_STILL -> DocumentHint.HOLD_STILL
            ScanFeedback.TOO_BLURRY -> DocumentHint.IMPROVE_FOCUS
            ScanFeedback.TOO_DARK -> DocumentHint.MORE_LIGHT
            ScanFeedback.TOO_BRIGHT -> DocumentHint.LESS_LIGHT
            ScanFeedback.REDUCE_GLARE -> DocumentHint.AVOID_GLARE
            ScanFeedback.WRONG_SIDE -> DocumentHint.WRONG_SIDE
            ScanFeedback.TOO_SHAKY -> DocumentHint.HOLD_STEADY
            ScanFeedback.SCREEN_DETECTED -> DocumentHint.SCREEN_DETECTED
            ScanFeedback.CAPTURING, ScanFeedback.PROCESSING, ScanFeedback.DONE -> DocumentHint.READY
            ScanFeedback.NONE -> DocumentHint.NONE
        }
        val ready = s.state == ScannerState.READY_TO_CAPTURE || s.state == ScannerState.CAPTURING
        if (d == null) return LiveDocumentState.nothing(kind, frame.uprightWidth, frame.uprightHeight, hint, ms(t0))
        return LiveDocumentState(
            kind = kind, isDetected = true, isComplete = d.isComplete, corners = d.corners, boundingBox = d.boundingBox,
            frameWidth = d.frameWidth, frameHeight = d.frameHeight, confidence = d.confidence, side = d.side, hint = hint,
            qualityProblems = d.quality?.issues?.map(::problem)?.toSet().orEmpty(),
            stabilityProgress = s.stabilityProgress, isReadyToCapture = ready, shouldCapture = decision.triggerCapture, analysisMs = ms(t0),
        )
    }

    private fun analyzeA4(frame: LumaSource, t0: TimeSource.Monotonic.ValueTimeMark): LiveDocumentState {
        val (detector, engine) = a4!!
        val outcome = detector.detect(frame, A4SourceKind.LIVE_FRAME)
        val r = outcome.result
        val sig = if (r != null && outcome.quadPx != null) PageSignature.compute(frame, outcome.quadPx!!, warper) else null
        lastSignature = sig
        val decision = engine.onFrame(r, sig)
        if (decision.triggerCapture) capturedSignature = sig
        val hint = when (decision.hint) {
            ScanHint.NONE -> DocumentHint.NONE
            ScanHint.POINT_AT_PAGE, ScanHint.MAX_PAGES_REACHED -> DocumentHint.POINT_AT_DOCUMENT
            ScanHint.MOVE_CLOSER -> DocumentHint.MOVE_CLOSER
            ScanHint.SHOW_WHOLE_PAGE -> DocumentHint.SHOW_WHOLE_DOCUMENT
            ScanHint.HOLD_STILL -> if (decision.state == ContractScannerState.READY_TO_CAPTURE) DocumentHint.READY else DocumentHint.HOLD_STILL
            ScanHint.IMPROVE_FOCUS -> DocumentHint.IMPROVE_FOCUS
            ScanHint.MORE_LIGHT -> DocumentHint.MORE_LIGHT
            ScanHint.LESS_LIGHT -> DocumentHint.LESS_LIGHT
            ScanHint.AVOID_GLARE -> DocumentHint.AVOID_GLARE
            ScanHint.AVOID_SHADOW -> DocumentHint.AVOID_SHADOW
            ScanHint.NEXT_PAGE -> DocumentHint.NEXT_PAGE
            // Guided contract sequences only (not used here).
            ScanHint.WRONG_DOCUMENT -> DocumentHint.POINT_AT_DOCUMENT
            ScanHint.ALL_DOCUMENTS_CAPTURED -> DocumentHint.NONE
        }
        val ready = decision.state == ContractScannerState.READY_TO_CAPTURE || decision.state == ContractScannerState.CAPTURING
        if (r == null) return LiveDocumentState.nothing(kind, frame.uprightWidth, frame.uprightHeight, hint, ms(t0))
        return LiveDocumentState(
            kind = kind, isDetected = true, isComplete = r.isComplete, corners = r.corners, boundingBox = r.boundingBox,
            frameWidth = r.frameWidth, frameHeight = r.frameHeight, confidence = r.confidence, side = DocumentSide.UNKNOWN, hint = hint,
            qualityProblems = r.quality?.issues?.map(::problem)?.toSet().orEmpty(),
            stabilityProgress = decision.stabilityProgress, isReadyToCapture = ready, shouldCapture = decision.triggerCapture,
            analysisMs = ms(t0), a4 = r,
        )
    }

    internal companion object {
        fun problem(i: QualityIssue): QualityProblem = when (i) {
            QualityIssue.BLURRY -> QualityProblem.BLURRY
            QualityIssue.TOO_DARK -> QualityProblem.TOO_DARK
            QualityIssue.TOO_BRIGHT -> QualityProblem.TOO_BRIGHT
            QualityIssue.LOW_CONTRAST -> QualityProblem.LOW_CONTRAST
            QualityIssue.GLARE -> QualityProblem.GLARE
            QualityIssue.UNEVEN_LIGHTING -> QualityProblem.UNEVEN_LIGHTING
            QualityIssue.INCOMPLETE -> QualityProblem.INCOMPLETE
            QualityIssue.LOW_RESOLUTION -> QualityProblem.LOW_RESOLUTION
            QualityIssue.SCREEN -> QualityProblem.SCREEN
        }

        fun problem(i: PageQualityIssue): QualityProblem = when (i) {
            PageQualityIssue.BLURRY -> QualityProblem.BLURRY
            PageQualityIssue.TOO_DARK -> QualityProblem.TOO_DARK
            PageQualityIssue.TOO_BRIGHT -> QualityProblem.TOO_BRIGHT
            PageQualityIssue.LOW_CONTRAST -> QualityProblem.LOW_CONTRAST
            PageQualityIssue.GLARE -> QualityProblem.GLARE
            PageQualityIssue.SHADOW -> QualityProblem.SHADOW
            PageQualityIssue.INCOMPLETE -> QualityProblem.INCOMPLETE
            PageQualityIssue.LOW_RESOLUTION -> QualityProblem.LOW_RESOLUTION
        }
    }
}

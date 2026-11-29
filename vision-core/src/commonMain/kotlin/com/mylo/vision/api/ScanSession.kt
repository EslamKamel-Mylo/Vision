package com.mylo.vision.api

import com.mylo.vision.capture.AutoCaptureEngine
import com.mylo.vision.capture.FrameConditions
import com.mylo.vision.capture.FrameMonitor
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.LumaSource
import com.mylo.vision.image.RgbImage
import com.mylo.vision.model.DocumentDetectionResult
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.ScanError
import com.mylo.vision.model.ScanResult
import com.mylo.vision.model.ScannerState
import com.mylo.vision.model.ScannerStatus
import com.mylo.vision.pipeline.SourceKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.TimeSource

/** Timing of one analysed live frame (for HUDs / benchmarks). */
public data class FrameStats(val analysisMs: Double, val analysisWidth: Int, val analysisHeight: Int, val candidates: Int)

/**
 * A live scan: feed camera frames with [analyzeFrame]; when the auto-capture conditions are met
 * the session emits on [captureRequests]. The camera layer then takes a high-resolution still and
 * calls [onCaptured] (or [onCaptureFailed]); the session processes it and emits on [results].
 *
 * Threading: [analyzeFrame] is synchronous and meant to be called from the camera's analysis
 * thread (combine with a keep-only-latest backpressure strategy so frames never queue up).
 * Frames arriving while another frame is analysed, or while capturing/processing, are dropped.
 */
public class ScanSession internal constructor(
    private val scanner: EgyptianIdScanner,
    private val scope: CoroutineScope,
    private val requiredSide: DocumentSide?,
) {
    private val config = scanner.config
    private val time = TimeSource.Monotonic
    private val epoch = time.markNow()
    private val engine = AutoCaptureEngine(config.autoCapture, config.detection, requiredSide) { epoch.elapsedNow().inWholeMilliseconds }
    private val liveDetector = scanner.newDetector()
    private val frameMonitor = FrameMonitor(config.quality.darkFrameLuma, config.quality.shakeThreshold)
    private val lock = Mutex()
    private var fallbackFrame: GrayImage? = null
    private var processingJob: Job? = null
    private var frameIndex = 0L
    private var lastQuality: com.mylo.vision.model.DocumentQuality? = null
    private var closed = false

    private val _status = MutableStateFlow(ScannerStatus(ScannerState.INITIALIZING))
    public val status: StateFlow<ScannerStatus> = _status.asStateFlow()

    private val _detections = MutableSharedFlow<DocumentDetectionResult?>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Every analysed frame's detection (null when nothing found). Conflated: slow collectors skip frames. */
    public val detections: SharedFlow<DocumentDetectionResult?> = _detections.asSharedFlow()

    private val _results = MutableSharedFlow<ScanResult>(replay = 1, extraBufferCapacity = 2)
    public val results: SharedFlow<ScanResult> = _results.asSharedFlow()

    private val _captureRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Emits once per document when a high-resolution capture should be taken. */
    public val captureRequests: SharedFlow<Unit> = _captureRequests.asSharedFlow()

    private val _frameStats = MutableStateFlow<FrameStats?>(null)
    public val frameStats: StateFlow<FrameStats?> = _frameStats.asStateFlow()

    private val _frameConditions = MutableStateFlow(FrameConditions.UNKNOWN)
    /** Darkness / camera shake of the latest analysed frame (also reflected in [status] feedback). */
    public val frameConditions: StateFlow<FrameConditions> = _frameConditions.asStateFlow()

    public fun start() {
        if (!lock.tryLock()) return
        try {
            engine.start(); _status.value = engine.status
        } finally { lock.unlock() }
    }

    /**
     * Analyses one frame. Returns the detection, or null if dropped/nothing found.
     * The [frame] buffer is not retained after this call returns (except an upright copy kept as
     * capture fallback when a capture is triggered).
     */
    public fun analyzeFrame(frame: LumaSource): DocumentDetectionResult? {
        if (closed || !lock.tryLock()) return null
        try {
            if (engine.status.state in IGNORED) return null
            // The quality check (~20% of a frame) only matters close to capture; otherwise run it on
            // every n-th frame and reuse the last result so hints (glare, dark...) stay current.
            frameIndex++
            val interval = config.detection.liveQualityInterval.coerceAtLeast(1)
            // A screen suspicion is re-measured on the next frame, so the hint needs two real measurements.
            val screenSuspected = lastQuality?.issues?.contains(com.mylo.vision.model.QualityIssue.SCREEN) == true
            val needQuality = engine.status.stabilityProgress >= 0.4f || frameIndex % interval == 0L || lastQuality == null || screenSuspected
            val out = liveDetector.detect(frame, SourceKind.LIVE_FRAME, evaluateQuality = needQuality)
            _frameStats.value = FrameStats(out.elapsedMs, out.analysisWidth, out.analysisHeight, out.candidatesEvaluated)
            val result = out.result?.let { r ->
                if (r.quality != null) { lastQuality = r.quality; r }
                else r.copy(quality = lastQuality?.let { q -> q.copy(completenessScore = if (r.isComplete) q.completenessScore else 0f) })
            }
            if (result == null) lastQuality = null
            val conditions = liveDetector.lastAnalysisImage
                ?.let { frameMonitor.update(it, epoch.elapsedNow().inWholeMilliseconds) } ?: FrameConditions.UNKNOWN
            _frameConditions.value = conditions
            val decision = engine.onFrame(result, conditions)
            _detections.tryEmit(result)
            _status.value = decision.status
            if (decision.triggerCapture) {
                if (config.autoCapture.fallbackToAnalysisFrame) fallbackFrame = ImageOps.downscale(frame, 1)
                _captureRequests.tryEmit(Unit)
            }
            return result
        } finally {
            lock.unlock()
        }
    }

    /** Manual capture trigger (optional shutter button). */
    public fun requestCapture(): Boolean {
        if (closed || !lock.tryLock()) return false
        try {
            if (!engine.requestManualCapture()) return false
            _status.value = engine.status
        } finally { lock.unlock() }
        _captureRequests.tryEmit(Unit)
        return true
    }

    /** Delivers the encoded high-resolution capture (JPEG from the camera). */
    public fun onCaptured(imageBytes: ByteArray) {
        launchProcessing { scanner.processImageBlocking(imageBytes, requiredSide) }
    }

    /** Delivers the decoded, upright high-resolution capture. */
    public fun onCaptured(image: RgbImage) {
        launchProcessing { scanner.processImage(image, requiredSide) }
    }

    /** The camera could not take a still: fall back to the last analysis frame when allowed. */
    public fun onCaptureFailed(reason: String) {
        val fallback = fallbackFrame
        if (fallback != null && config.autoCapture.fallbackToAnalysisFrame) {
            launchProcessing { scanner.processImage(grayToRgb(fallback), requiredSide) }
        } else {
            scope.launch { lock.withLock { _status.value = engine.onFailure(ScanError.CaptureFailed(reason), retryable = true) } }
        }
    }

    /** Starts over (after SUCCESS/ERROR or to scan the other side). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    public fun restart() {
        processingJob?.cancel()
        scope.launch {
            lock.withLock {
                fallbackFrame = null
                frameMonitor.reset()
                engine.reset(); _status.value = engine.status
                _results.resetReplayCache()
            }
        }
    }

    /** Releases buffers. The session cannot be used afterwards. */
    public fun close() {
        closed = true
        processingJob?.cancel()
        fallbackFrame?.data?.fill(0)
        fallbackFrame = null
    }

    private fun launchProcessing(block: () -> ScanResult) {
        processingJob = scope.launch(Dispatchers.Default) {
            lock.withLock { _status.value = engine.onProcessing() }
            val result = try {
                block()
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                ScanResult.Failure(ScanError.Internal(t.message ?: "processing failed"))
            }
            lock.withLock {
                when (result) {
                    is ScanResult.Success -> _status.value = engine.onSuccess(result.detection)
                    is ScanResult.Failure -> _status.value = engine.onFailure(result.error, retryable = isRetryable(result.error))
                }
                fallbackFrame?.data?.fill(0)
                fallbackFrame = null
            }
            _results.emit(result)
        }
    }

    private fun isRetryable(e: ScanError): Boolean = when (e) {
        is ScanError.LowQuality, ScanError.NoDocumentFound, ScanError.DocumentIncomplete, ScanError.WrongSide, is ScanError.CaptureFailed -> true
        else -> false
    }

    private fun grayToRgb(g: GrayImage): RgbImage {
        val px = IntArray(g.width * g.height)
        for (i in px.indices) { val v = g.data[i].toInt() and 0xFF; px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
        return RgbImage(g.width, g.height, px)
    }

    private companion object {
        val IGNORED = setOf(ScannerState.CAPTURING, ScannerState.PROCESSING, ScannerState.SUCCESS, ScannerState.ERROR)
    }
}

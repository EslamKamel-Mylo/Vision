package com.mylo.vision.a4.api

import com.mylo.vision.a4.capture.A4AutoCaptureEngine
import com.mylo.vision.a4.capture.CaptureDecision
import com.mylo.vision.a4.capture.PageSignature
import com.mylo.vision.a4.detection.A4PageDetector
import com.mylo.vision.a4.detection.A4SourceKind
import com.mylo.vision.a4.model.A4DetectionResult
import com.mylo.vision.a4.model.ContractScannerError
import com.mylo.vision.a4.model.ContractScannerState
import com.mylo.vision.a4.model.ContractScannerStatus
import com.mylo.vision.a4.model.PageQuality
import com.mylo.vision.a4.model.ScanHint
import com.mylo.vision.a4.model.ScannedContract
import com.mylo.vision.a4.model.ScannedPage
import com.mylo.vision.a4.pdf.PdfExportConfig
import com.mylo.vision.a4.pdf.PdfExportResult
import com.mylo.vision.a4.pdf.PdfExporter
import com.mylo.vision.a4.processing.A4CropError
import com.mylo.vision.a4.processing.A4PageProcessor
import com.mylo.vision.a4.processing.PageOutputConfig
import com.mylo.vision.a4.processing.PageProcessingResult
import com.mylo.vision.a4.session.ContractSession
import com.mylo.vision.cv.VisionBackend
import com.mylo.vision.image.ImageCodec
import com.mylo.vision.image.LumaSource
import com.mylo.vision.image.platformImageCodec
import com.mylo.vision.a4.storage.FileIo
import com.mylo.vision.a4.storage.platformFileIo
import kotlinx.coroutines.CoroutineDispatcher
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
import kotlinx.coroutines.withContext
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.TimeSource

/** Default implementation; create it with [A4ContractScanner.create]. */
@OptIn(ExperimentalAtomicApi::class)
public class DefaultA4ContractScanner(
    override val config: A4ContractScannerConfig,
    private val scope: CoroutineScope,
    private val backend: VisionBackend,
    private val codec: ImageCodec = platformImageCodec(),
    private val io: FileIo = platformFileIo(),
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
    clock: (() -> Long)? = null,
) : A4ContractScanner {
    private val epoch = TimeSource.Monotonic.markNow()
    private val now: () -> Long = clock ?: { epoch.elapsedNow().inWholeMilliseconds }
    private val maxPages = if (config.allowMultiplePages) config.maxPages else 1

    private val engine = A4AutoCaptureEngine(config.autoCaptureSettings, config.autoCapture, now)
    private val engineLock = SpinLock()
    private val analyzing = AtomicBoolean(false)
    private val liveDetector = A4PageDetector(config.crop.detection, backend)
    private val processor = A4PageProcessor(
        crop = config.crop,
        output = PageOutputConfig(
            format = config.outputFormat, quality = config.outputQuality, mode = config.outputMode,
            maxLongSide = config.maxOutputLongSide, enhancement = config.enhancement, keepOriginalImage = config.keepOriginalImage,
        ),
        manualFallbackToFullImage = config.manualCaptureFallbackToFullImage,
        recheckQualityOnCapture = config.recheckQualityOnCapture,
        backend = backend, codec = codec,
    )
    private val pdf = PdfExporter(codec, io)

    private var session = newSession()
    /** Tail of the background processing chain (captures are processed one at a time, in order). */
    private var processingJob: Job? = null
    /** Parent of every background page job, so cancel/close stops all of them, not only the tail. */
    private val processingParent = kotlinx.coroutines.SupervisorJob()
    private val _pending = MutableStateFlow(0)
    override val pendingPages: StateFlow<Int> = _pending.asStateFlow()
    private fun fullIncludingPending(): Boolean = session.pageCount + _pending.value >= maxPages
    private var pendingManual = false
    private var captureHint: A4DetectionResult? = null
    private var captureSignature: FloatArray? = null
    private var lastQuality: PageQuality? = null
    private var frameIndex = 0L
    private var dropped = 0L
    private var avgMs = 0.0
    private val fpsWindow = ArrayDeque<Long>()
    private var closed = false

    private val _status = MutableStateFlow(ContractScannerStatus(ContractScannerState.INITIALIZING))
    override val status: StateFlow<ContractScannerStatus> = _status.asStateFlow()
    private val _state = MutableStateFlow(ContractScannerState.INITIALIZING)
    override val state: StateFlow<ContractScannerState> = _state.asStateFlow()
    private val _detection = MutableStateFlow<A4DetectionResult?>(null)
    override val detection: StateFlow<A4DetectionResult?> = _detection.asStateFlow()
    private val _pages = MutableStateFlow<List<ScannedPage>>(emptyList())
    override val pages: StateFlow<List<ScannedPage>> = _pages.asStateFlow()
    private val _captureRequests = MutableSharedFlow<CaptureRequest>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val captureRequests: SharedFlow<CaptureRequest> = _captureRequests.asSharedFlow()
    private val _events = MutableSharedFlow<A4ScannerEvent>(extraBufferCapacity = 16)
    override val events: SharedFlow<A4ScannerEvent> = _events.asSharedFlow()
    private val _frameStats = MutableStateFlow<A4FrameStats?>(null)
    override val frameStats: StateFlow<A4FrameStats?> = _frameStats.asStateFlow()
    private val _retake = MutableStateFlow<String?>(null)
    override val retakeTarget: StateFlow<String?> = _retake.asStateFlow()

    override val pageCount: Int get() = session.pageCount

    private fun newSession(): ContractSession = ContractSession(maxPages, config.storage, now, io = io)

    private var pagesJob: Job = mirrorPages()
    private fun mirrorPages(): Job = scope.launch { session.pages.collect { _pages.value = it; engineLock.withLock { engine.setBlocked(fullIncludingPending() && _retake.value == null) } } }

    override fun startScanning() {
        if (closed) return
        engineLock.withLock {
            engine.setBlocked(session.isFull && _retake.value == null)
            if (engine.state == ContractScannerState.INITIALIZING || engine.state == ContractScannerState.ERROR) engine.start()
            publish(engine.current)
        }
    }

    override fun stopScanning() {
        engineLock.withLock { engine.stop(); publish(engine.current) }
        _detection.value = null
    }

    override fun captureManually(): Boolean {
        if (closed || !config.allowManualCapture || !session.isOpen) return false
        val ok = engineLock.withLock {
            if (engine.state == ContractScannerState.INITIALIZING) engine.start()
            engine.requestManualCapture().also { if (it) publish(CaptureDecision(ContractScannerState.CAPTURING, ScanHint.HOLD_STILL, 1f)) }
        }
        if (!ok) return false
        pendingManual = true
        captureHint = _detection.value
        captureSignature = null
        _captureRequests.tryEmit(CaptureRequest(manual = true))
        return true
    }

    override fun analyzeFrame(frame: LumaSource): A4DetectionResult? {
        if (closed) return null
        if (!analyzing.compareAndSet(false, true)) { dropped++; return null }
        try {
            val st = engine.state
            if (st == ContractScannerState.INITIALIZING || st == ContractScannerState.CAPTURING || st == ContractScannerState.PROCESSING || st == ContractScannerState.ERROR) return null
            val t0 = TimeSource.Monotonic.markNow()
            frameIndex++
            // Quality (one rectification + metrics) only near capture or every Nth frame; reused otherwise.
            val nearCapture = engine.current.stabilityProgress >= 0.25f
            val needQuality = nearCapture || lastQuality == null || frameIndex % config.liveQualityEveryNthFrame == 0L
            val detector = liveDetector
            val outcome = detector.detect(frame, A4SourceKind.LIVE_FRAME, evaluateQuality = needQuality)
            var result = outcome.result
            if (result != null) {
                if (result.quality != null) lastQuality = result.quality
                else result = result.copy(quality = lastQuality?.let { q -> if (result!!.isComplete) q else q.copy(completenessScore = 0f, isAcceptable = false) })
            } else lastQuality = null
            val signature = if (result != null && outcome.quadPx != null) PageSignature.compute(frame, outcome.quadPx, backend.warper) else null
            val decision = engineLock.withLock { engine.onFrame(result, signature).also { publish(it) } }
            _detection.value = result
            val ms = t0.elapsedNow().inWholeMicroseconds / 1000.0
            updateStats(ms, outcome.analysisWidth, outcome.analysisHeight)
            if (decision.triggerCapture) {
                pendingManual = false
                captureHint = result
                captureSignature = signature
                engineLock.withLock { publish(CaptureDecision(ContractScannerState.CAPTURING, ScanHint.HOLD_STILL, 1f)) }
                _captureRequests.tryEmit(CaptureRequest(manual = false))
            }
            return result
        } finally {
            analyzing.store(false)
        }
    }

    override fun onCaptured(imageBytes: ByteArray) {
        if (closed) return
        val manual = pendingManual
        val hint = captureHint
        val signature = captureSignature
        val target = _retake.value
        val currentSession = session
        _retake.value = null
        _pending.value += 1
        // Resume scanning now: the page is processed in the background. The duplicate guard is armed
        // with the live signature so the page still in view is not captured again meanwhile.
        engineLock.withLock {
            engine.onPageCaptured(signature)
            engine.setBlocked(fullIncludingPending())
            publish(engine.current)
        }
        val previous = processingJob
        processingJob = scope.launch(processingParent) {
            previous?.join()
            val result = try {
                withContext(workDispatcher) {
                    try { processor.process(imageBytes, hint, manual) } finally { imageBytes.fill(0) }
                }
            } finally {
                _pending.value -= 1
            }
            when (result) {
                is PageProcessingResult.Success -> {
                    val added = try {
                        if (target != null && currentSession.getPage(target) != null) currentSession.replacePage(target, result.page)
                        else currentSession.addPage(result.page)
                    } catch (t: Throwable) {
                        backgroundFailure(ContractScannerError.StorageFailed(t.message ?: "unknown"), target)
                        return@launch
                    }
                    engineLock.withLock { engine.setBlocked(fullIncludingPending()); publish(engine.current) }
                    _events.tryEmit(A4ScannerEvent.PageCaptured(added, target, result.timings))
                }
                is PageProcessingResult.Failure -> backgroundFailure(ContractScannerError.ProcessingFailed(describe(result.error)), target)
            }
        }
    }

    /** A capture already left behind failed: tell the user, allow re-capturing that page, restore a retake. */
    private fun backgroundFailure(error: ContractScannerError, retakeTarget: String?) {
        if (retakeTarget != null && session.getPage(retakeTarget) != null && _retake.value == null) _retake.value = retakeTarget
        engineLock.withLock {
            engine.forgetCapturedPage()
            engine.setBlocked(fullIncludingPending() && _retake.value == null)
            publish(engine.current, error)
        }
        _events.tryEmit(A4ScannerEvent.CaptureRejected(error))
    }

    override fun onCaptureFailed(reason: String) {
        fail(ContractScannerError.CaptureFailed(reason), retryable = true)
    }

    private fun fail(error: ContractScannerError, retryable: Boolean) {
        engineLock.withLock {
            engine.onCaptureFailed(retryable)
            publish(engine.current, error)
        }
        _events.tryEmit(A4ScannerEvent.CaptureRejected(error))
    }

    override fun retakePage(pageId: String) {
        require(session.getPage(pageId) != null) { "Unknown page $pageId" }
        _retake.value = pageId
        engineLock.withLock {
            engine.setBlocked(false)
            // The page being retaken may still be under the camera: do not treat it as a duplicate.
            engine.restart(keepDuplicateGuard = false)
            publish(engine.current)
        }
    }

    override fun cancelRetake() {
        _retake.value = null
        engineLock.withLock { engine.setBlocked(session.isFull) }
    }

    override fun removePage(pageId: String) {
        session.removePage(pageId)
        if (_retake.value == pageId) _retake.value = null
    }

    override fun reorderPages(pageIds: List<String>): Unit = session.reorderPages(pageIds)
    override fun movePage(pageId: String, toIndex: Int): Unit = session.movePage(pageId, toIndex)

    override suspend fun rotatePage(pageId: String, degrees: Int) {
        val page = session.getPage(pageId) ?: throw NoSuchElementException("Unknown page $pageId")
        if (((degrees % 360) + 360) % 360 == 0) return
        val rotated = withContext(workDispatcher) { processor.rotate(page.image, page.format, degrees) }
        val orientation = if (rotated.height >= rotated.width) com.mylo.vision.a4.model.PageOrientation.PORTRAIT else com.mylo.vision.a4.model.PageOrientation.LANDSCAPE
        session.updatePageImage(pageId, rotated.image, rotated.width, rotated.height, orientation, rotated.thumbnail, rotateBounds(page.pageBounds, page.width, page.height, degrees))
    }

    override fun getPages(): List<ScannedPage> = session.getPages()

    /** The page rectangle after rotating a w x h image clockwise by [degrees] (multiple of 90). */
    private fun rotateBounds(r: com.mylo.vision.model.Rect, w: Int, h: Int, degrees: Int): com.mylo.vision.model.Rect =
        when (((degrees % 360) + 360) % 360) {
            90 -> com.mylo.vision.model.Rect(h - r.bottom, r.left, h - r.top, r.right)
            180 -> com.mylo.vision.model.Rect(w - r.right, h - r.bottom, w - r.left, h - r.top)
            270 -> com.mylo.vision.model.Rect(r.top, w - r.right, r.bottom, w - r.left)
            else -> r
        }

    override suspend fun completeContract(): ScannedContract {
        processingJob?.join() // the chain: waits for every pending page
        stopScanning()
        val contract = session.complete()
        _events.tryEmit(A4ScannerEvent.ContractCompleted(contract))
        return contract
    }

    override fun cancelSession() {
        processingParent.children.forEach { it.cancel() }
        processingJob = null
        _pending.value = 0
        stopScanning()
        session.cancel()
        _retake.value = null
        _events.tryEmit(A4ScannerEvent.SessionCancelled)
    }

    override fun newContract() {
        if (session.isOpen) session.cancel()
        pagesJob.cancel()
        session = newSession()
        pagesJob = mirrorPages()
        _pages.value = emptyList()
        _retake.value = null
        engineLock.withLock { engine.setBlocked(false); engine.restart(keepDuplicateGuard = false); engine.stop(); publish(engine.current) }
    }

    override suspend fun exportPdf(contract: ScannedContract, config: PdfExportConfig): PdfExportResult =
        withContext(workDispatcher) { pdf.export(contract.pages, config) }

    override fun close() {
        if (closed) return
        closed = true
        processingParent.cancel()
        pagesJob.cancel()
        if (session.isOpen) session.cancel()
        engineLock.withLock { engine.stop() }
        _detection.value = null
    }

    private fun publish(d: CaptureDecision, error: ContractScannerError? = null) {
        val s = ContractScannerStatus(d.state, d.hint, d.stabilityProgress, session.pageCount, error)
        _status.value = s
        _state.value = d.state
    }

    private fun updateStats(ms: Double, w: Int, h: Int) {
        avgMs = if (avgMs == 0.0) ms else avgMs * 0.9 + ms * 0.1
        val t = now()
        fpsWindow.addLast(t)
        while (fpsWindow.isNotEmpty() && t - fpsWindow.first() > 2000) fpsWindow.removeFirst()
        val span = (t - fpsWindow.first()).coerceAtLeast(1)
        val fps = if (fpsWindow.size < 2) 0.0 else (fpsWindow.size - 1) * 1000.0 / span
        _frameStats.value = A4FrameStats(ms, avgMs, fps, w, h, frameIndex, dropped)
    }

    private fun describe(e: A4CropError): String = when (e) {
        A4CropError.DecodeFailed -> "image could not be decoded"
        A4CropError.NoPageFound -> "no A4 page found in the capture"
        A4CropError.PageIncomplete -> "page is not fully inside the photo"
        is A4CropError.LowResolution -> "page too small (${e.pageLongSidePx}px, need ${e.requiredPx}px): move closer"
        is A4CropError.LowQuality -> "quality issues ${e.quality.issues}"
        is A4CropError.InvalidOutput -> e.reason
    }
}

/** Tiny spin lock for the engine's microsecond-long critical sections (no blocking primitives in common code). */
@OptIn(ExperimentalAtomicApi::class)
internal class SpinLock {
    private val flag = AtomicBoolean(false)
    inline fun <T> withLock(block: () -> T): T {
        while (!flag.compareAndSet(false, true)) { /* spin: held for microseconds */ }
        try { return block() } finally { flag.store(false) }
    }
}

package com.mylo.vision.nid

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.api.ScanSession
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.LumaSource
import com.mylo.vision.image.RgbImage
import com.mylo.vision.model.DocumentDetectionResult
import com.mylo.vision.model.DocumentQuality
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.OutputFormat
import com.mylo.vision.model.QualityIssue
import com.mylo.vision.model.Rect
import com.mylo.vision.model.ScanError
import com.mylo.vision.model.ScanFeedback
import com.mylo.vision.model.ScanResult
import com.mylo.vision.model.ScannerState
import com.mylo.vision.model.ScannerStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile
import kotlin.time.TimeSource

/** Platform camera behind [NationalIdCameraView]. */
internal interface NidCameraDriver {
    /** Takes a full-resolution still and returns the encoded bytes (JPEG/HEIC with orientation). Throws on failure. */
    suspend fun takePhoto(): ByteArray
    fun setTorch(on: Boolean)
}

/** Receives everything [NationalIdCameraView] reports; set by the view, called on the main thread. */
internal class NidCaptureListener(
    val onDocumentDetected: (Boolean) -> Unit,
    val onCaptureStarted: () -> Unit,
    val onCaptured: (NationalIdCapture) -> Unit,
    val onCaptureFailed: (NationalIdCaptureResult.Failure) -> Unit,
)

/**
 * Drives one [NationalIdCameraView]: live analysis (the same [ScanSession] engine as the SDK's sample
 * scanner), the shutter, auto-capture and the torch. Create with [rememberNationalIdCaptureController].
 *
 * Every capture reports through the view's callbacks: `onCaptureStarted` → `onCaptured` /
 * `onCaptureFailed`. A shutter press ([capture]) calls `onCaptureStarted` at once and always ends in one
 * of the two; an auto-capture calls `onCaptureStarted` + `onCaptured` only once it succeeded (a still
 * rejected by the strict auto checks is dropped silently and scanning continues).
 */
@Stable
public class NationalIdCaptureController internal constructor(
    public val scanner: EgyptianIdScanner,
    lightweight: Boolean = false,
    /** AUTO mode: switch to lightweight at runtime when frames are slow. */
    private val adaptive: Boolean = false,
) {
    private var lightweightState by mutableStateOf(lightweight)

    /**
     * True when the live check runs in [NationalIdPerformanceMode.LIGHTWEIGHT]: chosen explicitly, by
     * [NationalIdPerformanceMode.AUTO] on a low-end device / in battery saver, or switched to at runtime
     * because frames were slow (observable from Compose).
     */
    public val isLightweight: Boolean get() = lightweightState

    /** The camera stream size is chosen when the camera starts and does not follow a runtime switch. */
    internal val startedLightweight: Boolean = lightweight
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val captureLock = Mutex()

    // Written on the main thread, read on the camera's analysis thread.
    @Volatile private var session: ScanSession? = null
    @Volatile private var active: Boolean = true
    @Volatile private var closed = false

    // Frame pacing (analysis thread only, except the volatile fields).
    @Volatile private var pacing = if (lightweight) LivePacing.LIGHTWEIGHT else LivePacing.STANDARD
    private val clock = TimeSource.Monotonic.markNow()
    @Volatile private var nextFrameAtNs = 0L
    // Adaptive mode: smoothed analysis time and how many frames it has seen.
    private var avgCostNs = 0.0
    private var costSamples = 0
    @Volatile private var switching = false

    private var side: NationalIdSide = NationalIdSide.FRONT
    private var options: NationalIdCaptureOptions = NationalIdCaptureOptions()
    private var sessionJob: Job? = null
    /** Status shown while a capture runs / after success (the session is paused then). */
    private var override: ScannerStatus? = null
    private var lastDetected = false
    internal var driver: NidCameraDriver? = null
    internal var listener: NidCaptureListener? = null

    private val liveScanners = HashMap<Pair<Boolean, Boolean>, EgyptianIdScanner>()
    private val captureScanners = HashMap<List<Any>, EgyptianIdScanner>()

    private val _status = MutableStateFlow(ScannerStatus(ScannerState.INITIALIZING))
    /** What the AR overlay shows: live detection, hint, stability, capture/success states. */
    public val status: StateFlow<ScannerStatus> = _status.asStateFlow()

    private val _isCapturing = MutableStateFlow(false)
    public val isCapturing: StateFlow<Boolean> = _isCapturing.asStateFlow()

    private val _torchAvailable = MutableStateFlow(false)
    public val torchAvailable: StateFlow<Boolean> = _torchAvailable.asStateFlow()

    private val _torchOn = MutableStateFlow(false)
    public val torchOn: StateFlow<Boolean> = _torchOn.asStateFlow()

    /**
     * Takes the photo now (the host screen's shutter button). `onCaptureStarted` is called immediately,
     * then `onCaptured` or `onCaptureFailed`.
     * @return false when no capture was started (camera not ready, or a capture is already running).
     */
    public fun capture(): Boolean {
        if (closed) return false
        if (driver == null) {
            listener?.onCaptureFailed?.invoke(NationalIdCaptureResult.Failure(NationalIdCaptureFailure.CAMERA_NOT_READY, "Camera is not ready"))
            return false
        }
        if (captureLock.isLocked) return false
        scope.launch { runCapture(automatic = false) }
        return true
    }

    public fun setTorch(on: Boolean) {
        if (!_torchAvailable.value) return
        driver?.setTorch(on)
        _torchOn.value = on
    }

    // ---- view / driver plumbing --------------------------------------------------------------

    internal fun configure(side: NationalIdSide, options: NationalIdCaptureOptions, active: Boolean) {
        if (closed) return
        val newSession = session == null || side != this.side || options.autoCapture != this.options.autoCapture
        val reactivated = active && !this.active
        this.side = side
        this.options = options
        this.active = active
        if (newSession) {
            startSession()
        } else if (reactivated && !captureLock.isLocked) {
            // Same step shown again (e.g. retake): scan from scratch.
            override = null
            session?.restart()
        }
        publish()
    }

    internal fun onCameraReady(driver: NidCameraDriver, torchAvailable: Boolean) {
        this.driver = driver
        _torchAvailable.value = torchAvailable
    }

    internal fun onCameraStopped() {
        driver = null
        _torchAvailable.value = false
        _torchOn.value = false
    }

    /**
     * Cheap check the camera makes *before* copying a frame: false while paused/capturing or until the
     * frame pacing allows the next analysis. Skipped frames cost nothing but the camera's own delivery.
     */
    internal fun wantsFrame(): Boolean =
        !closed && active && session != null && !captureLock.isLocked && clock.elapsedNow().inWholeNanoseconds >= nextFrameAtNs

    /**
     * Called on the camera's analysis thread (latest-frame strategy). Paces itself: after a frame that
     * took `t`, the next one is analysed no earlier than `max(minInterval, t × (1 + restRatio))` later,
     * so slow devices drop frames instead of saturating the CPU and starving the preview and UI.
     */
    internal fun onFrame(frame: LumaSource) {
        if (!wantsFrame()) return
        val start = clock.elapsedNow().inWholeNanoseconds
        try {
            session?.analyzeFrame(frame)
        } finally {
            val cost = clock.elapsedNow().inWholeNanoseconds - start
            val p = pacing
            nextFrameAtNs = start + maxOf(p.minIntervalNs, (cost * (1f + p.restRatio)).toLong())
            if (adaptive && p === LivePacing.STANDARD && !switching) watchSpeed(cost)
        }
    }

    /**
     * AUTO mode on a phone not flagged as low-end: after a warm-up, a smoothed analysis time ≥ 70 ms
     * (fewer than ~14 analysed frames a second) means this phone is slow in practice; switch the live
     * check to lightweight once (never back) so the card is captured sooner.
     */
    private fun watchSpeed(costNs: Long) {
        costSamples++
        if (costSamples <= WARMUP_FRAMES) return // JIT / first-frame allocations
        avgCostNs = if (costSamples == WARMUP_FRAMES + 1) costNs.toDouble() else avgCostNs * 0.85 + costNs * 0.15
        if (costSamples < WARMUP_FRAMES + MEASURED_FRAMES || avgCostNs < SLOW_FRAME_NS) return
        switching = true
        pacing = LivePacing.LIGHTWEIGHT
        scope.launch {
            lightweightState = true
            // Swap in the lighter session unless a capture is under way (it then applies to the next scan).
            if (!closed && !captureLock.isLocked) startSession()
        }
    }

    internal fun close() {
        closed = true
        sessionJob?.cancel()
        session?.close()
        session = null
        scope.cancel()
        driver = null
        listener = null
    }

    private fun startSession() {
        sessionJob?.cancel()
        session?.close()
        override = null
        val s = liveScanner(options.autoCapture).createSession(scope, side.documentSide)
        session = s
        sessionJob = scope.launch {
            launch { s.status.collect { publish() } }
            launch {
                s.captureRequests.collect {
                    if (active && override == null && options.autoCapture) runCapture(automatic = true) else s.restart()
                }
            }
        }
        s.start()
    }

    private fun publish() {
        val s = override ?: if (active) session?.status?.value ?: IDLE else IDLE
        _status.value = s
        val detected = s.detection != null
        if (detected != lastDetected) {
            lastDetected = detected
            listener?.onDocumentDetected?.invoke(detected)
        }
    }

    private fun show(s: ScannerStatus?) {
        override = s
        publish()
    }

    // ---- capture -----------------------------------------------------------------------------

    private suspend fun runCapture(automatic: Boolean) {
        if (!captureLock.tryLock()) return
        val listener = listener
        val side = side
        val options = options
        val session = session
        val detection = session?.status?.value?.detection
        var succeeded = false
        _isCapturing.value = true
        show(ScannerStatus(ScannerState.CAPTURING, ScanFeedback.CAPTURING, detection, 1f))
        try {
            if (!automatic) listener?.onCaptureStarted?.invoke()
            val result = takeAndProcess(side, options, automatic, detection)
            when (result) {
                null -> Unit // strict auto-capture rejected the still: keep scanning
                is NationalIdCaptureResult.Success -> {
                    show(ScannerStatus(ScannerState.SUCCESS, ScanFeedback.DONE, detection, 1f))
                    if (options.successAnimationMillis > 0) delay(options.successAnimationMillis)
                    succeeded = true
                    if (automatic) listener?.onCaptureStarted?.invoke()
                    listener?.onCaptured?.invoke(result.capture)
                }
                is NationalIdCaptureResult.Failure -> listener?.onCaptureFailed?.invoke(result)
            }
        } finally {
            _isCapturing.value = false
            if (!succeeded) {
                override = null
                if (this.session === session) session?.restart()
            }
            publish()
            captureLock.unlock()
        }
    }

    private suspend fun takeAndProcess(
        side: NationalIdSide,
        options: NationalIdCaptureOptions,
        automatic: Boolean,
        detection: DocumentDetectionResult?,
    ): NationalIdCaptureResult? {
        val driver = driver ?: return NationalIdCaptureResult.Failure(NationalIdCaptureFailure.CAMERA_NOT_READY, "Camera is not ready")
        val photo = try {
            driver.takePhoto()
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            return NationalIdCaptureResult.Failure(NationalIdCaptureFailure.CAMERA_ERROR, t.message ?: "Capture failed")
        }
        show(ScannerStatus(ScannerState.PROCESSING, ScanFeedback.PROCESSING, detection, 1f))
        val processed = try {
            withContext(Dispatchers.Default) { process(photo, side, options, strict = automatic) }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            NationalIdCaptureResult.Failure(NationalIdCaptureFailure.PROCESSING_FAILED, t.message ?: "Processing failed")
        } finally {
            photo.fill(0)
        }
        return processed
    }

    /**
     * One decode (≤ 2560 px), detection on the full-resolution still, perspective crop, one JPEG encode
     * — the same pipeline as the sample scanner. Re-encodes only if the result exceeds the byte budget.
     * Returns null when a strict (auto) capture is rejected.
     */
    private fun process(photo: ByteArray, side: NationalIdSide, options: NationalIdCaptureOptions, strict: Boolean): NationalIdCaptureResult? {
        val required = if (strict || options.rejectWrongSide) side.documentSide else null
        return when (val r = captureScanner(strict, options).processImageBlocking(photo, required)) {
            is ScanResult.Success -> {
                val doc = r.document
                val bytes = fitBudget(doc.image, options)
                if (bytes !== doc.image) doc.wipe()
                val capture = build(bytes, side, doc.side, true, doc.quality, doc.width, doc.cardBounds, automatic = strict)
                    ?: return NationalIdCaptureResult.Failure(NationalIdCaptureFailure.DECODE_FAILED, "Cropped image could not be decoded")
                NationalIdCaptureResult.Success(capture)
            }
            is ScanResult.Failure -> when {
                strict -> null
                r.error is ScanError.WrongSide ->
                    NationalIdCaptureResult.Failure(NationalIdCaptureFailure.WRONG_SIDE, r.error.message, r.detection?.side ?: DocumentSide.UNKNOWN)
                (r.error as? ScanError.LowQuality)?.quality?.issues?.contains(QualityIssue.SCREEN) == true ->
                    NationalIdCaptureResult.Failure(NationalIdCaptureFailure.SCREEN_DETECTED, "The card appears to be shown on a screen", r.detection?.side ?: DocumentSide.UNKNOWN)
                r.error is ScanError.DecodeFailed ->
                    NationalIdCaptureResult.Failure(NationalIdCaptureFailure.DECODE_FAILED, r.error.message)
                // Shutter capture with no usable outline: never block the officer, keep the whole photo.
                else -> fullPhoto(photo, side, options)
            }
        }
    }

    private fun fullPhoto(photo: ByteArray, side: NationalIdSide, options: NationalIdCaptureOptions): NationalIdCaptureResult {
        val img = try {
            scanner.codec.decode(photo, (options.maxOutputWidth * 1.25f).toInt())
        } catch (t: Throwable) {
            return NationalIdCaptureResult.Failure(NationalIdCaptureFailure.DECODE_FAILED, t.message ?: "Photo could not be decoded")
        }
        // Encoded within the budget straight from the decoded pixels (no encode → decode round trip).
        val bytes = try {
            encodeFitting(img, options)
        } finally {
            img.wipe()
        }
        val full = Rect(0f, 0f, img.width.toFloat(), img.height.toFloat())
        val capture = build(bytes, side, DocumentSide.UNKNOWN, false, null, img.width, full, automatic = false)
            ?: return NationalIdCaptureResult.Failure(NationalIdCaptureFailure.DECODE_FAILED, "Photo could not be decoded")
        return NationalIdCaptureResult.Success(capture)
    }

    private fun build(
        bytes: ByteArray,
        side: NationalIdSide,
        detectedSide: DocumentSide,
        isCropped: Boolean,
        quality: DocumentQuality?,
        sourceWidth: Int,
        bounds: Rect,
        automatic: Boolean,
    ): NationalIdCapture? {
        val bitmap = decodeImageBitmap(bytes, Int.MAX_VALUE) ?: return null
        val s = bitmap.width.toFloat() / sourceWidth
        return NationalIdCapture(
            image = bitmap,
            bytes = bytes,
            width = bitmap.width,
            height = bitmap.height,
            side = side,
            detectedSide = detectedSide,
            isCropped = isCropped,
            quality = quality,
            cardBounds = if (s == 1f) bounds else Rect(bounds.left * s, bounds.top * s, bounds.right * s, bounds.bottom * s),
            isAutomatic = automatic,
        )
    }

    /** Safety net: [bytes] over [NationalIdCaptureOptions.maxBytes] are re-encoded. Normally a no-op (the processor already fits them). */
    private fun fitBudget(bytes: ByteArray, options: NationalIdCaptureOptions): ByteArray {
        val max = options.maxBytes ?: return bytes
        if (bytes.size <= max) return bytes
        val img: RgbImage = scanner.codec.decode(bytes, Int.MAX_VALUE)
        try {
            return encodeFitting(img, options)
        } finally {
            img.wipe()
        }
    }

    /** Encodes [image] at [NationalIdCaptureOptions.jpegQuality], lowering quality, then size, to fit the budget. */
    private fun encodeFitting(image: RgbImage, options: NationalIdCaptureOptions): ByteArray {
        val first = scanner.codec.encode(image, OutputFormat.JPEG, options.jpegQuality)
        val max = options.maxBytes ?: return first
        if (first.size <= max) return first
        first.fill(0)
        for (q in intArrayOf(92, 85, 78, 70, 60)) {
            if (q >= options.jpegQuality) continue
            val out = scanner.codec.encode(image, OutputFormat.JPEG, q)
            if (out.size <= max) return out
            out.fill(0)
        }
        var img = image
        try {
            while (img.width > 480) {
                val smaller = ImageOps.resize(img, (img.width * 0.85f).toInt(), (img.height * 0.85f).toInt())
                if (img !== image) img.wipe()
                img = smaller
                val out = scanner.codec.encode(img, OutputFormat.JPEG, 70)
                if (out.size <= max) return out
                out.fill(0)
            }
            return scanner.codec.encode(img, OutputFormat.JPEG, 60)
        } finally {
            if (img !== image) img.wipe()
        }
    }

    private fun liveScanner(autoCapture: Boolean): EgyptianIdScanner = liveScanners.getOrPut(autoCapture to isLightweight) {
        val base = if (isLightweight) scanner.config.lightweightLive() else scanner.config
        EgyptianIdScanner.create(base.copy(autoCapture = base.autoCapture.copy(enabled = autoCapture)), scanner.backend, scanner.codec)
    }

    private fun captureScanner(strict: Boolean, o: NationalIdCaptureOptions): EgyptianIdScanner =
        captureScanners.getOrPut(listOf(strict, o.maxOutputWidth, o.jpegQuality, o.rejectScreen, o.maxBytes ?: -1)) {
            val c = scanner.config
            // The byte budget is applied inside the processor, on the pixels it already has in memory.
            val output = c.output.copy(format = OutputFormat.JPEG, jpegQuality = o.jpegQuality, maxOutputWidth = o.maxOutputWidth, keepOriginal = false, maxBytes = o.maxBytes)
            val quality = if (strict) c.quality else c.quality.copy(
                minimumSharpness = 0f, minimumBrightness = 0f, minimumGlare = 0f, minimumUniformity = 0f,
                minimumResolution = 0f, requireCompleteDocument = false,
                // The shutter is never blocked by quality, except (optionally) by a screen.
                detectScreen = c.quality.detectScreen && o.rejectScreen,
            )
            EgyptianIdScanner.create(c.copy(output = output, quality = quality), scanner.backend, scanner.codec)
        }

    private companion object {
        val IDLE = ScannerStatus(ScannerState.SEARCHING, ScanFeedback.NONE)
        const val WARMUP_FRAMES = 5
        const val MEASURED_FRAMES = 10
        const val SLOW_FRAME_NS = 70_000_000.0
    }
}

/**
 * A controller for one [NationalIdCameraView], released when it leaves the composition.
 * @param scanner share one [EgyptianIdScanner] app-wide (e.g. a DI singleton, optionally with the OpenCV
 *   backend); a default one otherwise.
 * @param performanceMode how heavy the live card check is; [NationalIdPerformanceMode.AUTO] switches to
 *   the lightweight mode on old / low-end devices and in battery saver.
 */
@Composable
public fun rememberNationalIdCaptureController(
    scanner: EgyptianIdScanner? = null,
    performanceMode: NationalIdPerformanceMode = NationalIdPerformanceMode.AUTO,
): NationalIdCaptureController {
    val lowEnd = rememberIsLowEndDevice()
    val lightweight = when (performanceMode) {
        NationalIdPerformanceMode.AUTO -> lowEnd
        NationalIdPerformanceMode.STANDARD -> false
        NationalIdPerformanceMode.LIGHTWEIGHT -> true
    }
    val adaptive = performanceMode == NationalIdPerformanceMode.AUTO && !lightweight
    val controller = remember(scanner, lightweight, adaptive) { NationalIdCaptureController(scanner ?: EgyptianIdScanner.create(), lightweight, adaptive) }
    DisposableEffect(controller) { onDispose { controller.close() } }
    return controller
}

package com.mylo.vision.nid

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import com.mylo.vision.documents.CaptureFailure
import com.mylo.vision.documents.CaptureOptions
import com.mylo.vision.documents.DocumentCaptureResult
import com.mylo.vision.documents.DocumentKind
import com.mylo.vision.documents.DocumentScanner
import com.mylo.vision.documents.LiveDocumentAnalyzer
import com.mylo.vision.documents.LiveDocumentState
import com.mylo.vision.image.LumaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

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
 * Drives one [NationalIdCameraView]: holds the live analysis, the shutter and the torch.
 * Create with [rememberNationalIdCaptureController]. Every capture — the shutter ([capture]) or
 * auto-capture — reports through the view's `onCaptureStarted` → `onCaptured` / `onCaptureFailed`.
 */
@Stable
public class NationalIdCaptureController internal constructor(
    public val scanner: DocumentScanner,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val captureLock = Mutex()

    // Written on the main thread, read on the camera's analysis thread.
    @Volatile private var analyzer: LiveDocumentAnalyzer? = null
    @Volatile private var active: Boolean = true
    @Volatile private var captureHandled: Boolean? = null
    @Volatile private var closed = false

    private var side: NationalIdSide = NationalIdSide.FRONT
    private var options: NationalIdCaptureOptions = NationalIdCaptureOptions()
    internal var driver: NidCameraDriver? = null
    internal var listener: NidCaptureListener? = null
    private var lastDetected = false

    private val _liveState = MutableStateFlow<LiveDocumentState?>(null)
    /** Latest analysed frame (corners, side, hint, quality); null while inactive or before the first frame. */
    public val liveState: StateFlow<LiveDocumentState?> = _liveState.asStateFlow()

    private val _isCapturing = MutableStateFlow(false)
    public val isCapturing: StateFlow<Boolean> = _isCapturing.asStateFlow()

    private val _torchAvailable = MutableStateFlow(false)
    public val torchAvailable: StateFlow<Boolean> = _torchAvailable.asStateFlow()

    private val _torchOn = MutableStateFlow(false)
    public val torchOn: StateFlow<Boolean> = _torchOn.asStateFlow()

    /**
     * Takes the photo now (the host screen's shutter button). The result arrives through the view's
     * `onCaptured` / `onCaptureFailed`, preceded by `onCaptureStarted`.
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
        val restart = analyzer == null || side != this.side || options.autoCapture != this.options.autoCapture
        this.side = side
        this.options = options
        this.active = active
        if (restart) {
            analyzer = scanner.newLiveAnalyzer(DocumentKind.NATIONAL_ID, side.documentSide, options.autoCapture)
            captureHandled = null
            _liveState.value = null
        }
        if (!active) _liveState.value = null
        reportDetected(_liveState.value)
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

    /** Called on the camera's analysis thread for every frame (latest-frame strategy). */
    internal fun onFrame(frame: LumaSource) {
        if (closed) return
        val a = analyzer ?: return
        captureHandled?.let { a.onCaptureHandled(it); captureHandled = null }
        if (!active || captureLock.isLocked) return
        val state = a.analyze(frame)
        if (a !== analyzer || !active) return
        _liveState.value = state
        scope.launch { reportDetected(state) }
        if (state.shouldCapture) scope.launch { autoCapture(a) }
    }

    internal fun close() {
        closed = true
        scope.cancel()
        driver = null
        listener = null
        analyzer = null
    }

    // ---- capture -----------------------------------------------------------------------------

    private suspend fun autoCapture(from: LiveDocumentAnalyzer) {
        if (from !== analyzer || !active || !options.autoCapture || captureLock.isLocked) {
            captureHandled = false
            return
        }
        runCapture(automatic = true)
    }

    private suspend fun runCapture(automatic: Boolean) {
        if (!captureLock.tryLock()) return
        val listener = listener
        val side = side
        val options = options
        _isCapturing.value = true
        var accepted = false
        try {
            listener?.onCaptureStarted?.invoke()
            val result = takeAndProcess(side, options, automatic)
            accepted = result is NationalIdCaptureResult.Success
            when (result) {
                is NationalIdCaptureResult.Success -> listener?.onCaptured?.invoke(result.capture)
                is NationalIdCaptureResult.Failure -> listener?.onCaptureFailed?.invoke(result)
            }
        } finally {
            captureHandled = accepted
            _isCapturing.value = false
            captureLock.unlock()
        }
    }

    private suspend fun takeAndProcess(side: NationalIdSide, options: NationalIdCaptureOptions, automatic: Boolean): NationalIdCaptureResult {
        val driver = driver ?: return NationalIdCaptureResult.Failure(NationalIdCaptureFailure.CAMERA_NOT_READY, "Camera is not ready")
        val photo = try {
            driver.takePhoto()
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            return NationalIdCaptureResult.Failure(NationalIdCaptureFailure.CAMERA_ERROR, t.message ?: "Capture failed")
        }
        // Always processed leniently: a shutter press must never be blocked, and auto-capture only
        // fires once the live frames already passed the quality and stability gates.
        val processed = try {
            scanner.process(
                photo,
                DocumentKind.NATIONAL_ID,
                CaptureOptions(
                    output = options.output,
                    expectedSide = if (options.rejectWrongSide) side.documentSide else null,
                    manual = true,
                ),
            )
        } finally {
            photo.fill(0)
        }
        return when (processed) {
            is DocumentCaptureResult.Failure -> NationalIdCaptureResult.Failure(processed.reason.toNid(), processed.message, processed.side)
            is DocumentCaptureResult.Success -> {
                val bitmap = withContext(Dispatchers.Default) { decodeImageBitmap(processed.image, options.previewMaxSide) }
                    ?: return NationalIdCaptureResult.Failure(NationalIdCaptureFailure.DECODE_FAILED, "Cropped image could not be decoded")
                NationalIdCaptureResult.Success(
                    NationalIdCapture(
                        image = bitmap,
                        bytes = processed.image,
                        format = processed.format,
                        width = processed.width,
                        height = processed.height,
                        side = side,
                        detectedSide = processed.side,
                        isCropped = processed.isCropped,
                        qualityScore = processed.qualityScore,
                        qualityProblems = processed.qualityProblems,
                        cardBounds = processed.documentBounds,
                        isAutomatic = automatic,
                    ),
                )
            }
        }
    }

    private fun reportDetected(state: LiveDocumentState?) {
        val detected = active && state?.isDetected == true
        if (detected == lastDetected) return
        lastDetected = detected
        listener?.onDocumentDetected?.invoke(detected)
    }

    private fun CaptureFailure.toNid(): NationalIdCaptureFailure = when (this) {
        CaptureFailure.DECODE_FAILED -> NationalIdCaptureFailure.DECODE_FAILED
        CaptureFailure.WRONG_SIDE -> NationalIdCaptureFailure.WRONG_SIDE
        // Lenient processing does not produce the others; keep them distinct from camera errors.
        CaptureFailure.NO_DOCUMENT, CaptureFailure.INCOMPLETE, CaptureFailure.LOW_QUALITY,
        CaptureFailure.LOW_RESOLUTION, CaptureFailure.ENCODE_FAILED -> NationalIdCaptureFailure.ENCODE_FAILED
    }
}

/**
 * A controller for one [NationalIdCameraView], released when it leaves the composition.
 * @param scanner share one [DocumentScanner] app-wide (e.g. a DI singleton); a private one by default.
 */
@Composable
public fun rememberNationalIdCaptureController(scanner: DocumentScanner? = null): NationalIdCaptureController {
    val controller = remember(scanner) { NationalIdCaptureController(scanner ?: DocumentScanner()) }
    DisposableEffect(controller) { onDispose { controller.close() } }
    return controller
}

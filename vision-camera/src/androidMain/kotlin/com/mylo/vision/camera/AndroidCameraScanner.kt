package com.mylo.vision.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.api.ScanSession
import com.mylo.vision.image.LumaFrame
import com.mylo.vision.model.DocumentDetectionResult
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.ScanError
import com.mylo.vision.model.ScanResult
import com.mylo.vision.model.ScanFeedback
import com.mylo.vision.model.ScannerState
import com.mylo.vision.model.ScannerStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * CameraX implementation of [CameraScanner].
 *
 * - Preview (optional [previewView]), ImageAnalysis (YUV, keep-only-latest) and ImageCapture are
 *   bound to [lifecycleOwner]: the camera pauses in the background and resumes automatically.
 * - Analysis runs on a single background thread; the Y plane is copied into one reused buffer.
 * - The still capture is written to an in-memory stream (never to disk) with EXIF orientation.
 */
public class AndroidCameraScanner(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    scanner: EgyptianIdScanner,
    private val previewView: PreviewView? = null,
    requiredSide: DocumentSide? = null,
    private val options: CameraOptions = CameraOptions(),
) : CameraScanner {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override val session: ScanSession = scanner.createSession(scope, requiredSide)
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "nid-analysis").apply { priority = Thread.NORM_PRIORITY } }
    private var provider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private var lumaBuffer = ByteArray(0)
    private var collectors: Job? = null

    override fun startScanning(
        onStateChanged: (ScannerStatus) -> Unit,
        onDocumentDetected: (DocumentDetectionResult) -> Unit,
        onResult: (ScanResult) -> Unit,
    ) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            onStateChanged(ScannerStatus(ScannerState.ERROR, ScanFeedback.FAILED, error = ScanError.PermissionDenied))
            onResult(ScanResult.Failure(ScanError.PermissionDenied))
            return
        }
        collectors?.cancel()
        collectors = scope.launch {
            launch { session.status.collect { onStateChanged(it) } }
            launch { session.detections.filterNotNull().collect { onDocumentDetected(it) } }
            launch { session.results.collect { onResult(it) } }
            launch { session.captureRequests.collect { takeStill() } }
        }
        session.start()
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                bind(future.get())
            } catch (t: Throwable) {
                val err = ScanError.CameraUnavailable(t.message ?: t.javaClass.simpleName)
                onStateChanged(ScannerStatus(ScannerState.ERROR, ScanFeedback.FAILED, error = err))
                onResult(ScanResult.Failure(err))
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun bind(cameraProvider: ProcessCameraProvider) {
        provider = cameraProvider
        val selector = if (options.useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        // Preview, analysis and still capture all use 4:3 (the full sensor on most devices): the live
        // frame shows exactly what the still will contain, and debug overlays line up.
        val analysisSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(ResolutionStrategy(Size(options.analysisWidth, options.analysisHeight), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
            .build()
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(analysisSelector)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .build()
            .also { it.setAnalyzer(analysisExecutor, ::analyze) }
        // Low-latency capture capped at ~5 MP: plenty for a card that fills a good part of the frame,
        // and much faster to capture, encode and decode than 12-50 MP on tablets/flagships.
        val captureSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(ResolutionStrategy(Size(options.captureWidth, options.captureHeight), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
            .build()
        val capture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(captureSelector)
            .build()
        imageCapture = capture
        val useCases = buildList {
            if (previewView != null) {
                val previewSelector = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()
                add(Preview.Builder().setResolutionSelector(previewSelector).build().also { it.surfaceProvider = previewView.surfaceProvider })
            }
            add(analysis); add(capture)
        }
        cameraProvider.unbindAll()
        camera = cameraProvider.bindToLifecycle(lifecycleOwner, selector, *useCases.toTypedArray())
    }

    private fun analyze(image: ImageProxy) {
        try {
            val plane = image.planes[0] // Y plane, pixelStride == 1
            val buffer = plane.buffer
            val size = buffer.remaining()
            if (lumaBuffer.size < size) lumaBuffer = ByteArray(size)
            buffer.get(lumaBuffer, 0, size)
            val frame = LumaFrame(
                width = image.width,
                height = image.height,
                data = lumaBuffer,
                rowStride = plane.rowStride,
                rotationDegrees = image.imageInfo.rotationDegrees,
                mirrored = options.useFrontCamera,
                timestampNanos = image.imageInfo.timestamp,
            )
            session.analyzeFrame(frame)
        } finally {
            image.close()
        }
    }

    private fun takeStill() {
        val capture = imageCapture ?: return session.onCaptureFailed("ImageCapture not bound")
        val out = ByteArrayOutputStream(2 * 1024 * 1024)
        val opts = ImageCapture.OutputFileOptions.Builder(out).build()
        capture.takePicture(opts, analysisExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                val bytes = out.toByteArray()
                session.onCaptured(bytes)
            }

            override fun onError(exception: ImageCaptureException) {
                session.onCaptureFailed(exception.message ?: "capture error ${exception.imageCaptureError}")
            }
        })
    }

    /** Enables/disables the torch (if the device has one). */
    public fun setTorch(enabled: Boolean) {
        camera?.cameraControl?.enableTorch(enabled)
    }

    override fun restart() {
        session.restart()
    }

    override fun stop() {
        collectors?.cancel()
        provider?.unbindAll()
        analysisExecutor.shutdown()
        session.close()
        lumaBuffer.fill(0)
        scope.cancel()
    }
}

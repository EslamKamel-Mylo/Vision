package com.mylo.vision.nid

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.mylo.vision.image.LumaFrame
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * CameraX driver: Preview + ImageAnalysis (YUV, keep-only-latest, Y plane copied into one reused
 * buffer on a single background thread) + ImageCapture (≈ 5 MP, minimize latency, written to memory
 * with EXIF orientation, never to disk). All 4:3 so the live outline matches the preview.
 * Bound to [lifecycleOwner]: pauses in the background and resumes automatically.
 *
 * Portrait and landscape (phones and tablets): the analysis and capture use cases follow the display
 * rotation live, including 180° flips (landscape ↔ reverse landscape) that do not recreate the Activity,
 * so the AR outline and the cropped still are always upright.
 */
internal class NidAndroidCamera(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val controller: NationalIdCaptureController,
    private val previewView: PreviewView,
    private val onError: (String) -> Unit,
) : NidCameraDriver {
    private val lightweight = controller.startedLightweight
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread({
            // Slightly below the UI / render threads so a busy analysis never makes the preview stutter
            // (still the foreground scheduling group: nice < 10).
            Process.setThreadPriority(if (lightweight) ANALYSIS_PRIORITY_LIGHTWEIGHT else ANALYSIS_PRIORITY)
            r.run()
        }, "nid-capture-analysis")
    }
    private var provider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (previewView.display?.displayId == displayId) applyRotation()
        }
    }
    private var camera: Camera? = null
    private var lumaBuffer = ByteArray(0)
    @Volatile private var stopped = false

    fun start() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            onError("Camera permission not granted")
            return
        }
        displayManager.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (stopped) return@addListener
            try {
                bind(future.get())
            } catch (t: Throwable) {
                onError(t.message ?: t.javaClass.simpleName)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun bind(cameraProvider: ProcessCameraProvider) {
        provider = cameraProvider
        val ratio = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        // Lightweight: a 640×480 stream is analysed at the same 640 px as a 1280×960 one (which is
        // downscaled 2×), but the camera, the copy and the downscale move 4× fewer pixels.
        val analysisSize = if (lightweight) Size(640, 480) else Size(1280, 960)
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder().setAspectRatioStrategy(ratio)
                    .setResolutionStrategy(ResolutionStrategy(analysisSize, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build(),
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .build()
            .also { it.setAnalyzer(analysisExecutor, ::analyze) }
        val capture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(
                ResolutionSelector.Builder().setAspectRatioStrategy(ratio)
                    .setResolutionStrategy(ResolutionStrategy(Size(2592, 1944), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                    .build(),
            )
            .build()
        val previewSelector = ResolutionSelector.Builder().setAspectRatioStrategy(ratio)
        // Low-end GPUs / memory buses: a ≤ 1280×960 preview instead of the largest 4:3 stream.
        if (lightweight) previewSelector.setResolutionStrategy(ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
        val preview = Preview.Builder()
            .setResolutionSelector(previewSelector.build())
            .build()
            .also { it.surfaceProvider = previewView.surfaceProvider }
        cameraProvider.unbindAll()
        val cam = cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis, capture)
        imageCapture = capture
        imageAnalysis = analysis
        camera = cam
        applyRotation()
        controller.onCameraReady(this, torchAvailable = cam.cameraInfo.hasFlashUnit())
    }

    private fun analyze(image: ImageProxy) {
        try {
            // Paused, capturing, or paced out: release the buffer at once without copying it.
            if (stopped || !controller.wantsFrame()) return
            val plane = image.planes[0] // Y plane, pixelStride == 1
            val buffer = plane.buffer
            val size = buffer.remaining()
            if (lumaBuffer.size < size) lumaBuffer = ByteArray(size)
            buffer.get(lumaBuffer, 0, size)
            controller.onFrame(
                LumaFrame(image.width, image.height, lumaBuffer, plane.rowStride, image.imageInfo.rotationDegrees, false, image.imageInfo.timestamp),
            )
        } catch (t: Throwable) {
            // A bad frame must not kill the analysis thread; the next frame is tried.
        } finally {
            image.close()
        }
    }

    override suspend fun takePhoto(): ByteArray {
        val capture = imageCapture ?: error("Camera is not ready")
        applyRotation()
        return suspendCancellableCoroutine { cont ->
            val out = ByteArrayOutputStream(2 * 1024 * 1024)
            capture.takePicture(
                ImageCapture.OutputFileOptions.Builder(out).build(),
                analysisExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                        cont.resume(out.toByteArray())
                    }

                    override fun onError(exception: ImageCaptureException) {
                        cont.resumeWithException(exception)
                    }
                },
            )
        }
    }

    /** Points analysis + capture at the current display rotation (frames then arrive with matching rotationDegrees). */
    private fun applyRotation() {
        val rotation = previewView.display?.rotation ?: return
        imageAnalysis?.targetRotation = rotation
        imageCapture?.targetRotation = rotation
    }

    override fun setTorch(on: Boolean) {
        val cam = camera ?: return
        if (cam.cameraInfo.hasFlashUnit()) cam.cameraControl.enableTorch(on)
    }

    fun stop() {
        stopped = true
        displayManager.unregisterDisplayListener(displayListener)
        controller.onCameraStopped()
        provider?.unbindAll()
        analysisExecutor.shutdown()
        lumaBuffer.fill(0)
    }
}

@Composable
internal actual fun NidCameraPreview(
    controller: NationalIdCaptureController,
    isPortrait: Boolean,
    modifier: Modifier,
    onCameraError: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = remember(context) { context.findLifecycleOwner() }
    val previewView = remember(context) { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val errorCb = rememberUpdatedState(onCameraError)
    DisposableEffect(controller, lifecycleOwner) {
        val cam = NidAndroidCamera(context, lifecycleOwner, controller, previewView) { e -> previewView.post { errorCb.value(e) } }
        cam.start()
        onDispose { cam.stop() }
    }
    AndroidView(factory = { previewView }, modifier = modifier)
}

internal actual fun decodeImageBitmap(bytes: ByteArray, maxSide: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    return bmp.asImageBitmap()
}

@Composable
internal actual fun rememberIsLowEndDevice(): Boolean {
    val app = LocalContext.current.applicationContext
    return remember(app) { isLowEndDevice(app) }
}

/**
 * Low-end: the system says so (low-RAM device), battery saver is on, ≤ 3 GB of RAM, ≤ 4 CPU cores, or
 * Android 7.x. Devices declaring a media performance class (Android 12+, class ≥ R) never are.
 */
internal fun isLowEndDevice(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && Build.VERSION.MEDIA_PERFORMANCE_CLASS >= Build.VERSION_CODES.R) return false
    val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    if (power?.isPowerSaveMode == true) return true
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
    if (am.isLowRamDevice) return true
    val memory = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
    // A "3 GB" phone reports ≈ 2.7–2.9 GiB, a "4 GB" one ≈ 3.6+.
    if (memory.totalMem in 1 until LOW_END_RAM_BYTES) return true
    if (Runtime.getRuntime().availableProcessors() <= 4) return true
    return Build.VERSION.SDK_INT < Build.VERSION_CODES.O
}

private const val LOW_END_RAM_BYTES = 3_200L * 1024 * 1024
private const val ANALYSIS_PRIORITY = 1
private const val ANALYSIS_PRIORITY_LIGHTWEIGHT = 4

private fun Context.findLifecycleOwner(): LifecycleOwner {
    var c: Context? = this
    while (c != null) {
        if (c is LifecycleOwner) return c
        c = (c as? ContextWrapper)?.baseContext
    }
    error("NationalIdCameraView must be hosted in a LifecycleOwner (e.g. ComponentActivity)")
}

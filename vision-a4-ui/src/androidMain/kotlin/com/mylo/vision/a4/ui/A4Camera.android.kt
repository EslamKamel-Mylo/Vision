package com.mylo.vision.a4.ui

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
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
import com.mylo.vision.a4.api.A4ContractScanner
import com.mylo.vision.a4.model.ContractScannerError
import com.mylo.vision.image.LumaFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * CameraX driver for the A4 scanner.
 *
 * - Preview, ImageAnalysis (YUV_420_888, STRATEGY_KEEP_ONLY_LATEST: no frame queue) and ImageCapture
 *   are bound to [lifecycleOwner], so the camera pauses in the background and resumes automatically.
 * - Analysis (640 px, from a 1280×960 stream) and capture (≈ 8 MP) use separate resolutions, all 4:3.
 * - Only the Y plane is read for analysis, copied into one reused buffer on a single background thread.
 * - The still is written to memory (never to disk) with EXIF orientation; the SDK applies it.
 */
public class A4AndroidCamera(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val scanner: A4ContractScanner,
    private val previewView: PreviewView,
    private val options: A4CameraOptions = A4CameraOptions(),
    private val onError: (ContractScannerError) -> Unit = {},
) : A4CameraController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "a4-analysis") }
    private var provider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private var lumaBuffer = ByteArray(0)
    private var stopped = false

    private val _torchAvailable = MutableStateFlow(false)
    override val torchAvailable: StateFlow<Boolean> = _torchAvailable.asStateFlow()
    private val _torchOn = MutableStateFlow(false)
    override val torchOn: StateFlow<Boolean> = _torchOn.asStateFlow()

    public fun start() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            onError(ContractScannerError.PermissionDenied)
            return
        }
        scope.launch { scanner.captureRequests.collect { takeStill() } }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (stopped) return@addListener
            try {
                bind(future.get())
            } catch (t: Throwable) {
                onError(ContractScannerError.CameraUnavailable(t.message ?: t.javaClass.simpleName))
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun bind(cameraProvider: ProcessCameraProvider) {
        provider = cameraProvider
        val ratio = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder().setAspectRatioStrategy(ratio)
                    .setResolutionStrategy(ResolutionStrategy(Size(options.analysisWidth, options.analysisHeight), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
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
                    .setResolutionStrategy(ResolutionStrategy(Size(options.captureWidth, options.captureHeight), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                    .build(),
            )
            .build()
        imageCapture = capture
        val preview = Preview.Builder().setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build()).build()
            .also { it.surfaceProvider = previewView.surfaceProvider }
        cameraProvider.unbindAll()
        val cam = cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis, capture)
        camera = cam
        _torchAvailable.value = cam.cameraInfo.hasFlashUnit()
    }

    private fun analyze(image: ImageProxy) {
        try {
            if (stopped) return
            val plane = image.planes[0] // Y plane, pixelStride == 1
            val buffer = plane.buffer
            val size = buffer.remaining()
            if (lumaBuffer.size < size) lumaBuffer = ByteArray(size)
            buffer.get(lumaBuffer, 0, size)
            scanner.analyzeFrame(
                LumaFrame(image.width, image.height, lumaBuffer, plane.rowStride, image.imageInfo.rotationDegrees, false, image.imageInfo.timestamp),
            )
        } catch (t: Throwable) {
            onError(ContractScannerError.CameraUnavailable("analysis: ${t.message}"))
        } finally {
            image.close()
        }
    }

    private fun takeStill() {
        val capture = imageCapture ?: return scanner.onCaptureFailed("camera not ready")
        val out = ByteArrayOutputStream(4 * 1024 * 1024)
        capture.takePicture(ImageCapture.OutputFileOptions.Builder(out).build(), analysisExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result: ImageCapture.OutputFileResults) = scanner.onCaptured(out.toByteArray())
            override fun onError(exception: ImageCaptureException) = scanner.onCaptureFailed(exception.message ?: "capture error ${exception.imageCaptureError}")
        })
    }

    override fun setTorch(on: Boolean) {
        val cam = camera ?: return
        if (!cam.cameraInfo.hasFlashUnit()) return
        cam.cameraControl.enableTorch(on)
        _torchOn.value = on
    }

    override fun focusAt(x: Float, y: Float) {
        val cam = camera ?: return
        val point = previewView.meteringPointFactory.createPoint(x * previewView.width, y * previewView.height)
        cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
    }

    public fun stop() {
        stopped = true
        scope.cancel()
        provider?.unbindAll()
        analysisExecutor.shutdown()
        lumaBuffer.fill(0)
    }
}

@Composable
public actual fun A4CameraPreview(
    scanner: A4ContractScanner,
    modifier: Modifier,
    options: A4CameraOptions,
    onError: (ContractScannerError) -> Unit,
    onController: (A4CameraController) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = remember(context) { context.findLifecycleOwner() }
    val previewView = remember(context) { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val errorCb = rememberUpdatedState(onError)
    val controllerCb = rememberUpdatedState(onController)
    DisposableEffect(scanner, lifecycleOwner, options) {
        val cam = A4AndroidCamera(context, lifecycleOwner, scanner, previewView, options) { e -> previewView.post { errorCb.value(e) } }
        cam.start()
        controllerCb.value(cam)
        onDispose { cam.stop() }
    }
    AndroidView(factory = { previewView }, modifier = modifier)
}

public actual fun decodeImageBitmap(bytes: ByteArray, maxSide: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    return bmp.asImageBitmap()
}

private fun Context.findLifecycleOwner(): LifecycleOwner {
    var c: Context? = this
    while (c != null) {
        if (c is LifecycleOwner) return c
        c = (c as? ContextWrapper)?.baseContext
    }
    error("A4CameraPreview must be hosted in a LifecycleOwner (e.g. ComponentActivity)")
}

@androidx.compose.runtime.Composable
internal actual fun LightStatusBarContent() {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view) {
        val window = (view.context as? android.app.Activity)?.window
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        val before = controller?.isAppearanceLightStatusBars
        val beforeNav = controller?.isAppearanceLightNavigationBars
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = false
        onDispose {
            before?.let { controller.isAppearanceLightStatusBars = it }
            beforeNav?.let { controller.isAppearanceLightNavigationBars = it }
        }
    }
}

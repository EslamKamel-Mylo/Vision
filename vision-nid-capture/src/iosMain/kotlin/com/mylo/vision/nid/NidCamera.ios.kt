package com.mylo.vision.nid

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.viewinterop.UIKitView
import com.mylo.vision.image.LumaFrame
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readValue
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVAuthorizationStatusNotDetermined
import platform.AVFoundation.AVCaptureConnection
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureDeviceInput
import platform.AVFoundation.AVCaptureDevicePositionBack
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInWideAngleCamera
import platform.AVFoundation.AVCaptureOutput
import platform.AVFoundation.AVCapturePhoto
import platform.AVFoundation.AVCapturePhotoCaptureDelegateProtocol
import platform.AVFoundation.AVCapturePhotoOutput
import platform.AVFoundation.AVCapturePhotoSettings
import platform.AVFoundation.AVCaptureSession
import platform.AVFoundation.AVCaptureSessionPresetPhoto
import platform.AVFoundation.AVCaptureTorchModeOff
import platform.AVFoundation.AVCaptureTorchModeOn
import platform.AVFoundation.AVCaptureVideoDataOutput
import platform.AVFoundation.AVCaptureVideoDataOutputSampleBufferDelegateProtocol
import platform.AVFoundation.AVCaptureVideoOrientation
import platform.AVFoundation.AVCaptureVideoOrientationLandscapeLeft
import platform.AVFoundation.AVCaptureVideoOrientationLandscapeRight
import platform.AVFoundation.AVCaptureVideoOrientationPortrait
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.defaultDeviceWithDeviceType
import platform.AVFoundation.fileDataRepresentation
import platform.AVFoundation.hasTorch
import platform.AVFoundation.requestAccessForMediaType
import platform.AVFoundation.torchMode
import platform.CoreGraphics.CGRectZero
import platform.CoreMedia.CMSampleBufferGetImageBuffer
import platform.CoreMedia.CMSampleBufferRef
import platform.CoreVideo.CVPixelBufferGetBaseAddressOfPlane
import platform.CoreVideo.CVPixelBufferGetBytesPerRowOfPlane
import platform.CoreVideo.CVPixelBufferGetHeightOfPlane
import platform.CoreVideo.CVPixelBufferGetWidthOfPlane
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelBufferLock_ReadOnly
import platform.CoreVideo.kCVPixelBufferPixelFormatTypeKey
import platform.CoreVideo.kCVPixelFormatType_420YpCbCr8BiPlanarFullRange
import platform.Foundation.NSError
import platform.Foundation.NSNumber
import platform.Foundation.NSProcessInfo
import platform.Foundation.lowPowerModeEnabled
import platform.UIKit.UIInterfaceOrientationLandscapeLeft
import platform.AVFoundation.AVCaptureVideoOrientationPortraitUpsideDown
import platform.UIKit.UIInterfaceOrientationLandscapeRight
import platform.UIKit.UIInterfaceOrientationPortrait
import platform.UIKit.UIInterfaceOrientationPortraitUpsideDown
import platform.UIKit.UIInterfaceOrientationUnknown
import platform.UIKit.UIDevice
import platform.UIKit.UIDeviceOrientationDidChangeNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.darwin.NSObjectProtocol
import platform.UIKit.UIView
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create
import platform.posix.memcpy
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * AVFoundation driver: `AVCaptureVideoDataOutput` (NV12, `alwaysDiscardsLateVideoFrames`, serial
 * background queue → latest-frame strategy) feeds the Y plane to the controller;
 * `AVCapturePhotoOutput` takes the full-resolution still, kept in memory.
 */
@OptIn(ExperimentalForeignApi::class)
internal class NidIosCamera(
    private val controller: NationalIdCaptureController,
    private val onError: (String) -> Unit,
) : NidCameraDriver {
    private val captureSession = AVCaptureSession()
    private val videoOutput = AVCaptureVideoDataOutput()
    private val photoOutput = AVCapturePhotoOutput()
    private val queue = dispatch_queue_create("com.mylo.vision.nid.analysis", null)
    private var device: AVCaptureDevice? = null
    private var lumaBuffer = ByteArray(0)
    private var configured = false
    @Volatile private var stopped = false
    // Clockwise rotation making sensor buffers upright, and the matching AV orientation.
    @Volatile private var frameRotation = 90
    private var videoOrientation: AVCaptureVideoOrientation = AVCaptureVideoOrientationPortrait
    private val frameDelegate = NidFrameDelegate { analyze(it) }
    // Retained until the photo callback fires (AVFoundation keeps only a weak reference).
    private var pendingPhoto: NidPhotoDelegate? = null

    val previewLayer: AVCaptureVideoPreviewLayer by lazy {
        AVCaptureVideoPreviewLayer(session = captureSession).apply { videoGravity = AVLayerVideoGravityResizeAspectFill }
    }

    fun start() {
        fun begin() {
            if (stopped) return
            val error = configure()
            if (error != null) return onError(error)
            dispatch_async(queue) { captureSession.startRunning() }
            controller.onCameraReady(this, torchAvailable = device?.hasTorch == true)
        }
        when (AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)) {
            AVAuthorizationStatusAuthorized -> begin()
            AVAuthorizationStatusNotDetermined -> AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { granted ->
                dispatch_async(dispatch_get_main_queue()) { if (granted) begin() else onError("Camera permission denied") }
            }
            else -> onError("Camera permission denied")
        }
    }

    /**
     * Follows the UI orientation (all four on iPad). Back camera: portrait 90°, upside-down 270°,
     * landscape with the home side right 0°, left 180°; preview and still use the matching orientation.
     * [interfaceOrientation] comes from the window scene; [isPortraitFallback] is used before the view
     * is in a window.
     */
    fun updateOrientation(interfaceOrientation: Long?, isPortraitFallback: Boolean) {
        val o = interfaceOrientation?.takeIf { it != UIInterfaceOrientationUnknown }
            ?: if (isPortraitFallback) UIInterfaceOrientationPortrait else UIInterfaceOrientationLandscapeRight
        when (o) {
            UIInterfaceOrientationPortraitUpsideDown -> { frameRotation = 270; videoOrientation = AVCaptureVideoOrientationPortraitUpsideDown }
            UIInterfaceOrientationLandscapeLeft -> { frameRotation = 180; videoOrientation = AVCaptureVideoOrientationLandscapeLeft }
            UIInterfaceOrientationLandscapeRight -> { frameRotation = 0; videoOrientation = AVCaptureVideoOrientationLandscapeRight }
            else -> { frameRotation = 90; videoOrientation = AVCaptureVideoOrientationPortrait }
        }
        previewLayer.connection?.let { if (it.isVideoOrientationSupported()) it.videoOrientation = videoOrientation }
    }

    private fun configure(): String? {
        if (configured) return null
        val dev = AVCaptureDevice.defaultDeviceWithDeviceType(AVCaptureDeviceTypeBuiltInWideAngleCamera, mediaType = AVMediaTypeVideo, position = AVCaptureDevicePositionBack)
            ?: return "No camera available"
        val input = AVCaptureDeviceInput.deviceInputWithDevice(dev, null) ?: return "Cannot open camera"
        device = dev
        captureSession.beginConfiguration()
        captureSession.sessionPreset = AVCaptureSessionPresetPhoto
        if (captureSession.canAddInput(input)) captureSession.addInput(input) else {
            captureSession.commitConfiguration()
            return "Cannot add camera input"
        }
        videoOutput.videoSettings = mapOf<Any?, Any?>(kCVPixelBufferPixelFormatTypeKey to NSNumber(unsignedInt = kCVPixelFormatType_420YpCbCr8BiPlanarFullRange))
        videoOutput.alwaysDiscardsLateVideoFrames = true
        videoOutput.setSampleBufferDelegate(frameDelegate, queue)
        if (captureSession.canAddOutput(videoOutput)) captureSession.addOutput(videoOutput)
        if (captureSession.canAddOutput(photoOutput)) captureSession.addOutput(photoOutput)
        captureSession.commitConfiguration()
        previewLayer.connection?.let { if (it.isVideoOrientationSupported()) it.videoOrientation = videoOrientation }
        configured = true
        return null
    }

    private fun analyze(sampleBuffer: CMSampleBufferRef?) {
        // Paused, capturing, or paced out: skip before locking and copying the pixel buffer.
        if (stopped || !controller.wantsFrame()) return
        val pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) ?: return
        CVPixelBufferLockBaseAddress(pixelBuffer, kCVPixelBufferLock_ReadOnly)
        try {
            val base = CVPixelBufferGetBaseAddressOfPlane(pixelBuffer, 0u) ?: return
            val width = CVPixelBufferGetWidthOfPlane(pixelBuffer, 0u).toInt()
            val height = CVPixelBufferGetHeightOfPlane(pixelBuffer, 0u).toInt()
            val stride = CVPixelBufferGetBytesPerRowOfPlane(pixelBuffer, 0u).toInt()
            val size = stride * height
            if (lumaBuffer.size < size) lumaBuffer = ByteArray(size)
            lumaBuffer.usePinned { memcpy(it.addressOf(0), base, size.convert()) }
            controller.onFrame(LumaFrame(width, height, lumaBuffer, stride, frameRotation, false))
        } catch (t: Throwable) {
            // A bad frame must not stop analysis; the next frame is tried.
        } finally {
            CVPixelBufferUnlockBaseAddress(pixelBuffer, kCVPixelBufferLock_ReadOnly)
        }
    }

    @Suppress("DEPRECATION")
    override suspend fun takePhoto(): ByteArray {
        if (!configured || stopped) error("Camera is not ready")
        photoOutput.connectionWithMediaType(AVMediaTypeVideo)?.let { c ->
            if (c.isVideoOrientationSupported()) c.videoOrientation = videoOrientation
        }
        return suspendCancellableCoroutine { cont ->
            val delegate = NidPhotoDelegate(
                onPhoto = { bytes -> pendingPhoto = null; cont.resume(bytes) },
                onError = { reason -> pendingPhoto = null; cont.resumeWithException(IllegalStateException(reason)) },
            )
            pendingPhoto = delegate
            photoOutput.capturePhotoWithSettings(AVCapturePhotoSettings.photoSettings(), delegate)
        }
    }

    override fun setTorch(on: Boolean) {
        val dev = device ?: return
        if (!dev.hasTorch) return
        if (dev.lockForConfiguration(null)) {
            dev.torchMode = if (on) AVCaptureTorchModeOn else AVCaptureTorchModeOff
            dev.unlockForConfiguration()
        }
    }

    fun stop() {
        stopped = true
        controller.onCameraStopped()
        setTorch(false)
        dispatch_async(queue) { captureSession.stopRunning() }
        lumaBuffer.fill(0)
    }
}

@OptIn(ExperimentalForeignApi::class)
private class NidFrameDelegate(private val onFrame: (CMSampleBufferRef?) -> Unit) : NSObject(), AVCaptureVideoDataOutputSampleBufferDelegateProtocol {
    @ObjCSignatureOverride
    override fun captureOutput(output: AVCaptureOutput, didOutputSampleBuffer: CMSampleBufferRef?, fromConnection: AVCaptureConnection) {
        onFrame(didOutputSampleBuffer)
    }
}

@OptIn(ExperimentalForeignApi::class)
private class NidPhotoDelegate(private val onPhoto: (ByteArray) -> Unit, private val onError: (String) -> Unit) : NSObject(), AVCapturePhotoCaptureDelegateProtocol {
    @ObjCSignatureOverride
    override fun captureOutput(output: AVCapturePhotoOutput, didFinishProcessingPhoto: AVCapturePhoto, error: NSError?) {
        if (error != null) return onError(error.localizedDescription)
        val data = didFinishProcessingPhoto.fileDataRepresentation() ?: return onError("No photo data")
        val bytes = ByteArray(data.length.toInt())
        if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
        onPhoto(bytes)
    }
}

@OptIn(ExperimentalForeignApi::class)
@Composable
internal actual fun NidCameraPreview(
    controller: NationalIdCaptureController,
    isPortrait: Boolean,
    modifier: Modifier,
    onCameraError: (String) -> Unit,
) {
    val errorCb = rememberUpdatedState(onCameraError)
    val camera = remember(controller) {
        NidIosCamera(controller) { e -> dispatch_async(dispatch_get_main_queue()) { errorCb.value(e) } }
    }
    val portraitFallback = rememberUpdatedState(isPortrait)
    val host = remember(camera) {
        NidPreviewHostView(camera.previewLayer) { o -> camera.updateOrientation(o, portraitFallback.value) }
    }
    SideEffect { host.window?.windowScene?.interfaceOrientation.let { camera.updateOrientation(it, isPortrait) } }
    DisposableEffect(camera) {
        camera.start()
        onDispose {
            host.dispose()
            camera.stop()
        }
    }
    UIKitView(factory = { host }, modifier = modifier)
}

@OptIn(ExperimentalForeignApi::class)
private class NidPreviewHostView(
    private val preview: AVCaptureVideoPreviewLayer,
    private val onOrientation: (Long?) -> Unit,
) : UIView(frame = CGRectZero.readValue()) {
    private var observer: NSObjectProtocol? = null

    init {
        layer.addSublayer(preview)
        // A 180° turn (landscape left ↔ right, upside-down) keeps the bounds, so layout alone misses it.
        UIDevice.currentDevice.beginGeneratingDeviceOrientationNotifications()
        observer = NSNotificationCenter.defaultCenter.addObserverForName(UIDeviceOrientationDidChangeNotification, null, NSOperationQueue.mainQueue) { _ ->
            // The interface rotates right after the device notification: read it on the next run loop turn.
            dispatch_async(dispatch_get_main_queue()) { report() }
        }
    }

    private fun report() = onOrientation(window?.windowScene?.interfaceOrientation)

    override fun layoutSubviews() {
        super.layoutSubviews()
        preview.frame = bounds
        report()
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()
        if (window != null) report()
    }

    fun dispose() {
        observer?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        observer = null
        UIDevice.currentDevice.endGeneratingDeviceOrientationNotifications()
    }
}

@Composable
internal actual fun rememberIsLowEndDevice(): Boolean = remember { isLowEndDevice() }

/**
 * Low-end: ≤ 2.5 GB of RAM (iPhone 8 / 7 / SE 1st gen and older, older iPads), ≤ 2 CPU cores, or Low
 * Power Mode is on.
 */
internal fun isLowEndDevice(): Boolean {
    val info = NSProcessInfo.processInfo
    if (info.lowPowerModeEnabled) return true
    if (info.physicalMemory < LOW_END_RAM_BYTES) return true
    return info.processorCount <= 2uL
}

private const val LOW_END_RAM_BYTES: ULong = 2_726_297_600uL // 2600 MiB

internal actual fun decodeImageBitmap(bytes: ByteArray, maxSide: Int): ImageBitmap? {
    val image = runCatching { Image.makeFromEncoded(bytes) }.getOrNull() ?: return null
    val long = maxOf(image.width, image.height)
    if (long <= maxSide) return image.toComposeImageBitmap()
    val s = maxSide.toFloat() / long
    val w = maxOf(1, (image.width * s).toInt()); val h = maxOf(1, (image.height * s).toInt())
    val surface = Surface.makeRasterN32Premul(w, h)
    surface.canvas.drawImageRect(image, Rect.makeWH(w.toFloat(), h.toFloat()))
    val scaled = surface.makeImageSnapshot()
    image.close(); surface.close()
    return scaled.toComposeImageBitmap()
}

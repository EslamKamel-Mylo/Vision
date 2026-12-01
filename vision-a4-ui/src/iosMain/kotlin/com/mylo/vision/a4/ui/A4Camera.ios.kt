package com.mylo.vision.a4.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.viewinterop.UIKitView
import com.mylo.vision.a4.api.A4ContractScanner
import com.mylo.vision.a4.model.ContractScannerError
import com.mylo.vision.image.LumaFrame
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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
import platform.AVFoundation.AVCaptureExposureModeContinuousAutoExposure
import platform.AVFoundation.AVCaptureFocusModeContinuousAutoFocus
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
import platform.AVFoundation.AVCaptureVideoOrientationPortrait
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.defaultDeviceWithDeviceType
import platform.AVFoundation.exposureMode
import platform.AVFoundation.exposurePointOfInterest
import platform.AVFoundation.fileDataRepresentation
import platform.AVFoundation.focusMode
import platform.AVFoundation.focusPointOfInterest
import platform.AVFoundation.hasTorch
import platform.AVFoundation.isExposurePointOfInterestSupported
import platform.AVFoundation.isFocusPointOfInterestSupported
import platform.AVFoundation.requestAccessForMediaType
import platform.AVFoundation.torchMode
import platform.CoreGraphics.CGPoint
import platform.CoreGraphics.CGPointMake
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
import platform.UIKit.UIView
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create
import platform.posix.memcpy

/**
 * AVFoundation driver for the A4 scanner: `AVCaptureVideoDataOutput` (NV12, `alwaysDiscardsLateVideoFrames`,
 * serial background queue → latest-frame strategy) feeds the Y plane to the scanner;
 * `AVCapturePhotoOutput` takes the full-resolution still, kept in memory.
 *
 * @param frameRotationDegrees clockwise rotation making sensor buffers upright: 90 for a portrait UI.
 */
@OptIn(ExperimentalForeignApi::class)
public class A4IosCamera(
    private val scanner: A4ContractScanner,
    private val onError: (ContractScannerError) -> Unit = {},
    public var frameRotationDegrees: Int = 90,
) : A4CameraController {
    private val scope = MainScope()
    private val captureSession = AVCaptureSession()
    private val videoOutput = AVCaptureVideoDataOutput()
    private val photoOutput = AVCapturePhotoOutput()
    private val queue = dispatch_queue_create("com.mylo.vision.a4.analysis", null)
    private var device: AVCaptureDevice? = null
    private var lumaBuffer = ByteArray(0)
    private var configured = false
    private var stopped = false

    private val frameDelegate = A4FrameDelegate { analyze(it) }
    private val photoDelegate = A4PhotoDelegate(
        onPhoto = { bytes -> scanner.onCaptured(bytes) },
        onError = { reason -> scanner.onCaptureFailed(reason) },
    )

    private val _torchAvailable = MutableStateFlow(false)
    override val torchAvailable: StateFlow<Boolean> = _torchAvailable.asStateFlow()
    private val _torchOn = MutableStateFlow(false)
    override val torchOn: StateFlow<Boolean> = _torchOn.asStateFlow()

    public val previewLayer: AVCaptureVideoPreviewLayer by lazy {
        AVCaptureVideoPreviewLayer(session = captureSession).apply { videoGravity = AVLayerVideoGravityResizeAspectFill }
    }

    public fun start() {
        scope.launch { scanner.captureRequests.collect { takeStill() } }
        fun begin() {
            if (stopped) return
            val error = configure()
            if (error != null) return onError(error)
            dispatch_async(queue) { captureSession.startRunning() }
        }
        when (AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)) {
            AVAuthorizationStatusAuthorized -> begin()
            AVAuthorizationStatusNotDetermined -> AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { granted ->
                dispatch_async(dispatch_get_main_queue()) { if (granted) begin() else onError(ContractScannerError.PermissionDenied) }
            }
            else -> onError(ContractScannerError.PermissionDenied)
        }
    }

    private fun configure(): ContractScannerError? {
        if (configured) return null
        val dev = AVCaptureDevice.defaultDeviceWithDeviceType(AVCaptureDeviceTypeBuiltInWideAngleCamera, mediaType = AVMediaTypeVideo, position = AVCaptureDevicePositionBack)
            ?: return ContractScannerError.CameraUnavailable("No camera available")
        val input = AVCaptureDeviceInput.deviceInputWithDevice(dev, null) ?: return ContractScannerError.CameraUnavailable("Cannot open camera")
        device = dev
        captureSession.beginConfiguration()
        captureSession.sessionPreset = AVCaptureSessionPresetPhoto
        if (captureSession.canAddInput(input)) captureSession.addInput(input) else return ContractScannerError.CameraUnavailable("Cannot add input")
        videoOutput.videoSettings = mapOf<Any?, Any?>(kCVPixelBufferPixelFormatTypeKey to NSNumber(unsignedInt = kCVPixelFormatType_420YpCbCr8BiPlanarFullRange))
        videoOutput.alwaysDiscardsLateVideoFrames = true
        videoOutput.setSampleBufferDelegate(frameDelegate, queue)
        if (captureSession.canAddOutput(videoOutput)) captureSession.addOutput(videoOutput)
        if (captureSession.canAddOutput(photoOutput)) captureSession.addOutput(photoOutput)
        captureSession.commitConfiguration()
        _torchAvailable.value = dev.hasTorch
        configured = true
        return null
    }

    private fun analyze(sampleBuffer: CMSampleBufferRef?) {
        if (stopped) return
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
            scanner.analyzeFrame(LumaFrame(width, height, lumaBuffer, stride, frameRotationDegrees, false))
        } finally {
            CVPixelBufferUnlockBaseAddress(pixelBuffer, kCVPixelBufferLock_ReadOnly)
        }
    }

    @Suppress("DEPRECATION")
    private fun takeStill() {
        if (!configured) return scanner.onCaptureFailed("camera not ready")
        photoOutput.connectionWithMediaType(AVMediaTypeVideo)?.let { c ->
            if (c.isVideoOrientationSupported()) c.videoOrientation = AVCaptureVideoOrientationPortrait
        }
        photoOutput.capturePhotoWithSettings(AVCapturePhotoSettings.photoSettings(), photoDelegate)
    }

    override fun setTorch(on: Boolean) {
        val dev = device ?: return
        if (!dev.hasTorch) return
        if (dev.lockForConfiguration(null)) {
            dev.torchMode = if (on) AVCaptureTorchModeOn else AVCaptureTorchModeOff
            dev.unlockForConfiguration()
            _torchOn.value = on
        }
    }

    override fun focusAt(x: Float, y: Float) {
        val dev = device ?: return
        val (w, h) = previewLayer.bounds.useContents { size.width to size.height }
        val p: CValue<CGPoint> = previewLayer.captureDevicePointOfInterestForPoint(CGPointMake(x * w, y * h))
        if (dev.lockForConfiguration(null)) {
            if (dev.isFocusPointOfInterestSupported()) { dev.focusPointOfInterest = p; dev.focusMode = AVCaptureFocusModeContinuousAutoFocus }
            if (dev.isExposurePointOfInterestSupported()) { dev.exposurePointOfInterest = p; dev.exposureMode = AVCaptureExposureModeContinuousAutoExposure }
            dev.unlockForConfiguration()
        }
    }

    public fun stop() {
        stopped = true
        scope.cancel()
        if (_torchOn.value) setTorch(false)
        dispatch_async(queue) { captureSession.stopRunning() }
        lumaBuffer.fill(0)
    }
}

@OptIn(ExperimentalForeignApi::class)
private class A4FrameDelegate(private val onFrame: (CMSampleBufferRef?) -> Unit) : NSObject(), AVCaptureVideoDataOutputSampleBufferDelegateProtocol {
    @ObjCSignatureOverride
    override fun captureOutput(output: AVCaptureOutput, didOutputSampleBuffer: CMSampleBufferRef?, fromConnection: AVCaptureConnection) {
        onFrame(didOutputSampleBuffer)
    }
}

@OptIn(ExperimentalForeignApi::class)
private class A4PhotoDelegate(private val onPhoto: (ByteArray) -> Unit, private val onError: (String) -> Unit) : NSObject(), AVCapturePhotoCaptureDelegateProtocol {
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
public actual fun A4CameraPreview(
    scanner: A4ContractScanner,
    modifier: Modifier,
    options: A4CameraOptions,
    onError: (ContractScannerError) -> Unit,
    onController: (A4CameraController) -> Unit,
) {
    val errorCb = rememberUpdatedState(onError)
    val camera = remember(scanner) { A4IosCamera(scanner, onError = { e -> dispatch_async(dispatch_get_main_queue()) { errorCb.value(e) } }) }
    val controllerCb = rememberUpdatedState(onController)
    DisposableEffect(camera) {
        camera.start()
        controllerCb.value(camera)
        onDispose { camera.stop() }
    }
    UIKitView(factory = { A4PreviewHostView(camera.previewLayer) }, modifier = modifier)
}

@OptIn(ExperimentalForeignApi::class)
private class A4PreviewHostView(private val preview: AVCaptureVideoPreviewLayer) : UIView(frame = CGRectZero.readValue()) {
    init { layer.addSublayer(preview) }

    override fun layoutSubviews() {
        super.layoutSubviews()
        preview.frame = bounds
    }
}

public actual fun decodeImageBitmap(bytes: ByteArray, maxSide: Int): ImageBitmap? {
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

@androidx.compose.runtime.Composable
internal actual fun LightStatusBarContent() {}

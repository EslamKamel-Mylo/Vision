package com.mylo.vision.camera

import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.api.ScanSession
import com.mylo.vision.image.LumaFrame
import com.mylo.vision.model.DocumentDetectionResult
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.ScanError
import com.mylo.vision.model.ScanFeedback
import com.mylo.vision.model.ScanResult
import com.mylo.vision.model.ScannerState
import com.mylo.vision.model.ScannerStatus
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import platform.AVFoundation.AVCaptureConnection
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureDeviceInput
import platform.AVFoundation.AVCaptureDevicePositionBack
import platform.AVFoundation.AVCaptureDevicePositionFront
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInWideAngleCamera
import platform.AVFoundation.AVCaptureOutput
import platform.AVFoundation.AVCapturePhoto
import platform.AVFoundation.AVCapturePhotoCaptureDelegateProtocol
import platform.AVFoundation.AVCapturePhotoOutput
import platform.AVFoundation.AVCapturePhotoSettings
import platform.AVFoundation.AVCaptureSession
import platform.AVFoundation.AVCaptureSessionPresetPhoto
import platform.AVFoundation.AVCaptureVideoDataOutput
import platform.AVFoundation.AVCaptureVideoDataOutputSampleBufferDelegateProtocol
import platform.AVFoundation.AVCaptureVideoOrientationPortrait
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVAuthorizationStatusNotDetermined
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.fileDataRepresentation
import platform.AVFoundation.defaultDeviceWithDeviceType
import platform.AVFoundation.requestAccessForMediaType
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
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create
import platform.posix.memcpy

/**
 * AVFoundation implementation of [CameraScanner].
 *
 * - `AVCaptureVideoDataOutput` (NV12, `alwaysDiscardsLateVideoFrames`) feeds the Y plane to the
 *   session on a serial background queue: a latest-frame strategy with no queue build-up.
 * - `AVCapturePhotoOutput` takes the high-resolution still; the JPEG/HEIC bytes stay in memory.
 * - Add [previewLayer] to your view hierarchy (or use the Compose `VisionScannerView`).
 *
 * @param frameRotationDegrees clockwise rotation that makes sensor buffers upright. 90 for a
 *   portrait UI with the back camera (the iOS sensor delivers landscape buffers).
 */
@OptIn(ExperimentalForeignApi::class)
public class IosCameraScanner(
    scanner: EgyptianIdScanner,
    requiredSide: DocumentSide? = null,
    private val options: CameraOptions = CameraOptions(),
    public var frameRotationDegrees: Int = 90,
) : CameraScanner {

    private val scope = MainScope()
    override val session: ScanSession = scanner.createSession(scope, requiredSide)
    private val captureSession = AVCaptureSession()
    private val videoOutput = AVCaptureVideoDataOutput()
    private val photoOutput = AVCapturePhotoOutput()
    private val queue = dispatch_queue_create("com.mylo.vision.analysis", null)
    private var lumaBuffer = ByteArray(0)
    private var configured = false
    private var collectors: Job? = null

    private val frameDelegate = FrameDelegate { analyze(it) }
    private val photoDelegate = PhotoDelegate(
        onPhoto = { bytes -> session.onCaptured(bytes) },
        onError = { reason -> session.onCaptureFailed(reason) },
    )

    /** Live preview layer bound to the capture session. */
    public val previewLayer: AVCaptureVideoPreviewLayer by lazy {
        AVCaptureVideoPreviewLayer(session = captureSession).apply { videoGravity = AVLayerVideoGravityResizeAspectFill }
    }

    override fun startScanning(
        onStateChanged: (ScannerStatus) -> Unit,
        onDocumentDetected: (DocumentDetectionResult) -> Unit,
        onResult: (ScanResult) -> Unit,
    ) {
        collectors?.cancel()
        collectors = scope.launch {
            launch { session.status.collect { onStateChanged(it) } }
            launch { session.detections.filterNotNull().collect { onDocumentDetected(it) } }
            launch { session.results.collect { onResult(it) } }
            launch { session.captureRequests.collect { takeStill() } }
        }
        fun fail(e: ScanError) {
            onStateChanged(ScannerStatus(ScannerState.ERROR, ScanFeedback.FAILED, error = e))
            onResult(ScanResult.Failure(e))
        }
        fun begin() {
            val error = configure()
            if (error != null) return fail(error)
            session.start()
            dispatch_async(queue) { captureSession.startRunning() }
        }
        when (AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)) {
            AVAuthorizationStatusAuthorized -> begin()
            AVAuthorizationStatusNotDetermined -> AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { granted ->
                dispatch_async(dispatch_get_main_queue()) { if (granted) begin() else fail(ScanError.PermissionDenied) }
            }
            else -> fail(ScanError.PermissionDenied)
        }
    }

    private fun configure(): ScanError? {
        if (configured) return null
        val position = if (options.useFrontCamera) AVCaptureDevicePositionFront else AVCaptureDevicePositionBack
        val device = AVCaptureDevice.defaultDeviceWithDeviceType(AVCaptureDeviceTypeBuiltInWideAngleCamera, mediaType = AVMediaTypeVideo, position = position)
            ?: return ScanError.CameraUnavailable("No camera available")
        val input = AVCaptureDeviceInput.deviceInputWithDevice(device, null) ?: return ScanError.CameraUnavailable("Cannot open camera")
        captureSession.beginConfiguration()
        captureSession.sessionPreset = AVCaptureSessionPresetPhoto
        if (captureSession.canAddInput(input)) captureSession.addInput(input) else return ScanError.CameraUnavailable("Cannot add input")
        videoOutput.videoSettings = mapOf<Any?, Any?>(kCVPixelBufferPixelFormatTypeKey to NSNumber(unsignedInt = kCVPixelFormatType_420YpCbCr8BiPlanarFullRange))
        videoOutput.alwaysDiscardsLateVideoFrames = true
        videoOutput.setSampleBufferDelegate(frameDelegate, queue)
        if (captureSession.canAddOutput(videoOutput)) captureSession.addOutput(videoOutput)
        if (captureSession.canAddOutput(photoOutput)) captureSession.addOutput(photoOutput)
        captureSession.commitConfiguration()
        configured = true
        return null
    }

    private fun analyze(sampleBuffer: CMSampleBufferRef?) {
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
            session.analyzeFrame(LumaFrame(width, height, lumaBuffer, stride, frameRotationDegrees, options.useFrontCamera))
        } finally {
            CVPixelBufferUnlockBaseAddress(pixelBuffer, kCVPixelBufferLock_ReadOnly)
        }
    }

    @Suppress("DEPRECATION")
    private fun takeStill() {
        photoOutput.connectionWithMediaType(AVMediaTypeVideo)?.let { c ->
            if (c.isVideoOrientationSupported()) c.videoOrientation = AVCaptureVideoOrientationPortrait
        }
        photoOutput.capturePhotoWithSettings(AVCapturePhotoSettings.photoSettings(), photoDelegate)
    }

    override fun restart() {
        session.restart()
    }

    override fun stop() {
        collectors?.cancel()
        dispatch_async(queue) { captureSession.stopRunning() }
        session.close()
        lumaBuffer.fill(0)
        scope.cancel()
    }
}

@OptIn(ExperimentalForeignApi::class)
private class FrameDelegate(private val onFrame: (CMSampleBufferRef?) -> Unit) :
    NSObject(), AVCaptureVideoDataOutputSampleBufferDelegateProtocol {
    @ObjCSignatureOverride
    override fun captureOutput(output: AVCaptureOutput, didOutputSampleBuffer: CMSampleBufferRef?, fromConnection: AVCaptureConnection) {
        onFrame(didOutputSampleBuffer)
    }
}

@OptIn(ExperimentalForeignApi::class)
private class PhotoDelegate(
    private val onPhoto: (ByteArray) -> Unit,
    private val onError: (String) -> Unit,
) : NSObject(), AVCapturePhotoCaptureDelegateProtocol {
    @ObjCSignatureOverride
    override fun captureOutput(output: AVCapturePhotoOutput, didFinishProcessingPhoto: AVCapturePhoto, error: NSError?) {
        if (error != null) return onError(error.localizedDescription)
        val data = didFinishProcessingPhoto.fileDataRepresentation() ?: return onError("No photo data")
        val bytes = ByteArray(data.length.toInt())
        if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
        onPhoto(bytes)
    }
}

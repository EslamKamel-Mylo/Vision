package com.mylo.vision.camera

import com.mylo.vision.api.ScanSession
import com.mylo.vision.model.DocumentDetectionResult
import com.mylo.vision.model.ScanResult
import com.mylo.vision.model.ScannerStatus

/**
 * Option A of the SDK: a ready-to-use camera driver that feeds a [ScanSession] and performs the
 * high-resolution auto-capture. Platform implementations: `AndroidCameraScanner` (CameraX) and
 * `IosCameraScanner` (AVFoundation).
 */
public interface CameraScanner {
    public val session: ScanSession

    /**
     * Starts the camera and the scan. Callbacks are invoked on the main thread.
     * @param onDocumentDetected called for every analysed frame where a card was found (throttled by the camera rate).
     */
    public fun startScanning(
        onStateChanged: (ScannerStatus) -> Unit = {},
        onDocumentDetected: (DocumentDetectionResult) -> Unit = {},
        onResult: (ScanResult) -> Unit,
    )

    /** Scans again (e.g. after SUCCESS, or to scan the other side). */
    public fun restart()

    /** Stops the camera and releases buffers. */
    public fun stop()
}

/** Camera tuning shared by both platforms. */
public data class CameraOptions(
    /**
     * Analysis stream size (landscape sensor orientation, 4:3). 1280x960 is downscaled 2x to the
     * 640 px analysis image; larger streams only cost copy/downscale time.
     */
    val analysisWidth: Int = 1280,
    val analysisHeight: Int = 960,
    /** Still capture size (4:3, closest lower). ~5 MP keeps capture/decoding fast on all devices. */
    val captureWidth: Int = 2592,
    val captureHeight: Int = 1944,
    /** Use the front camera (mirrored preview/analysis). Back camera is recommended for documents. */
    val useFrontCamera: Boolean = false,
    /** Turn the torch on automatically is left to the host app; this only enables tap-to-focus support. */
    val continuousAutofocus: Boolean = true,
)

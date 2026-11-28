package com.mylo.vision.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.camera.CameraScanner
import com.mylo.vision.camera.IosCameraScanner
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.ScanResult
import com.mylo.vision.model.ScannerState
import com.mylo.vision.model.ScannerStatus
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import kotlinx.cinterop.readValue
import platform.CoreGraphics.CGRectZero
import platform.UIKit.UIView

@OptIn(ExperimentalForeignApi::class)
@Composable
public actual fun VisionScannerView(
    scanner: EgyptianIdScanner,
    onResult: (ScanResult) -> Unit,
    modifier: Modifier,
    requiredSide: DocumentSide?,
    showDebugCorners: Boolean,
    onStateChanged: (ScannerStatus) -> Unit,
    onScannerReady: (CameraScanner) -> Unit,
) {
    val camera = remember(scanner, requiredSide) { IosCameraScanner(scanner, requiredSide) }
    var status by remember { mutableStateOf(ScannerStatus(ScannerState.INITIALIZING)) }
    val resultCb by rememberUpdatedState(onResult)
    val stateCb by rememberUpdatedState(onStateChanged)
    val readyCb by rememberUpdatedState(onScannerReady)

    DisposableEffect(camera) {
        camera.startScanning(onStateChanged = { status = it; stateCb(it) }, onResult = { resultCb(it) })
        readyCb(camera)
        onDispose { camera.stop() }
    }
    Box(modifier) {
        UIKitView(factory = { PreviewHostView(camera.previewLayer) }, modifier = Modifier.fillMaxSize())
        ScannerOverlay(status, showDebugCorners = showDebugCorners)
    }
}

/** Keeps the preview layer sized to the view. */
@OptIn(ExperimentalForeignApi::class)
private class PreviewHostView(private val preview: AVCaptureVideoPreviewLayer) : UIView(frame = CGRectZero.readValue()) {
    init { layer.addSublayer(preview) }

    override fun layoutSubviews() {
        super.layoutSubviews()
        preview.frame = bounds
    }
}

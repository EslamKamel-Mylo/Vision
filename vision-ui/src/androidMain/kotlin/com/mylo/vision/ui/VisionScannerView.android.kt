package com.mylo.vision.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.camera.view.PreviewView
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.LifecycleOwner
import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.camera.AndroidCameraScanner
import com.mylo.vision.camera.CameraScanner
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.ScanResult
import com.mylo.vision.model.ScannerState
import com.mylo.vision.model.ScannerStatus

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
    val context = LocalContext.current
    val lifecycleOwner = remember(context) { context.findLifecycleOwner() }
    val previewView = remember(context) { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    var status by remember { mutableStateOf(ScannerStatus(ScannerState.INITIALIZING)) }
    val resultCb by rememberUpdatedState(onResult)
    val stateCb by rememberUpdatedState(onStateChanged)
    val readyCb by rememberUpdatedState(onScannerReady)

    DisposableEffect(scanner, requiredSide, lifecycleOwner) {
        val camera = AndroidCameraScanner(context, lifecycleOwner, scanner, previewView, requiredSide)
        camera.startScanning(
            onStateChanged = { status = it; stateCb(it) },
            onResult = { resultCb(it) },
        )
        readyCb(camera)
        onDispose { camera.stop() }
    }

    Box(modifier) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        ScannerOverlay(status, showDebugCorners = showDebugCorners)
    }
}

private fun Context.findLifecycleOwner(): LifecycleOwner {
    var c: Context? = this
    while (c != null) {
        if (c is LifecycleOwner) return c
        c = (c as? ContextWrapper)?.baseContext
    }
    error("VisionScannerView must be hosted in a LifecycleOwner (e.g. ComponentActivity)")
}

package com.mylo.vision.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.camera.CameraScanner
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.ScanResult
import com.mylo.vision.model.ScannerStatus

/**
 * Ready-made scanner screen: full-bleed camera preview + status overlay. Fully automatic: no
 * shutter button and no alignment frame. Requires the camera permission to be granted already
 * (permission UX is the host app's responsibility).
 *
 * @param onScannerReady gives access to the underlying [CameraScanner] (restart, torch...).
 */
@Composable
public expect fun VisionScannerView(
    scanner: EgyptianIdScanner,
    onResult: (ScanResult) -> Unit,
    modifier: Modifier = Modifier,
    requiredSide: DocumentSide? = null,
    showDebugCorners: Boolean = false,
    onStateChanged: (ScannerStatus) -> Unit = {},
    onScannerReady: (CameraScanner) -> Unit = {},
)

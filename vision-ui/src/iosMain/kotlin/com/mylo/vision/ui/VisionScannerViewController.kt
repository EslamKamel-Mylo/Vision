package com.mylo.vision.ui

import androidx.compose.ui.window.ComposeUIViewController
import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.ScanResult
import platform.UIKit.UIViewController

/**
 * UIKit/SwiftUI entry point:
 * ```swift
 * let scanner = EgyptianIdScanner.companion.create(block: { _ in })
 * let vc = VisionScannerViewControllerKt.VisionScannerViewController(scanner: scanner, requiredSide: nil, showDebugCorners: false) { result in ... }
 * ```
 * Requires `NSCameraUsageDescription` in Info.plist.
 */
public fun VisionScannerViewController(
    scanner: EgyptianIdScanner,
    requiredSide: DocumentSide?,
    showDebugCorners: Boolean,
    onResult: (ScanResult) -> Unit,
): UIViewController = ComposeUIViewController {
    VisionScannerView(scanner = scanner, onResult = onResult, requiredSide = requiredSide, showDebugCorners = showDebugCorners)
}

/** Convenience for Swift: scanner with default configuration. */
public fun createDefaultScanner(): EgyptianIdScanner = EgyptianIdScanner.create()

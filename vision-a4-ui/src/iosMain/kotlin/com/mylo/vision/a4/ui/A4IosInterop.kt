package com.mylo.vision.a4.ui

import androidx.compose.ui.window.ComposeUIViewController
import com.mylo.vision.a4.api.A4ContractScannerConfig
import com.mylo.vision.a4.model.DocumentOutputMode
import com.mylo.vision.a4.model.ScannedContract
import com.mylo.vision.a4.model.ScannedPage
import com.mylo.vision.a4.pdf.PdfDestination
import com.mylo.vision.a4.pdf.PdfExportConfig
import com.mylo.vision.a4.pdf.PdfExporter
import com.mylo.vision.a4.storage.PageStorage
import com.mylo.vision.a4.storage.cachesDirectory
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.create
import platform.UIKit.UIViewController

/**
 * UIKit / SwiftUI entry point:
 * ```swift
 * let vc = A4IosInteropKt.A4ContractScannerViewController(
 *     config: A4IosInteropKt.defaultContractConfig(mode: "COLOR"),
 *     onCompleted: { contract in ... }, onCancelled: { ... })
 * ```
 * Requires `NSCameraUsageDescription` in Info.plist.
 */
public fun A4ContractScannerViewController(
    config: A4ContractScannerConfig,
    onCompleted: (ScannedContract) -> Unit,
    onCancelled: () -> Unit,
): UIViewController = ComposeUIViewController {
    A4ContractScannerView(config = config, onContractCompleted = onCompleted, onCancel = onCancelled)
}

/**
 * **Testing/demo only** (Simulator): the scanner with the photos (PNG/JPEG, sorted by name) in
 * [photosDirectory] played as the live camera; tap the preview to show the next photo. Returns the
 * normal scanner when the folder has no photos.
 */
@OptIn(ExperimentalForeignApi::class)
public fun A4ContractScannerDemoViewController(
    config: A4ContractScannerConfig,
    photosDirectory: String,
    onCompleted: (ScannedContract) -> Unit,
    onCancelled: () -> Unit,
): UIViewController {
    val fm = platform.Foundation.NSFileManager.defaultManager
    val names = (fm.contentsOfDirectoryAtPath(photosDirectory, null) ?: emptyList<Any?>()).mapNotNull { it as? String }
        .filter { n -> n.lowercase().let { it.endsWith(".png") || it.endsWith(".jpg") || it.endsWith(".jpeg") } }.sorted()
    val photos = names.mapNotNull { n ->
        val data = fm.contentsAtPath("$photosDirectory/$n") ?: return@mapNotNull null
        ByteArray(data.length.toInt()).also { b -> if (b.isNotEmpty()) b.usePinned { platform.posix.memcpy(it.addressOf(0), data.bytes, data.length) } }
    }
    if (photos.isEmpty()) return A4ContractScannerViewController(config, onCompleted, onCancelled)
    return ComposeUIViewController {
        A4ContractScannerView(config = config, onContractCompleted = onCompleted, onCancel = onCancelled, cameraOptions = A4CameraOptions(simulatedPhotos = photos))
    }
}

/** Default configuration with pages stored in `Library/Caches/a4-contracts`. [mode]: COLOR, GRAYSCALE or DOCUMENT. */
public fun defaultContractConfig(mode: String): A4ContractScannerConfig =
    A4ContractScannerConfig(outputMode = DocumentOutputMode.valueOf(mode), storage = PageStorage.cachesDirectory())

private val interopScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** Writes the contract as a PDF to a temporary file off the main thread; [onDone] gets the path (or null on error) on the main thread. */
public fun exportContractPdf(contract: ScannedContract, fileName: String, onDone: (String?) -> Unit) {
    interopScope.launch {
        val path = withContext(Dispatchers.Default) {
            runCatching {
                val p = NSTemporaryDirectory().trimEnd('/') + "/" + fileName
                PdfExporter().export(contract.pages, PdfExportConfig(destination = PdfDestination.File(p))).filePath
            }.getOrNull()
        }
        onDone(path)
    }
}

/** Encoded page image as NSData (e.g. for `UIImage(data:)`). Reads from the page store. */
@OptIn(ExperimentalForeignApi::class)
public fun pageImageData(page: ScannedPage): NSData {
    val bytes = page.image
    return if (bytes.isEmpty()) NSData() else bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.convert()) }
}

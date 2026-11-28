package com.mylo.vision.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.window.ComposeUIViewController
import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.image.RgbImage
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.ScanResult
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import platform.Foundation.NSData
import platform.UIKit.UIViewController
import platform.posix.memcpy

/** UIKit entry point for [SimulatedScannerView] (testing/demo only, e.g. in the iOS Simulator). */
public fun SimulatedScannerViewController(
    scanner: EgyptianIdScanner,
    photo: NSData,
    requiredSide: DocumentSide?,
    showDebugCorners: Boolean,
    onResult: (ScanResult) -> Unit,
): UIViewController {
    val bytes = photo.toByteArray()
    return ComposeUIViewController {
        SimulatedScannerView(scanner, bytes, onResult, requiredSide = requiredSide, showDebugCorners = showDebugCorners)
    }
}

internal actual fun RgbImage.toImageBitmap(): ImageBitmap {
    val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
    val bytes = ByteArray(width * height * 4)
    for (i in 0 until width * height) {
        val p = pixels[i]
        bytes[4 * i] = (p and 0xFF).toByte()
        bytes[4 * i + 1] = ((p shr 8) and 0xFF).toByte()
        bytes[4 * i + 2] = ((p shr 16) and 0xFF).toByte()
        bytes[4 * i + 3] = 0xFF.toByte()
    }
    val bmp = Bitmap()
    bmp.allocPixels(info)
    bmp.installPixels(info, bytes, width * 4)
    return bmp.asComposeImageBitmap()
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val out = ByteArray(length.toInt())
    if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}

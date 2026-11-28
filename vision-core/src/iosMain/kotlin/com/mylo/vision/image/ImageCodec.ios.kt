package com.mylo.vision.image

import com.mylo.vision.model.OutputFormat
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.kCGBitmapByteOrder32Little
import platform.Foundation.NSData
import platform.Foundation.create
import platform.UIKit.UIGraphicsBeginImageContextWithOptions
import platform.UIKit.UIGraphicsEndImageContext
import platform.UIKit.UIGraphicsGetImageFromCurrentImageContext
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIImagePNGRepresentation
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.posix.memcpy

/**
 * iOS codec built on UIKit/CoreGraphics. `UIImage.drawInRect` applies the EXIF orientation, so the
 * decoded pixels are upright.
 */
@OptIn(ExperimentalForeignApi::class)
internal object IosImageCodec : ImageCodec {

    override fun decode(bytes: ByteArray, maxSide: Int): RgbImage {
        val data = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.convert()) }
        val image = UIImage.imageWithData(data) ?: error("Unsupported image format")
        val (w0, h0) = image.size.useContents { width to height }
        val scale = minOf(1.0, maxSide / maxOf(w0, h0))
        val w = (w0 * scale).toInt().coerceAtLeast(1)
        val h = (h0 * scale).toInt().coerceAtLeast(1)
        // Redraw (applies orientation + scaling), then read BGRA pixels.
        UIGraphicsBeginImageContextWithOptions(CGSizeMake(w.toDouble(), h.toDouble()), true, 1.0)
        image.drawInRect(CGRectMake(0.0, 0.0, w.toDouble(), h.toDouble()))
        val upright = UIGraphicsGetImageFromCurrentImageContext()
        UIGraphicsEndImageContext()
        val cg = upright?.CGImage ?: error("Decoding failed")
        val pixels = IntArray(w * h)
        val cs = CGColorSpaceCreateDeviceRGB()
        pixels.usePinned { pinned ->
            // 32-bit little endian + premultiplied-first alpha == ARGB in an Int (opaque image: no premultiply effect).
            val ctx = CGBitmapContextCreate(
                pinned.addressOf(0), w.convert(), h.convert(), 8u, (w * 4).convert(), cs,
                CGImageAlphaInfo.kCGImageAlphaNoneSkipFirst.value or kCGBitmapByteOrder32Little,
            )
            platform.CoreGraphics.CGContextDrawImage(ctx, CGRectMake(0.0, 0.0, w.toDouble(), h.toDouble()), cg)
            CGContextRelease(ctx)
        }
        CGColorSpaceRelease(cs)
        for (i in pixels.indices) pixels[i] = pixels[i] or (0xFF shl 24)
        return RgbImage(w, h, pixels)
    }

    override fun encode(image: RgbImage, format: OutputFormat, jpegQuality: Int): ByteArray {
        val cs = CGColorSpaceCreateDeviceRGB()
        val ui: UIImage = image.pixels.usePinned { pinned ->
            val ctx = CGBitmapContextCreate(
                pinned.addressOf(0), image.width.convert(), image.height.convert(), 8u, (image.width * 4).convert(), cs,
                CGImageAlphaInfo.kCGImageAlphaNoneSkipFirst.value or kCGBitmapByteOrder32Little,
            )
            val cg = CGBitmapContextCreateImage(ctx)
            CGContextRelease(ctx)
            UIImage.imageWithCGImage(cg).also { CGImageRelease(cg) }
        }
        CGColorSpaceRelease(cs)
        val data = (if (format == OutputFormat.PNG) UIImagePNGRepresentation(ui) else UIImageJPEGRepresentation(ui, jpegQuality / 100.0))
            ?: error("Encoding failed")
        val out = ByteArray(data.length.toInt())
        if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
        return out
    }
}

public actual fun platformImageCodec(): ImageCodec = IosImageCodec

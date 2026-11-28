package com.mylo.vision.image

import com.mylo.vision.model.OutputFormat

/** Platform image decoding/encoding. Implementations must honour EXIF orientation when decoding. */
public interface ImageCodec {
    /**
     * Decodes [bytes] (JPEG/PNG/HEIC where supported) into an upright image whose longest side is at
     * most [maxSide] (downsampled while decoding when possible to bound memory).
     */
    public fun decode(bytes: ByteArray, maxSide: Int): RgbImage

    public fun encode(image: RgbImage, format: OutputFormat, jpegQuality: Int): ByteArray
}

/** The platform default codec (Android: BitmapFactory/ExifInterface, iOS: UIKit/CoreGraphics, JVM: ImageIO). */
public expect fun platformImageCodec(): ImageCodec

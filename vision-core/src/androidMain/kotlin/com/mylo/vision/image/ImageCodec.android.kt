package com.mylo.vision.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import com.mylo.vision.model.OutputFormat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Android codec: downsamples while decoding (inSampleSize) and applies EXIF orientation. */
internal object AndroidImageCodec : ImageCodec {
    override fun decode(bytes: ByteArray, maxSide: Int): RgbImage {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Unsupported image format" }
        // Decode at a power-of-two reduction as long as the result keeps >= 60% of maxSide: decoding a
        // 12 MP capture at half size is ~4x less work and memory, and still leaves the card > 1000 px wide.
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide * 0.6f) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: error("Decoding failed")
        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
        }
        val longest = maxOf(bmp.width, bmp.height)
        if (longest > maxSide) { val s = maxSide.toFloat() / longest; m.postScale(s, s) }
        if (!m.isIdentity) {
            val t = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (t !== bmp) bmp.recycle()
            bmp = t
        }
        return bitmapToRgb(bmp).also { bmp.recycle() }
    }

    override fun encode(image: RgbImage, format: OutputFormat, jpegQuality: Int): ByteArray {
        val bmp = rgbToBitmap(image)
        val out = ByteArrayOutputStream()
        bmp.compress(if (format == OutputFormat.PNG) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, jpegQuality, out)
        bmp.recycle()
        return out.toByteArray()
    }
}

/** Copies a bitmap into an [RgbImage] (ARGB_8888 layout matches). */
public fun bitmapToRgb(bmp: Bitmap): RgbImage {
    val src = if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false)
    val px = IntArray(src.width * src.height)
    src.getPixels(px, 0, src.width, 0, 0, src.width, src.height)
    if (src !== bmp) src.recycle()
    return RgbImage(src.width, src.height, px)
}

public fun rgbToBitmap(img: RgbImage): Bitmap = Bitmap.createBitmap(img.pixels, img.width, img.height, Bitmap.Config.ARGB_8888)

public actual fun platformImageCodec(): ImageCodec = AndroidImageCodec

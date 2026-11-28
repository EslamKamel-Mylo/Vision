package com.mylo.vision.documents

import com.mylo.vision.a4.processing.DocumentEnhancer
import com.mylo.vision.image.ImageCodec
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.RgbImage
import com.mylo.vision.model.OutputFormat
import kotlin.math.max
import kotlin.math.roundToInt

/** Encoded image plus what was needed to meet the size budget. */
public class BudgetEncoded(public val bytes: ByteArray, public val width: Int, public val height: Int, public val jpegQuality: Int?)

/**
 * Encodes an image so it fits [OutputSpec.maxBytes]: JPEG quality is lowered in steps of 6 from
 * `jpegQuality` to `minJpegQuality`; if it still does not fit, the image is downscaled by 15 % per
 * step (at the minimum quality) until it does. PNG is only downscaled. Readability is preferred over
 * size: quality never goes below `minJpegQuality`.
 */
public object BudgetEncoder {
    public fun encode(image: RgbImage, spec: OutputSpec, codec: ImageCodec): BudgetEncoded {
        var img = spec.maxLongSide?.let { DocumentEnhancer.fit(image, it) } ?: image
        val limit = spec.maxBytes
        try {
            if (spec.format == EncodedFormat.PNG) {
                var bytes = codec.encode(img, OutputFormat.PNG, 100)
                while (limit != null && bytes.size > limit && max(img.width, img.height) > 256) {
                    img = shrink(img, image)
                    bytes = codec.encode(img, OutputFormat.PNG, 100)
                }
                return BudgetEncoded(bytes, img.width, img.height, null)
            }
            var q = spec.jpegQuality
            var bytes = codec.encode(img, OutputFormat.JPEG, q)
            if (limit == null) return BudgetEncoded(bytes, img.width, img.height, q)
            while (bytes.size > limit && q > spec.minJpegQuality) {
                q = max(spec.minJpegQuality, q - 6)
                bytes = codec.encode(img, OutputFormat.JPEG, q)
            }
            while (bytes.size > limit && max(img.width, img.height) > 256) {
                img = shrink(img, image)
                bytes = codec.encode(img, OutputFormat.JPEG, q)
            }
            return BudgetEncoded(bytes, img.width, img.height, q)
        } finally {
            if (img !== image) img.wipe()
        }
    }

    private fun shrink(current: RgbImage, original: RgbImage): RgbImage {
        val w = max(1, (current.width * 0.85f).roundToInt()); val h = max(1, (current.height * 0.85f).roundToInt())
        val next = ImageOps.resize(current, w, h)
        if (current !== original) current.wipe()
        return next
    }
}

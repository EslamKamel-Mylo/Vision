package com.mylo.vision.image

import com.mylo.vision.model.OutputFormat
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/** JVM codec (tests / desktop tooling). EXIF orientation is not applied by ImageIO. */
internal object JvmImageCodec : ImageCodec {
    override fun decode(bytes: ByteArray, maxSide: Int): RgbImage {
        val img = ImageIO.read(ByteArrayInputStream(bytes)) ?: error("Unsupported image format")
        val px = IntArray(img.width * img.height)
        img.getRGB(0, 0, img.width, img.height, px, 0, img.width)
        val rgb = RgbImage(img.width, img.height, px)
        val longest = maxOf(img.width, img.height)
        if (longest <= maxSide) return rgb
        val s = maxSide.toFloat() / longest
        return ImageOps.resize(rgb, (img.width * s).toInt(), (img.height * s).toInt())
    }

    override fun encode(image: RgbImage, format: OutputFormat, jpegQuality: Int): ByteArray {
        val b = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
        b.setRGB(0, 0, image.width, image.height, image.pixels, 0, image.width)
        val out = ByteArrayOutputStream()
        if (format == OutputFormat.PNG) {
            ImageIO.write(b, "png", out)
        } else {
            val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
            val param = writer.defaultWriteParam.apply {
                compressionMode = ImageWriteParam.MODE_EXPLICIT
                compressionQuality = jpegQuality / 100f
            }
            ImageIO.createImageOutputStream(out).use { ios ->
                writer.output = ios
                writer.write(null, IIOImage(b, null, null), param)
            }
            writer.dispose()
        }
        return out.toByteArray()
    }
}

public actual fun platformImageCodec(): ImageCodec = JvmImageCodec

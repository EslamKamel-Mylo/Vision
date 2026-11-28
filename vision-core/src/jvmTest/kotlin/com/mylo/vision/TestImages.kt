package com.mylo.vision

import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.RgbImage
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.Quad
import java.awt.BasicStroke
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Helpers for image-based tests. Real ID images are never stored in the repo. */
object TestImages {
    val datasetDir: File? = System.getProperty("nid.dataset.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }
    val debugDir: File? = System.getProperty("nid.debug.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.also { it.mkdirs() }

    data class Sample(val file: File, val expectedSide: DocumentSide, val name: String)

    /** All photos below [datasetDir]; expected side from the file name (front/back). OCR results are skipped. */
    fun samples(): List<Sample> {
        val dir = datasetDir ?: return emptyList()
        return dir.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png") && !it.name.contains("result") }
            .map {
                val n = it.name.lowercase()
                val side = when {
                    "front" in n -> DocumentSide.FRONT
                    "back" in n -> DocumentSide.BACK
                    else -> DocumentSide.UNKNOWN
                }
                Sample(it, side, it.relativeTo(dir).path.replace(File.separatorChar, '_'))
            }
            .sortedBy { it.name }
            .toList()
    }

    fun load(file: File): RgbImage = fromBuffered(ImageIO.read(file) ?: error("Cannot decode $file"))

    fun fromBuffered(img: BufferedImage): RgbImage {
        val w = img.width; val h = img.height
        val px = IntArray(w * h)
        img.getRGB(0, 0, w, h, px, 0, w)
        return RgbImage(w, h, px)
    }

    fun toBuffered(img: RgbImage): BufferedImage {
        val b = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
        b.setRGB(0, 0, img.width, img.height, img.pixels, 0, img.width)
        return b
    }

    fun toBuffered(img: GrayImage): BufferedImage {
        val b = BufferedImage(img.width, img.height, BufferedImage.TYPE_BYTE_GRAY)
        b.raster.setDataElements(0, 0, img.width, img.height, img.data.copyOf(img.width * img.height))
        return b
    }

    fun saveDebug(name: String, img: BufferedImage) {
        val dir = debugDir ?: return
        ImageIO.write(img, "png", File(dir, "$name.png"))
    }

    fun overlay(img: RgbImage, quadPx: Quad?, label: String, color: Color = Color.GREEN): BufferedImage {
        val b = toBuffered(img)
        val g = b.createGraphics()
        g.stroke = BasicStroke(3f)
        if (quadPx != null) {
            val c = quadPx.corners
            g.color = color
            for (i in 0 until 4) g.drawLine(c[i].x.toInt(), c[i].y.toInt(), c[(i + 1) % 4].x.toInt(), c[(i + 1) % 4].y.toInt())
            g.color = Color.RED
            g.fillOval(c[0].x.toInt() - 6, c[0].y.toInt() - 6, 12, 12) // document top-left
        }
        g.color = Color.YELLOW
        g.font = g.font.deriveFont(22f)
        g.drawString(label, 10, 30)
        g.dispose()
        return b
    }
}

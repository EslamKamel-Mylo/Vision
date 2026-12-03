package com.mylo.vision.a4

import com.mylo.vision.a4.processing.A4CropResult
import com.mylo.vision.a4.processing.A4PageCropper
import com.mylo.vision.a4.quality.PageQualityMetrics
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.RgbImage
import java.io.File
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue
import com.mylo.vision.a4.model.PageQualityIssue

/**
 * Shaky captures. [captureCheck]: every real photo, through the real cropper, must pass the still-capture
 * sharpness check, and the same photos with synthetic hand-shake (linear motion blur of a share of the
 * page's long side, horizontal / vertical / diagonal) are counted as refused or not.
 * [blurLevels] (diagnostic): blur level of real contract captures vs shaken copies at several measuring scales.
 * `-Pa4.dataset.dir=<folder>`; skipped otherwise.
 *
 * Diagnostic: blur level of real contract captures vs the same pages with synthetic hand-shake (linear
 * motion blur), at several measuring scales. `-Pa4.dataset.dir=<folder>`; skipped otherwise.
 */
class StillSharpnessCalibrationTest {
    @Test fun blurLevels() {
        val dir = System.getProperty("a4.dataset.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }
            ?: run { println("a4.dataset.dir not set; skipping"); return }
        val cropper = A4PageCropper()
        val lengths = floatArrayOf(0f, 0.1f, 0.2f, 0.3f, 0.4f, 0.6f, 0.8f) // % of the page long side
        val scales = intArrayOf(800, 1200)
        // results[scale][length] -> list of levels
        val res = Array(scales.size) { Array(lengths.size) { ArrayList<Float>() } }
        val files = dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png") && "neg" !in it.name.lowercase() }.sortedBy { it.path }.toList()
        for ((i, f) in files.withIndex()) {
            val r = cropper.crop(f.readBytes(), enforceQuality = false)
            if (r !is A4CropResult.Success) continue
            val b = r.page.pageBounds
            val full = r.page.image
            val tight = crop(full, b.left.roundToInt(), b.top.roundToInt(), b.right.roundToInt(), b.bottom.roundToInt())
            full.wipe()
            val line = StringBuilder("${f.name} ${tight.width}x${tight.height}:")
            for ((si, s) in scales.withIndex()) {
                val page = fit(tight, s).toGray()
                for ((li, l) in lengths.withIndex()) {
                    val ls = l / 100f * maxOf(page.height, page.width)
                    // Worst case of the two directions (the one the metric sees least).
                    val v = if (l == 0f) PageQualityMetrics.blurLevel(page) else minOf(
                        PageQualityMetrics.blurLevel(motionBlur(page, ls, diagonal = false)),
                        PageQualityMetrics.blurLevel(motionBlur(page, ls, diagonal = true)))
                    res[si][li] += v
                    if (s == 1200) line.append(" ${l}%=${"%.3f".format(v)}")
                }
            }
            println(line)
            tight.wipe()
        }
        for ((si, s) in scales.withIndex()) {
            println("scale $s:")
            for ((li, l) in lengths.withIndex()) {
                val v = res[si][li].sorted()
                if (v.isEmpty()) continue
                fun p(q: Float) = v[((v.size - 1) * q).roundToInt()]
                println("  shake ${l}%: n=${v.size} min=${"%.3f".format(v.first())} p10=${"%.3f".format(p(0.1f))} median=${"%.3f".format(p(0.5f))} p90=${"%.3f".format(p(0.9f))} max=${"%.3f".format(v.last())}")
            }
        }
    }

    @Test fun captureCheck() {
        val dir = System.getProperty("a4.dataset.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }
            ?: run { println("a4.dataset.dir not set; skipping"); return }
        val cropper = A4PageCropper()
        val shakes = floatArrayOf(0.3f, 0.45f, 0.6f, 0.8f)
        val refused = IntArray(shakes.size); var n = 0
        val sharpRefused = ArrayList<String>()
        val files = dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png") && "neg" !in it.name.lowercase() }.sortedBy { it.path }.toList()
        for ((i, f) in files.withIndex()) {
            val buffered = javax.imageio.ImageIO.read(f) ?: continue
            val px = IntArray(buffered.width * buffered.height)
            buffered.getRGB(0, 0, buffered.width, buffered.height, px, 0, buffered.width)
            val img = RgbImage(buffered.width, buffered.height, px)
            val clean = cropper.crop(img, enforceQuality = false) as? A4CropResult.Success ?: continue
            n++
            val c = clean.page.quadPx.corners
            val pageLong = (0 until 4).maxOf { c[it].distanceTo(c[(it + 1) % 4]) }
            val line = StringBuilder("${f.name}: sharp=${"%.2f".format(clean.page.quality.sharpnessScore)}")
            if (PageQualityIssue.BLURRY in clean.page.quality.issues) sharpRefused += f.name
            clean.page.image.wipe()
            for ((si, sh) in shakes.withIndex()) {
                val shaken = shakeRgb(img, sh / 100f * pageLong, i % 3)
                val r = cropper.crop(shaken, enforceQuality = false)
                val blurry = r is A4CropResult.Success && PageQualityIssue.BLURRY in r.page.quality.issues
                if (blurry) refused[si]++
                line.append(" ${sh}%=${if (r is A4CropResult.Success) "%.2f".format(r.page.quality.sharpnessScore) else "nopage"}${if (blurry) "✗" else ""}")
                (r as? A4CropResult.Success)?.page?.image?.wipe(); shaken.wipe()
            }
            println(line)
            img.wipe()
        }
        println("still capture check: real photos refused as blurry ${sharpRefused.size}/$n")
        for ((si, sh) in shakes.withIndex()) println("  shake $sh% of the page: refused ${refused[si]}/$n")
        assertTrue(sharpRefused.isEmpty(), "real photos refused as blurry: $sharpRefused")
    }

    /**
     * Part of the page smeared: each real photo with hand-shake (0.45 % of the page's long side) on one
     * area only (a quarter of the page's width × half its height, each corner in turn; the page's other
     * parts untouched). Prints the refusal rate per document type (KYC / PN / C1 / C2).
     */
    @Test fun partialShakeCheck() {
        val dir = System.getProperty("a4.dataset.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }
            ?: run { println("a4.dataset.dir not set; skipping"); return }
        val cropper = A4PageCropper()
        val typeRe = Regex("_(KYC|PN|C1|C2)_")
        val refused = HashMap<String, Int>(); val total = HashMap<String, Int>()
        val files = dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png") && "neg" !in it.name.lowercase() }.sortedBy { it.path }.toList()
        for ((i, f) in files.withIndex()) {
            val type = typeRe.find(f.name)?.groupValues?.get(1) ?: continue
            val buffered = javax.imageio.ImageIO.read(f) ?: continue
            val px = IntArray(buffered.width * buffered.height)
            buffered.getRGB(0, 0, buffered.width, buffered.height, px, 0, buffered.width)
            val img = RgbImage(buffered.width, buffered.height, px)
            val clean = cropper.crop(img, enforceQuality = false) as? A4CropResult.Success ?: continue
            val c = clean.page.quadPx.corners
            val pageLong = (0 until 4).maxOf { c[it].distanceTo(c[(it + 1) % 4]) }
            val xs = c.map { it.x }; val ys = c.map { it.y }
            val bx0 = xs.min().roundToInt(); val bx1 = xs.max().roundToInt(); val by0 = ys.min().roundToInt(); val by1 = ys.max().roundToInt()
            clean.page.image.wipe()
            val line = StringBuilder("${f.name}:")
            for (corner in 0 until 4) {
                val qw = (bx1 - bx0) / 4; val qh = (by1 - by0) / 2
                val rx0 = if (corner % 2 == 0) bx0 else bx1 - qw; val ry0 = if (corner < 2) by0 else by1 - qh
                val shaken = shakeRgb(img, 0.45f / 100f * pageLong, (i + corner) % 3, rx0, ry0, rx0 + qw, ry0 + qh)
                val r = cropper.crop(shaken, enforceQuality = false)
                val blurry = r is A4CropResult.Success && PageQualityIssue.BLURRY in r.page.quality.issues
                total[type] = (total[type] ?: 0) + 1
                if (blurry) refused[type] = (refused[type] ?: 0) + 1
                line.append(" ${if (r is A4CropResult.Success) "%.2f".format(r.page.quality.sharpnessScore) else "nopage"}${if (blurry) "✗" else ""}")
                (r as? A4CropResult.Success)?.page?.image?.wipe(); shaken.wipe()
            }
            println(line)
            img.wipe()
        }
        for (t in total.keys.sorted()) println("partial shake $t: refused ${refused[t] ?: 0}/${total[t]}")
    }

    /** Motion blur of [length] px on an RGB image: 0 horizontal, 1 vertical, 2 diagonal (integer steps); only inside the given box. */
    private fun shakeRgb(img: RgbImage, length: Float, dir: Int, x0: Int, y0: Int, x1: Int, y1: Int): RgbImage {
        val out = shakeRgb(img, length, dir)
        for (y in 0 until img.height) for (x in 0 until img.width) {
            if (x !in x0 until x1 || y !in y0 until y1) out.pixels[y * img.width + x] = img.pixels[y * img.width + x]
        }
        return out
    }

    /** Motion blur of [length] px on an RGB image: 0 horizontal, 1 vertical, 2 diagonal (integer steps). */
    private fun shakeRgb(img: RgbImage, length: Float, dir: Int): RgbImage {
        val dx = if (dir == 1) 0 else 1; val dy = if (dir == 0) 0 else 1
        val n = maxOf(1, (if (dir == 2) length / 1.4142f else length).roundToInt())
        val w = img.width; val h = img.height
        val out = RgbImage(w, h)
        for (y in 0 until h) for (x in 0 until w) {
            var r = 0; var g = 0; var b = 0
            for (k in 0 until n) {
                val t = k - n / 2
                val sx = (x + t * dx).coerceIn(0, w - 1); val sy = (y + t * dy).coerceIn(0, h - 1)
                val p = img.pixels[sy * w + sx]
                r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
            }
            out.pixels[y * w + x] = (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
        }
        return out
    }

    private fun crop(img: RgbImage, x0: Int, y0: Int, x1: Int, y1: Int): RgbImage {
        val w = (x1 - x0).coerceAtMost(img.width - x0); val h = (y1 - y0).coerceAtMost(img.height - y0)
        val out = RgbImage(w, h)
        for (y in 0 until h) System.arraycopy(img.pixels, (y0 + y) * img.width + x0, out.pixels, y * w, w)
        return out
    }

    private fun fit(img: RgbImage, longSide: Int): RgbImage {
        val l = maxOf(img.width, img.height)
        if (l <= longSide) return img
        val s = longSide.toFloat() / l
        return ImageOps.resize(img, (img.width * s).roundToInt(), (img.height * s).roundToInt())
    }

    /** Linear motion blur of [length] px, horizontal or at 45°. */
    private fun motionBlur(g: GrayImage, length: Float, diagonal: Boolean): GrayImage {
        val n = maxOf(1, (length * 2).roundToInt())
        val out = GrayImage(g.width, g.height)
        val dx = if (diagonal) 0.7071f else 1f; val dy = if (diagonal) 0.7071f else 0f
        for (y in 0 until g.height) for (x in 0 until g.width) {
            var s = 0f
            for (k in 0 until n) {
                val t = (k - (n - 1) / 2f) * length / n
                s += g.sampleLuma(x + t * dx, y + t * dy)
            }
            out[x, y] = (s / n).roundToInt()
        }
        return out
    }
}

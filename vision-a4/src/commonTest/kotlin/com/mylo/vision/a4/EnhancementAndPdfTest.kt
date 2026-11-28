package com.mylo.vision.a4

import com.mylo.vision.a4.capture.PageSignature
import com.mylo.vision.a4.model.DocumentOutputMode
import com.mylo.vision.a4.model.ImageFormat
import com.mylo.vision.a4.model.PageOrientation
import com.mylo.vision.a4.model.PageQuality
import com.mylo.vision.a4.model.TextLineDirection
import com.mylo.vision.a4.pdf.JpegInfo
import com.mylo.vision.a4.pdf.PdfExportConfig
import com.mylo.vision.a4.pdf.PdfExporter
import com.mylo.vision.a4.processing.DocumentEnhancer
import com.mylo.vision.a4.session.ContractSession
import com.mylo.vision.a4.session.NewPage
import com.mylo.vision.image.RgbImage
import com.mylo.vision.image.platformImageCodec
import com.mylo.vision.model.OutputFormat
import com.mylo.vision.model.Quad
import com.mylo.vision.model.Point
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class EnhancementAndPdfTest {
    private val codec = platformImageCodec()

    /** A rectified A4 page (no background), 600 x 849, with text; optional shadow over the left 40 %. */
    private fun page(shadow: Boolean = false, layoutSeed: Int = 0): RgbImage {
        val w = 600; val h = 849
        val g = A4Synthetic.scene(w, h, Quad(Point(0f, 0f), Point(w - 1f, 0f), Point(w - 1f, h - 1f), Point(0f, h - 1f)), layoutSeed = layoutSeed)
        if (shadow) for (y in 0 until h) for (x in 0 until w * 2 / 5) g[x, y] = g[x, y] * 55 / 100
        return A4Synthetic.toRgb(g)
    }

    private fun meanLuma(img: RgbImage, x0: Int, x1: Int, y0: Int, y1: Int, brightOnly: Boolean): Float {
        var s = 0L; var n = 0
        for (y in y0 until y1) for (x in x0 until x1) { val l = RgbImage.luma(img.pixels[y * img.width + x]); if (!brightOnly || l > 100) { s += l; n++ } }
        return s.toFloat() / n
    }

    @Test fun documentModeFlattensShadowAndKeepsInk() {
        val src = page(shadow = true)
        val out = DocumentEnhancer.enhance(src, DocumentOutputMode.DOCUMENT)
        val margin = 30 // page margin area (paper only)
        val leftPaper = meanLuma(out, 5, 60, margin, 849 - margin, brightOnly = true)
        val rightPaper = meanLuma(out, 540, 595, margin, 849 - margin, brightOnly = true)
        println("paper after DOCUMENT: left(shadow)=$leftPaper right=$rightPaper (before: ${meanLuma(src, 5, 60, 30, 819, true)} / ${meanLuma(src, 540, 595, 30, 819, true)})")
        assertTrue(abs(leftPaper - rightPaper) < 12f, "shadow not flattened: $leftPaper vs $rightPaper")
        assertTrue(rightPaper > 240f, "paper not cleaned: $rightPaper")
        // Ink stays dark in both halves.
        var darkLeft = 0; var darkRight = 0
        for (y in 100 until 700) { for (x in 120 until 230) if (RgbImage.luma(out.pixels[y * 600 + x]) < 110) darkLeft++; for (x in 370 until 480) if (RgbImage.luma(out.pixels[y * 600 + x]) < 110) darkRight++ }
        assertTrue(darkLeft > 1000 && darkRight > 1000, "ink lost: $darkLeft / $darkRight")
    }

    @Test fun colorModeKeepsColour() {
        val src = page()
        src.pixels[0] = (0xFF shl 24) or (200 shl 16) or (30 shl 8) or 30 // a red pixel (stamp)
        val out = DocumentEnhancer.enhance(src, DocumentOutputMode.COLOR)
        val p = out.pixels[0]
        assertTrue(((p shr 16) and 0xFF) > ((p shr 8) and 0xFF) + 80, "colour lost")
        val gray = DocumentEnhancer.enhance(src, DocumentOutputMode.GRAYSCALE)
        val q = gray.pixels[0]
        assertEquals((q shr 16) and 0xFF, q and 0xFF)
    }

    @Test fun rotationMapsPixels() {
        val img = RgbImage(3, 2, intArrayOf(1, 2, 3, 4, 5, 6))
        val r90 = DocumentEnhancer.rotate(img, 90)
        assertEquals(2, r90.width); assertEquals(3, r90.height)
        // Clockwise: top-left of the result is the bottom-left of the source.
        assertEquals(listOf(4, 1, 5, 2, 6, 3), r90.pixels.toList())
        val r270 = DocumentEnhancer.rotate(img, 270)
        assertEquals(listOf(3, 6, 2, 5, 1, 4), r270.pixels.toList())
        assertEquals(img.pixels.toList(), DocumentEnhancer.rotate(r90, 270).pixels.toList())
    }

    @Test fun textLineDirection() {
        val p = page()
        assertEquals(TextLineDirection.HORIZONTAL, DocumentEnhancer.textLineDirection(p))
        assertEquals(TextLineDirection.VERTICAL, DocumentEnhancer.textLineDirection(DocumentEnhancer.rotate(p, 90)))
        val blank = RgbImage(600, 849, IntArray(600 * 849) { -1 })
        assertEquals(TextLineDirection.UNKNOWN, DocumentEnhancer.textLineDirection(blank))
    }

    @Test fun signatureSeparatesPagesButNotFrames() {
        val w = 960; val h = 1280
        val q1 = A4Synthetic.rotatedRect(w / 2f, h / 2f, 660f, 660f * sqrt(2f), 0f)
        val q2 = A4Synthetic.rotatedRect(w / 2f + 25f, h / 2f - 15f, 640f, 640f * sqrt(2f), 3f)
        fun sig(q: Quad, seed: Int) = PageSignature.compute(A4Synthetic.scene(w, h, q, layoutSeed = seed), com.mylo.vision.a4.detection.PageCorners.order(q.corners))
        val a = sig(q1, 0)
        val aMoved = sig(q2, 0)
        val others = (1..4).map { PageSignature.correlation(a, sig(q1, it)) }
        val same = PageSignature.correlation(a, aMoved)
        println("signature correlation: same page moved = $same, different pages = $others")
        assertTrue(same > 0.85f, "same page should match: $same")
        assertTrue(others.all { it < 0.80f }, "different pages should not match: $others")
    }

    @Test fun jpegHeaderIsParsed() {
        val jpg = codec.encode(page(), OutputFormat.JPEG, 80)
        val info = assertNotNull(JpegInfo.parse(jpg))
        assertEquals(600, info.width); assertEquals(849, info.height); assertEquals(3, info.components)
        assertEquals(null, JpegInfo.parse(codec.encode(page(), OutputFormat.PNG, 100)))
    }

    @Test fun pdfHasOnePagePerScanAndValidXref() {
        val s = ContractSession(clock = { 0L })
        val q = PageQuality(1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, true, emptySet())
        fun add(img: RgbImage, fmt: ImageFormat) = s.addPage(NewPage(
            codec.encode(img, if (fmt == ImageFormat.PNG) OutputFormat.PNG else OutputFormat.JPEG, 85), img.width, img.height,
            if (img.width > img.height) PageOrientation.LANDSCAPE else PageOrientation.PORTRAIT, q, fmt, DocumentOutputMode.COLOR, byteArrayOf(), TextLineDirection.UNKNOWN,
        ))
        add(page(), ImageFormat.JPEG)
        add(DocumentEnhancer.rotate(page(layoutSeed = 2), 90), ImageFormat.JPEG)
        add(page(layoutSeed = 3), ImageFormat.PNG)
        val result = PdfExporter(codec).export(s.getPages(), PdfExportConfig(maxImageLongSide = 700))
        val pdf = assertNotNull(result.bytes)
        assertEquals(3, result.pageCount)
        PdfChecks.assertValid(pdf, expectedPages = 3)
        val text = pdf.decodeToString()
        assertTrue("/MediaBox [0 0 595.28 841.89]" in text && "/MediaBox [0 0 841.89 595.28]" in text, "page sizes/orientation")
        PdfChecks.save("contract-test.pdf", pdf)
    }
}

/** Structural PDF checks (header, trailer, every xref offset points at its object, page count). */
object PdfChecks {
    fun assertValid(pdf: ByteArray, expectedPages: Int) {
        // Latin-1 view keeps byte offsets == char offsets.
        val s = CharArray(pdf.size) { (pdf[it].toInt() and 0xFF).toChar() }.concatToString()
        assertTrue(s.startsWith("%PDF-1.4"), "header")
        assertTrue(s.trimEnd().endsWith("%%EOF"), "trailer")
        val start = Regex("startxref\\n(\\d+)\\n%%EOF").find(s)!!.groupValues[1].toInt()
        assertTrue(s.startsWith("xref\n", start), "startxref does not point at xref")
        val header = Regex("xref\\n0 (\\d+)\\n").find(s, start)!!
        val count = header.groupValues[1].toInt()
        var p = header.range.last + 1 + 20 // skip free entry
        for (obj in 1 until count) {
            val off = s.substring(p, p + 10).toInt()
            assertTrue(s.startsWith("$obj 0 obj\n", off), "xref entry $obj points at '${s.substring(off, minOf(s.length, off + 12))}'")
            p += 20
        }
        assertEquals(expectedPages, Regex("/Type /Page /").findAll(s).count())
        assertTrue("/Count $expectedPages" in s)
    }

    var saver: ((String, ByteArray) -> Unit)? = null
    fun save(name: String, bytes: ByteArray) { saver?.invoke(name, bytes) }
}

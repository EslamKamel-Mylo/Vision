package com.mylo.vision.documents

import com.mylo.vision.a4.model.DocumentOutputMode
import com.mylo.vision.a4.pdf.JpegInfo
import com.mylo.vision.a4.pdf.PdfExporter
import com.mylo.vision.geometry.Homography
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.RgbImage
import com.mylo.vision.image.platformImageCodec
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.OutputFormat
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DocumentScannerTest {
    private val codec = platformImageCodec()
    private val scanner = DocumentScanner()

    /** A4 sheet with text-like lines on a dark noisy desk (synthetic; real photos are tested in vision-a4). */
    private fun a4Scene(w: Int, h: Int, pageW: Float, deg: Float = 3f, noiseSeed: Int = 5): GrayImage {
        val img = GrayImage(w, h)
        val a = deg * kotlin.math.PI.toFloat() / 180f
        val c = cos(a); val s = sin(a)
        val pw = pageW; val ph = pageW * sqrt(2f)
        fun p(dx: Float, dy: Float) = Point(w / 2f + dx * c - dy * s, h / 2f + dx * s + dy * c)
        val q = Quad(p(-pw / 2, -ph / 2), p(pw / 2, -ph / 2), p(pw / 2, ph / 2), p(-pw / 2, ph / 2))
        val inv = Homography.fromPoints(q.corners.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) }.toDoubleArray(),
            doubleArrayOf(0.0, 0.0, 839.0, 0.0, 839.0, 1187.0, 0.0, 1187.0))
        var r = noiseSeed
        for (y in 0 until h) for (x in 0 until w) {
            val m = inv.map(x.toDouble(), y.toDouble())
            r = r * 1103515245 + 12345
            val noise = ((r ushr 16) and 0x7FFF) % 20
            img[x, y] = if (m.x in 0f..839f && m.y in 0f..1187f) {
                val line = ((m.y - 100) / 22f).toInt()
                val text = m.x > 100 && m.x < 740 - (line * 37 % 140) && m.y > 100 && m.y < 1000 && ((m.y - 100) % 22f) < 9f &&
                    ((m.x / 7f).toInt() + line) % 9 != 0 && ((m.x / 2.5f).toInt() + (m.y / 3f).toInt()) % 3 != 0
                if (text) 60 else 222 - noise / 4
            } else 40 + noise
        }
        return img
    }

    private fun rgb(g: GrayImage): RgbImage {
        val px = IntArray(g.width * g.height) { val v = g.data[it].toInt() and 0xFF; (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
        return RgbImage(g.width, g.height, px)
    }

    @Test fun a4LiveAutoCaptureThenCropWithinBudget() {
        val live = scanner.newLiveAnalyzer(DocumentKind.A4_PAGE)
        val frame = a4Scene(480, 640, 330f)
        // The hold is time-based (~400 ms of steady frames, real clock here).
        var state: LiveDocumentState? = null
        val start = kotlin.time.TimeSource.Monotonic.markNow()
        while (start.elapsedNow().inWholeMilliseconds < 5000) {
            state = live.analyze(frame)
            if (state.shouldCapture) break
        }
        val s = assertNotNull(state)
        assertTrue(s.shouldCapture, "auto-capture not triggered; last state $s")
        assertTrue(s.isDetected && s.isComplete && s.corners.size == 4)

        val capture = codec.encode(rgb(a4Scene(1500, 2000, 1030f)), OutputFormat.PNG, 100)
        val budget = 400 * 1024
        val r = scanner.processBlocking(capture, DocumentKind.A4_PAGE, CaptureOptions(OutputSpec(maxBytes = budget, mode = DocumentOutputMode.DOCUMENT), liveState = s))
        val ok = assertIs<DocumentCaptureResult.Success>(r, (r as? DocumentCaptureResult.Failure)?.message)
        assertTrue(ok.isCropped)
        assertTrue(ok.image.size <= budget, "over budget: ${ok.image.size}")
        val db = ok.documentBounds
        assertTrue(db.left > 0f, "output should carry a margin around the page")
        assertTrue(kotlin.math.abs(maxOf(db.width, db.height) / minOf(db.width, db.height) - sqrt(2f)) < 0.02f)
        assertNotNull(JpegInfo.parse(ok.image))
        println("A4 capture: ${ok.width}x${ok.height}, ${ok.image.size / 1024} KB at q=${ok.jpegQualityUsed}, ${ok.processingMs} ms")

        // Same page still in view after the capture was accepted: no second auto-capture.
        live.onCaptureHandled(accepted = true)
        val againStart = kotlin.time.TimeSource.Monotonic.markNow()
        val again = ArrayList<LiveDocumentState>()
        while (againStart.elapsedNow().inWholeMilliseconds < 1500) again += live.analyze(frame)
        assertFalse(again.any { it.shouldCapture }, "duplicate capture of the same page")
    }

    @Test fun pngBudgetIsMetByDownscaling() {
        val img = rgb(a4Scene(1500, 2000, 1030f))
        val enc = BudgetEncoder.encode(img, OutputSpec(format = EncodedFormat.PNG, maxBytes = 300 * 1024), codec)
        assertTrue(enc.bytes.size <= 300 * 1024, "PNG ${enc.bytes.size}")
        assertTrue(enc.width < 1500)
    }

    @Test fun jpegBudgetLowersQualityFirst() {
        val img = rgb(a4Scene(1200, 1600, 900f))
        val unconstrained = BudgetEncoder.encode(img, OutputSpec(), codec)
        val target = unconstrained.bytes.size * 3 / 4
        val enc = BudgetEncoder.encode(img, OutputSpec(maxBytes = target), codec)
        assertTrue(enc.bytes.size <= target)
        assertTrue(enc.jpegQuality!! < 92)
        assertEquals(1200, enc.width, "should not downscale when lowering quality is enough")
    }

    @Test fun manualCaptureWithoutDocumentKeepsFullPhoto() {
        val blank = codec.encode(rgb(GrayImage(1200, 1600).also { it.data.fill(120) }), OutputFormat.PNG, 100)
        for (kind in DocumentKind.entries) {
            val auto = scanner.processBlocking(blank, kind)
            assertIs<DocumentCaptureResult.Failure>(auto)
            assertEquals(CaptureFailure.NO_DOCUMENT, auto.reason)
            val manual = scanner.processBlocking(blank, kind, CaptureOptions(OutputSpec(maxBytes = 250 * 1024), manual = true))
            val ok = assertIs<DocumentCaptureResult.Success>(manual)
            assertFalse(ok.isCropped)
            assertTrue(ok.image.size <= 250 * 1024)
        }
    }

    @Test fun nationalIdAnalyzerReportsNothingOnBlankFrames() {
        val live = scanner.newLiveAnalyzer(DocumentKind.NATIONAL_ID, expectedSide = DocumentSide.FRONT)
        val s = live.analyze(GrayImage(480, 640).also { it.data.fill(30) })
        assertFalse(s.isDetected); assertFalse(s.shouldCapture)
        assertEquals(DocumentHint.POINT_AT_DOCUMENT, s.hint)
    }

    @Test fun garbageBytesFailToDecode() {
        val r = scanner.processBlocking(byteArrayOf(1, 2, 3), DocumentKind.NATIONAL_ID)
        assertEquals(CaptureFailure.DECODE_FAILED, assertIs<DocumentCaptureResult.Failure>(r).reason)
    }

    @Test fun pdfFromEncodedImages() {
        val jpg = codec.encode(rgb(a4Scene(600, 849, 600f)), OutputFormat.JPEG, 85)
        val png = codec.encode(rgb(a4Scene(600, 849, 600f, deg = 0f)), OutputFormat.PNG, 100)
        val r = PdfExporter(codec).exportImages(listOf(jpg, png, jpg))
        val pdf = assertNotNull(r.bytes)
        assertEquals(3, r.pageCount)
        val text = CharArray(pdf.size) { (pdf[it].toInt() and 0xFF).toChar() }.concatToString()
        assertTrue(text.startsWith("%PDF-1.4") && text.trimEnd().endsWith("%%EOF"))
        assertEquals(3, Regex("/Type /Page /").findAll(text).count())
    }
}

package com.mylo.vision

import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.geometry.GeometryUtils
import com.mylo.vision.geometry.Homography
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.LumaFrame
import com.mylo.vision.image.RgbImage
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.OutputFormat
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import com.mylo.vision.model.ScanError
import com.mylo.vision.model.ScanResult
import com.mylo.vision.model.ScannerState
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeout
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * End-to-end + robustness tests on real images. Skipped when the private image folders are not
 * configured (-Pnid.dataset.dir / -Pnid.reference.dir). Synthetic transformations complement but do
 * not replace real-world validation.
 */
class EndToEndTest {
    private val scanner = EgyptianIdScanner.create { quality { minDocumentWidthPx = 380 } }
    private val referenceDir: File? = System.getProperty("nid.reference.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }

    private fun samples(n: Int = 6) = TestImages.samples().let { all -> all.filterIndexed { i, _ -> i % maxOf(1, all.size / n) == 0 } }

    @Test fun processImageReturnsCroppedEncodedDocument() = runBlocking {
        val s = samples(4).ifEmpty { return@runBlocking println("[e2e] no dataset - skipped") }
        for (sample in s) {
            val r = scanner.processImage(sample.file.readBytes())
            assertIs<ScanResult.Success>(r, "${sample.name}: ${(r as? ScanResult.Failure)?.error}")
            val doc = r.document
            assertEquals(sample.expectedSide, doc.side)
            val b = doc.cardBounds
            assertTrue(abs(b.width / b.height - 1.586f) < 0.02f, "card aspect inside the padded image")
            assertTrue(b.left > 0 && b.right < doc.width, "default output has a margin around the card")
            val decoded = ImageIO.read(ByteArrayInputStream(doc.image))
            assertEquals(doc.width, decoded.width)
            println("[e2e] ${sample.name} -> ${doc.width}x${doc.height} ${doc.image.size / 1024}KB timings=${doc.timings}")
            TestImages.debugDir?.let { File(it, "${sample.name}_final.jpg").writeBytes(doc.image) }
            doc.wipe()
        }
    }

    @Test fun everyDatasetPhotoEitherSucceedsOrFailsForAQualityReason() = runBlocking {
        val all = TestImages.samples().ifEmpty { return@runBlocking }
        var ok = 0
        for (s in all) {
            when (val r = scanner.processImage(s.file.readBytes())) {
                is ScanResult.Success -> { ok++; assertEquals(s.expectedSide, r.document.side, s.name) }
                is ScanResult.Failure -> {
                    println("[e2e] rejected ${s.name}: ${r.error}")
                    assertIs<ScanError.LowQuality>(r.error, "${s.name} failed for a non-quality reason: ${r.error}")
                }
            }
        }
        println("[e2e] processImage success $ok/${all.size}")
    }

    @Test fun paddingIsConfigurable() = runBlocking {
        val sample = samples(1).firstOrNull() ?: return@runBlocking
        val bytes = sample.file.readBytes()
        val tight = (EgyptianIdScanner.create { quality { minDocumentWidthPx = 380 }; output { padding = 0f } }.processImage(bytes) as ScanResult.Success).document
        val padded = (EgyptianIdScanner.create { quality { minDocumentWidthPx = 380 }; output { padding = 0.1f } }.processImage(bytes) as ScanResult.Success).document
        assertEquals(tight.width.toFloat(), tight.cardBounds.width)
        val pad = (tight.width * 0.1f).toInt()
        assertTrue(abs(padded.width - (tight.width + 2 * pad)) <= 1 && abs(padded.height - (tight.height + 2 * pad)) <= 1, "padded ${padded.width}x${padded.height} vs tight ${tight.width}x${tight.height}")
        assertEquals(pad.toFloat(), padded.cardBounds.left, 1f)
        TestImages.debugDir?.let { File(it, "${sample.name}_padded.jpg").writeBytes(padded.image) }
        Unit
    }

    @Test fun pngOutputAndOriginalKept() = runBlocking {
        val sample = samples(1).firstOrNull() ?: return@runBlocking
        val sc = EgyptianIdScanner.create { output { format = OutputFormat.PNG; keepOriginal = true }; quality { minDocumentWidthPx = 380 } }
        val r = sc.processImage(sample.file.readBytes())
        assertIs<ScanResult.Success>(r)
        assertTrue(r.document.image.copyOfRange(1, 4).decodeToString() == "PNG")
        assertNotNull(r.document.originalImage)
    }

    @Test fun rotatedPhotosKeepSideAndOrientation() {
        for (sample in samples(4)) {
            val img = TestImages.load(sample.file)
            for (rot in listOf(90, 180, 270)) {
                val rotated = rotate(img, rot)
                val r = scanner.detect(rotated)
                assertNotNull(r, "${sample.name} rot $rot not detected")
                assertEquals(sample.expectedSide, r.side, "${sample.name} rot $rot")
                // The document's own top-left must map back to the same physical corner.
                val base = scanner.detect(img)!!
                val tlBack = unrotate(r.corners[0], rot)
                assertTrue(tlBack.distanceTo(base.corners[0]) < 0.03f, "${sample.name} rot $rot TL moved: $tlBack vs ${base.corners[0]}")
            }
        }
    }

    @Test fun cutOffCardIsIncomplete() = runBlocking {
        for (sample in samples(4)) {
            val img = TestImages.load(sample.file)
            val det = scanner.detect(img) ?: continue
            // Crop the photo through the middle of the card.
            val box = det.boundingBox
            val cutX = ((box.left + box.width * 0.6f) * img.width).toInt()
            val cropped = RgbImage(cutX, img.height, IntArray(cutX * img.height) { i -> img.pixels[(i / cutX) * img.width + i % cutX] })
            val r = scanner.processImage(cropped)
            assertIs<ScanResult.Failure>(r, "${sample.name}: cut card must not succeed")
        }
    }

    @Test fun darkAndBlurredPhotosAreRejectedAsLowQuality() {
        for (sample in samples(3)) {
            val img = TestImages.load(sample.file)
            val dark = map(img) { v -> v / 7 }
            val r = scanner.processImage(dark)
            if (r is ScanResult.Failure) assertTrue(r.error is ScanError.LowQuality || r.error == ScanError.NoDocumentFound, "${r.error}")
            else error("${sample.name}: very dark image accepted")
            val blurred = boxBlur(img, 4)
            val rb = scanner.processImage(blurred)
            assertIs<ScanResult.Failure>(rb, "${sample.name}: heavily blurred image accepted")
        }
    }

    @Test fun glareOnCardIsDetected() {
        val sample = samples(2).firstOrNull() ?: return
        val img = TestImages.load(sample.file)
        val det = scanner.detect(img)!!
        val q = det.quad.scale(img.width.toFloat(), img.height.toFloat())
        // Saturated ellipse over ~10% of the card.
        val c = Point((q.topLeft.x + q.bottomRight.x) / 2, (q.topLeft.y + q.bottomRight.y) / 2)
        val rx = q.meanWidth() * 0.18f; val ry = q.meanHeight() * 0.22f
        val px = img.pixels.copyOf()
        for (y in 0 until img.height) for (x in 0 until img.width) {
            val dx = (x - c.x) / rx; val dy = (y - c.y) / ry
            if (dx * dx + dy * dy < 1f) px[y * img.width + x] = -1
        }
        val r = scanner.detect(RgbImage(img.width, img.height, px))
        assertNotNull(r)
        assertTrue(com.mylo.vision.model.QualityIssue.GLARE in r.quality!!.issues, "glare not reported: ${r.quality}")
    }

    @Test fun nonIdRectanglesAreNotReported() {
        // Uniform dark "phone", A4 sheet with lines, and an empty scene.
        val w = 810; val h = 1080
        val scenes = listOf(
            drawRect(w, h, Synthetic.rotatedRect(405f, 540f, 300f, 630f, 5f), fill = 0xFF101010.toInt(), bg = 0xFF8A8A8A.toInt()),
            drawRect(w, h, Synthetic.rotatedRect(405f, 540f, 520f, 368f, -8f), fill = -1, bg = 0xFF404040.toInt(), lines = true),
            drawRect(w, h, Synthetic.rotatedRect(405f, 540f, 500f, 315f, 0f), fill = 0xFFEEEEEE.toInt(), bg = 0xFF303030.toInt()),
        )
        scenes.forEachIndexed { i, s -> assertNull(scanner.detect(s), "scene $i falsely detected as NID") }
    }

    @Test fun referenceScansOnSyntheticBackgroundsWithPerspective() {
        val dir = referenceDir ?: return println("[e2e] nid.reference.dir not set - skipped")
        val refs = dir.listFiles { f -> f.name.startsWith("nid_") && f.extension == "png" }.orEmpty()
        assertTrue(refs.isNotEmpty())
        for (f in refs) {
            val expected = if ("front" in f.name) DocumentSide.FRONT else DocumentSide.BACK
            val card = trimBlackBorder(TestImages.load(f))
            var ok = 0; var total = 0
            for ((tx, ty, roll) in listOf(Triple(0f, 0f, 0f), Triple(20f, 0f, 10f), Triple(0f, 25f, -15f), Triple(-15f, 20f, 170f), Triple(25f, -20f, 85f))) {
                val quad = Synthetic.projectedCard(1280, 960, tx, ty, roll)
                val scene = composite(card, quad, 1280, 960)
                val dd = scanner.newDetector()
                val outc = dd.detect(scene)
                val r = outc.result
                if (r == null) {
                    TestImages.saveDebug("ref_${f.nameWithoutExtension}_${tx}_${ty}_$roll", TestImages.overlay(scene, outc.candidate?.quad?.let { q -> q }, "cand ${outc.candidate?.score} cls=${outc.classification?.side} ${outc.classification?.documentLikelihood} l0=${outc.classification?.features?.get("layout0")} l180=${outc.classification?.features?.get("layout180")}"))
                    println("[ref] miss cands=${outc.candidatesEvaluated} best=${outc.candidate} cls=${outc.classification?.features}")
                }
                total++
                val err = r?.let { GeometryUtils.quadDistance(it.quad.scale(1280f, 960f), quad) } ?: Float.MAX_VALUE
                if (r != null && r.side == expected && err < 8f) ok++
                println("[ref] ${f.name} tilt=($tx,$ty) roll=$roll -> ${r?.side} conf=${r?.confidence} cornerErr=${"%.1f".format(err)}px")
            }
            assertEquals(total, ok, "${f.name}: $ok/$total synthetic placements correct")
        }
    }

    @Test fun liveSessionAutoCapturesStableCardOnce() = runBlocking {
        val sample = samples(1).firstOrNull() ?: return@runBlocking
        val img = TestImages.load(sample.file)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = scanner.createSession(scope)
        session.start()
        var captureRequests = 0
        val luma = img.toGray()
        repeat(30) { i ->
            // Simulate a camera frame (raw buffer rotated 90°, as on most phones) with sub-pixel jitter.
            val raw = rotateGrayToRaw(luma)
            val frame = LumaFrame(raw.width, raw.height, raw.data, rotationDegrees = 90, timestampNanos = i * 33_000_000L)
            session.analyzeFrame(frame)
            if (session.status.value.state == ScannerState.CAPTURING) {
                captureRequests++
                session.onCaptured(sample.file.readBytes())
            }
        }
        val result = withTimeout(10_000) { session.results.first() }
        assertIs<ScanResult.Success>(result)
        assertEquals(1, captureRequests, "exactly one auto-capture")
        assertEquals(ScannerState.SUCCESS, session.status.value.state)
        session.close(); scope.cancel()
    }

    // ---- helpers -------------------------------------------------------------------------

    private fun rotate(img: RgbImage, deg: Int): RgbImage {
        val w = img.width; val h = img.height
        return when (deg) {
            180 -> ImageOps.rotate180(img)
            90 -> RgbImage(h, w, IntArray(w * h) { i -> val x = i % h; val y = i / h; img.pixels[(h - 1 - x) * w + y] })
            270 -> RgbImage(h, w, IntArray(w * h) { i -> val x = i % h; val y = i / h; img.pixels[x * w + (w - 1 - y)] })
            else -> img
        }
    }

    /** Maps a normalized point of the rotated image back to the original. */
    private fun unrotate(p: Point, deg: Int): Point = when (deg) {
        90 -> Point(p.y, 1f - p.x)
        180 -> Point(1f - p.x, 1f - p.y)
        270 -> Point(1f - p.y, p.x)
        else -> p
    }

    private fun rotateGrayToRaw(g: com.mylo.vision.image.GrayImage): com.mylo.vision.image.GrayImage {
        // Inverse of a 90° clockwise rotation: raw(x, y) = upright(y, rawH - 1 - x)... build raw so that rotating it 90° cw gives g.
        val rw = g.height; val rh = g.width
        val out = com.mylo.vision.image.GrayImage(rw, rh)
        for (y in 0 until rh) for (x in 0 until rw) out[x, y] = g[rh - 1 - y, x]
        return out
    }

    private fun map(img: RgbImage, f: (Int) -> Int) = RgbImage(img.width, img.height, IntArray(img.pixels.size) { i ->
        val p = img.pixels[i]
        (0xFF shl 24) or (f((p shr 16) and 0xFF) shl 16) or (f((p shr 8) and 0xFF) shl 8) or f(p and 0xFF)
    })

    private fun boxBlur(img: RgbImage, r: Int): RgbImage {
        val w = img.width; val h = img.height
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var rr = 0; var gg = 0; var bb = 0; var n = 0
            for (dy in -r..r step 2) for (dx in -r..r step 2) {
                val p = img.pixels[(y + dy).coerceIn(0, h - 1) * w + (x + dx).coerceIn(0, w - 1)]
                rr += (p shr 16) and 0xFF; gg += (p shr 8) and 0xFF; bb += p and 0xFF; n++
            }
            out[y * w + x] = (0xFF shl 24) or ((rr / n) shl 16) or ((gg / n) shl 8) or (bb / n)
        }
        return RgbImage(w, h, out)
    }

    private fun drawRect(w: Int, h: Int, q: Quad, fill: Int, bg: Int, lines: Boolean = false): RgbImage {
        val img = RgbImage(w, h, IntArray(w * h) { bg })
        val inv = Homography.fromPoints(q.corners.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) }.toDoubleArray(), doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 1.0))
        for (y in 0 until h) for (x in 0 until w) {
            val p = inv.map(x.toDouble(), y.toDouble())
            if (p.x in 0f..1f && p.y in 0f..1f) img.pixels[y * w + x] = if (lines && ((p.y * 40).toInt() % 2 == 0) && p.x in 0.1f..0.9f && (p.y * 400).toInt() % 20 < 2) 0xFF202020.toInt() else fill
        }
        return img
    }

    /** Places [card] at [quad] on a cluttered synthetic background. */
    private fun composite(card: RgbImage, quad: Quad, w: Int, h: Int): RgbImage {
        // Floor-like background: soft gradient, sensor noise, thin tile seams every 150 px.
        val rnd = java.util.Random(42)
        val out = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            var v = 45 + (x + y) * 30 / (w + h) + rnd.nextInt(9) - 4
            if (x % 150 < 2 || y % 150 < 2) v -= 18
            v = v.coerceIn(0, 255)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val inv = Homography.fromPoints(quad.corners.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) }.toDoubleArray(),
            doubleArrayOf(0.0, 0.0, card.width - 1.0, 0.0, card.width - 1.0, card.height - 1.0, 0.0, card.height - 1.0))
        for (y in 0 until h) for (x in 0 until w) {
            val p = inv.map(x.toDouble(), y.toDouble())
            if (p.x >= 0 && p.y >= 0 && p.x <= card.width - 1 && p.y <= card.height - 1) out[y * w + x] = ImageOps.sampleRgb(card, p.x, p.y)
        }
        return RgbImage(w, h, out)
    }

    /** The reference scans have a thin black frame; remove it so the card edge is the real border. */
    private fun trimBlackBorder(img: RgbImage): RgbImage {
        fun dark(x: Int, y: Int) = RgbImage.luma(img.pixels[y * img.width + x]) < 60
        var l = 0; var r = img.width - 1; var t = 0; var b = img.height - 1
        while (l < img.width / 4 && (0 until img.height step 4).count { dark(l, it) } > img.height / 16) l++
        while (r > img.width * 3 / 4 && (0 until img.height step 4).count { dark(r, it) } > img.height / 16) r--
        while (t < img.height / 4 && (0 until img.width step 4).count { dark(it, t) } > img.width / 16) t++
        while (b > img.height * 3 / 4 && (0 until img.width step 4).count { dark(it, b) } > img.width / 16) b--
        val w = r - l + 1; val h = b - t + 1
        return RgbImage(w, h, IntArray(w * h) { i -> img.pixels[(t + i / w) * img.width + l + i % w] })
    }
}

package com.mylo.vision.a4

import com.mylo.vision.a4.detection.A4DetectionConfig
import com.mylo.vision.a4.detection.A4PageDetector
import com.mylo.vision.a4.model.A4
import com.mylo.vision.a4.model.PageOrientation
import com.mylo.vision.a4.processing.A4CropConfig
import com.mylo.vision.a4.processing.A4CropError
import com.mylo.vision.a4.processing.A4CropResult
import com.mylo.vision.a4.processing.A4PageCropper
import com.mylo.vision.a4.processing.CornerSource
import com.mylo.vision.a4.processing.CroppedPage
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.RgbImage
import com.mylo.vision.image.platformImageCodec
import com.mylo.vision.model.OutputFormat
import com.mylo.vision.model.Quad
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

class A4CropTest {
    /** Geometry tests check the page itself: no padding. Padding has its own tests below. */
    private val TIGHT = A4CropConfig(padding = 0f)

    private fun render(w: Int, h: Int, quad: Quad, landscapeSheet: Boolean = false): RgbImage = A4Synthetic.toRgb(
        A4Synthetic.scene(
            w, h, quad, withMarkers = true,
            sheetW = if (landscapeSheet) 297f else 210f, sheetH = if (landscapeSheet) 210f else 297f,
        ),
    )

    private fun success(r: A4CropResult): CroppedPage = when (r) {
        is A4CropResult.Success -> r.page
        is A4CropResult.Failure -> fail("crop failed: ${r.error}")
    }

    /**
     * Checks the rectified page geometry: every marker dot must be found where it lies on a real A4
     * sheet (15 mm from each corner). Labels are not compared, so any page rotation in the frame passes,
     * but any stretching, shear or mis-crop moves a dot.
     */
    private fun assertMarkersAtA4Positions(page: CroppedPage) {
        val img = page.image
        val landscape = img.width > img.height
        val wMm = if (landscape) 297f else 210f; val hMm = if (landscape) 210f else 297f
        val sx = img.width / wMm; val sy = img.height / hMm
        val maxErr = img.width * 0.006f // ≈ 1.3–1.8 mm
        for ((mx, my) in A4Synthetic.markerCentersMm(wMm, hMm)) {
            val ex = mx * sx; val ey = my * sy
            val win = (12f * sx).roundToInt()
            var n = 0; var cx = 0.0; var cy = 0.0
            for (y in (ey - win).toInt().coerceAtLeast(0) until (ey + win).toInt().coerceAtMost(img.height))
                for (x in (ex - win).toInt().coerceAtLeast(0) until (ex + win).toInt().coerceAtMost(img.width)) {
                    if (RgbImage.luma(img.pixels[y * img.width + x]) < 35) { n++; cx += x; cy += y }
                }
            assertTrue(n > 0, "marker near ($ex, $ey) not found")
            val err = sqrt((cx / n - ex) * (cx / n - ex) + (cy / n - ey) * (cy / n - ey)).toFloat()
            assertTrue(err < maxErr, "marker at ($ex, $ey) found ${err}px away (max $maxErr)")
        }
    }

    private fun assertA4Proportions(page: CroppedPage) {
        val long = maxOf(page.image.width, page.image.height); val short = minOf(page.image.width, page.image.height)
        assertTrue(abs(long.toFloat() / short - A4.ASPECT_RATIO) < 0.003f, "output ${page.image.width}x${page.image.height} is not A4")
    }

    @Test fun frontalPortraitPage() {
        val quad = A4Synthetic.rotatedRect(750f, 1000f, 1300f, 1300f * sqrt(2f), 0f)
        val page = success(A4PageCropper(TIGHT).crop(render(1500, 2000, quad)))
        assertEquals(PageOrientation.PORTRAIT, page.orientation)
        assertEquals(CornerSource.REDETECTED, page.cornerSource)
        assertA4Proportions(page)
        // Long side follows the page's resolution in the capture (no upscaling).
        assertTrue(abs(page.image.height - 1300f * sqrt(2f)) < 6f, "height ${page.image.height}")
        assertMarkersAtA4Positions(page)
        println("portrait crop ${page.image.width}x${page.image.height} ${page.timings}")
    }

    @Test fun landscapePage() {
        val quad = A4Synthetic.rotatedRect(1000f, 750f, 1800f, 1800f / sqrt(2f), 0f)
        val page = success(A4PageCropper(TIGHT).crop(render(2000, 1500, quad, landscapeSheet = true)))
        assertEquals(PageOrientation.LANDSCAPE, page.orientation)
        assertA4Proportions(page)
        assertMarkersAtA4Positions(page)
    }

    @Test fun rotatedPage() {
        val quad = A4Synthetic.rotatedRect(750f, 1000f, 1100f, 1100f * sqrt(2f), 11f)
        val page = success(A4PageCropper(TIGHT).crop(render(1500, 2000, quad)))
        assertA4Proportions(page)
        assertMarkersAtA4Positions(page)
    }

    @Test fun perspectiveIsRemovedWithoutStretching() {
        for ((tx, ty, roll) in listOf(Triple(25f, 0f, 0f), Triple(-15f, 20f, 6f))) {
            val quad = A4Synthetic.projectedSheet(1500, 2000, tx, ty, roll, distanceMm = 330.0)
            val page = success(A4PageCropper(TIGHT).crop(render(1500, 2000, quad)))
            assertEquals(PageOrientation.PORTRAIT, page.orientation)
            assertA4Proportions(page)
            assertMarkersAtA4Positions(page)
        }
    }

    @Test fun downsampledOutputUsesAntiAliasingPath() {
        val quad = A4Synthetic.rotatedRect(750f, 1000f, 1300f, 1300f * sqrt(2f), 3f)
        val cropper = A4PageCropper(A4CropConfig(maxOutputLongSide = 800, minOutputLongSide = 400, padding = 0f))
        val page = success(cropper.crop(render(1500, 2000, quad)))
        assertEquals(800, page.image.height)
        assertEquals((800 / A4.ASPECT_RATIO).roundToInt(), page.image.width)
        assertMarkersAtA4Positions(page)
    }

    @Test fun liveHintIsUsedWhenRedetectionFails() {
        val quad = A4Synthetic.projectedSheet(1500, 2000, 12f, -6f, 4f, distanceMm = 330.0)
        val capture = render(1500, 2000, quad)
        // Live analysis frame: a 4x smaller copy of the same scene.
        val live = ImageOps.resize(capture, 375, 500)
        val hint = A4PageDetector().detect(live).result ?: fail("no live detection")
        // Force re-detection on the capture to fail.
        val cropper = A4PageCropper(A4CropConfig(detection = A4DetectionConfig(minimumConfidence = 1f), padding = 0f))
        val page = success(cropper.crop(capture, hint))
        assertEquals(CornerSource.REFINED_HINT, page.cornerSource)
        assertMarkersAtA4Positions(page)
    }

    @Test fun tinyPageIsRejectedAsLowResolution() {
        // 390 px wide -> 552 px long side (below the 600 px floor), large enough in a 720x960 photo to be detected.
        val quad = A4Synthetic.rotatedRect(360f, 480f, 390f, 390f * sqrt(2f), 0f)
        val r = A4PageCropper(TIGHT).crop(render(720, 960, quad))
        assertIs<A4CropResult.Failure>(r)
        assertIs<A4CropError.LowResolution>(r.error)
    }

    /** Regression: a page the live check accepted must not be discarded at capture for being 600-1200 px. */
    @Test fun smallButReadablePageIsKeptAndFlagged() {
        val quad = A4Synthetic.rotatedRect(750f, 1000f, 600f, 600f * sqrt(2f), 0f)
        val page = success(A4PageCropper(TIGHT).crop(render(1500, 2000, quad)))
        assertTrue(com.mylo.vision.a4.model.PageQualityIssue.LOW_RESOLUTION in page.quality.issues)
        assertMarkersAtA4Positions(page)
    }

    @Test fun pageLeavingTheFrameIsNotCropped() {
        val quad = A4Synthetic.rotatedRect(750f, 1180f, 1300f, 1300f * sqrt(2f), 0f)
        val r = A4PageCropper(TIGHT).crop(render(1500, 2000, quad))
        assertIs<A4CropResult.Failure>(r)
        assertTrue(r.error == A4CropError.PageIncomplete || r.error == A4CropError.NoPageFound, "got ${r.error}")
    }

    @Test fun noPageInBlankCapture() {
        val r = A4PageCropper(TIGHT).crop(A4Synthetic.toRgb(A4Synthetic.flat(1500, 2000, 50)))
        assertIs<A4CropResult.Failure>(r)
        assertEquals(A4CropError.NoPageFound, r.error)
    }

    @Test fun encodedCaptureIsDecodedAndCropped() {
        val quad = A4Synthetic.rotatedRect(750f, 1000f, 1300f, 1300f * sqrt(2f), -5f)
        val bytes = platformImageCodec().encode(render(1500, 2000, quad), OutputFormat.PNG, 100)
        val page = success(A4PageCropper(TIGHT).crop(bytes))
        assertMarkersAtA4Positions(page)
        assertTrue(page.timings.decodeMs > 0.0)
    }

    @Test fun garbageBytesFailToDecode() {
        val r = A4PageCropper(TIGHT).crop(ByteArray(64) { it.toByte() })
        assertIs<A4CropResult.Failure>(r)
        assertEquals(A4CropError.DecodeFailed, r.error)
    }

    @Test fun paddingAddsRealSurroundingsAroundTheExactA4Page() {
        val quad = A4Synthetic.rotatedRect(750f, 1000f, 1100f, 1100f * sqrt(2f), 4f)
        val page = success(A4PageCropper(A4CropConfig(padding = 0.04f)).crop(render(1500, 2000, quad)))
        val b = page.pageBounds
        val pad = b.left.toInt()
        assertEquals((0.04f * b.width).roundToInt(), pad, "padding = 4 % of the short side")
        assertEquals(page.image.width, (b.width + 2 * pad).toInt()); assertEquals(page.image.height, (b.height + 2 * pad).toInt())
        assertTrue(abs(b.height / b.width - A4.ASPECT_RATIO) < 0.003f, "page inside the padding keeps A4 proportions")
        // The margin shows the dark desk of the photo, not a fill colour.
        val img = page.image
        var dark = 0; var n = 0
        for (y in pad until img.height - pad step 7) { for (x in listOf(pad / 3, img.width - 1 - pad / 3)) { n++; if (RgbImage.luma(img.pixels[y * img.width + x]) < 100) dark++ } }
        assertTrue(dark > n * 0.9f, "margin should show the desk: $dark/$n dark samples")
        // Page markers are still exactly where A4 puts them, relative to the page bounds.
        val inner = RgbImage(b.width.toInt(), b.height.toInt(), IntArray(b.width.toInt() * b.height.toInt()) { i ->
            val x = i % b.width.toInt(); val y = i / b.width.toInt(); img.pixels[(y + pad) * img.width + x + pad]
        })
        assertMarkersAtA4Positions(CroppedPage(inner, page.orientation, page.quadPx, page.sourceWidth, page.sourceHeight, page.cornerSource, page.estimatedAspectRatio, page.quality, page.timings))
    }

    @Test fun paddingOutsideThePhotoIsFilledWhite() {
        // Page almost touching the left photo edge: part of the left margin lies outside the photo.
        val quad = A4Synthetic.rotatedRect(30f + 650f, 1000f, 1300f, 1300f * sqrt(2f), 0f)
        val page = success(A4PageCropper(A4CropConfig(padding = 0.06f)).crop(render(1500, 2000, quad)))
        val img = page.image
        val mid = img.height / 2
        assertEquals(255, RgbImage.luma(img.pixels[mid * img.width + 1]), "outside the photo -> white fill")
    }
}

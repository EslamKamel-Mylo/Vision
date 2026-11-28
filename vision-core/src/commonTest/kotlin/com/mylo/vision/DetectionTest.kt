package com.mylo.vision

import com.mylo.vision.api.DetectionConfig
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.LumaFrame
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import com.mylo.vision.geometry.GeometryUtils
import com.mylo.vision.profile.EgyptianNidProfile
import com.mylo.vision.cv.CornerRefiner
import com.mylo.vision.cv.KotlinPerspectiveWarper
import com.mylo.vision.cv.QuadDetector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DetectionTest {
    private val detector = QuadDetector(DetectionConfig(), EgyptianNidProfile.aspectRatio)

    private fun detectAndCompare(truth: Quad, w: Int = 640, h: Int = 480, tol: Float = 3f) {
        val img = Synthetic.scene(w, h, truth)
        val c = detector.detect(img)
        assertTrue(c.isNotEmpty(), "no candidate for $truth")
        if (GeometryUtils.quadDistance(c.first().quad, truth) >= tol) c.forEach { println("[dbg] s=${it.score} ar=${it.aspectRatio} area=${it.areaRatio} sup=${it.edgeSupport} err=${GeometryUtils.quadDistance(it.quad, truth)} truth=$truth") }
        val d = GeometryUtils.quadDistance(c.first().quad, truth)
        assertTrue(d < tol, "corner error $d px too large")
    }

    @Test fun detectsCardAnywhereInFrame() {
        detectAndCompare(Synthetic.rotatedRect(200f, 160f, 300f, 189f, 0f))
        detectAndCompare(Synthetic.rotatedRect(430f, 320f, 300f, 189f, 0f))
    }

    @Test fun detectsRotatedCards() {
        for (deg in listOf(12f, -25f, 40f, 90f, 135f)) detectAndCompare(Synthetic.rotatedRect(320f, 240f, 320f, 202f, deg))
    }

    @Test fun detectsPerspectiveDistortedCard() {
        // Physically consistent projections of an ID-1 card tilted on both axes (pinhole camera).
        for ((ax, ay) in listOf(25f to 0f, 0f to 30f, 20f to -25f, -30f to 15f)) {
            detectAndCompare(Synthetic.projectedCard(640, 480, tiltXDeg = ax, tiltYDeg = ay, rollDeg = 8f), tol = 4f)
        }
    }

    @Test fun rejectsWrongAspectRatioRectangles() {
        // Square, A4-like, phone-like and banner rectangles: the outline itself must never become a
        // candidate. (Sub-quads formed by interior print are rejected later by the classifier.)
        for (ratio in listOf(1.0f, 1.25f, 2.1f, 3.0f)) {
            val outline = Synthetic.rotatedRect(320f, 240f, 202f * ratio, 202f, 0f)
            val c = detector.detect(Synthetic.scene(640, 480, outline, withPrint = false), 10)
            assertTrue(c.none { GeometryUtils.quadDistance(it.quad, outline) < 10f }, "ratio $ratio outline accepted")
        }
    }

    @Test fun acceptsTrueCardRatioWithoutPrint() {
        val outline = Synthetic.rotatedRect(320f, 240f, 320f, 202f, 10f)
        val c = detector.detect(Synthetic.scene(640, 480, outline, withPrint = false))
        assertTrue(c.isNotEmpty() && GeometryUtils.quadDistance(c.first().quad, outline) < 3f)
    }

    @Test fun emptySceneHasNoCandidates() {
        assertTrue(detector.detect(Synthetic.flat(640, 480, 60)).isEmpty())
    }

    @Test fun refinementReachesSubPixelAccuracyOnFullResolution() {
        val truth = Quad(Point(301.3f, 222.7f), Point(941.6f, 205.2f), Point(962.4f, 611.8f), Point(288.9f, 628.1f))
        val full = Synthetic.scene(1280, 860, truth)
        val coarse = truth.map { Point(it.x + 2.5f, it.y - 2f) }
        val refined = CornerRefiner.refine(full, coarse, searchRadius = 6f)
        assertTrue(GeometryUtils.maxCornerDisplacement(refined, truth) < 1.2f, "refined error ${GeometryUtils.maxCornerDisplacement(refined, truth)}")
    }

    @Test fun lumaFrameRotationMapping() {
        // 4x2 raw buffer, values = index. Rotated 90° clockwise, upright is 2x4.
        val raw = ByteArray(8) { it.toByte() }
        val f90 = LumaFrame(4, 2, raw, rotationDegrees = 90)
        assertEquals(2, f90.uprightWidth); assertEquals(4, f90.uprightHeight)
        // Upright top-left is raw bottom-left (x=0,y=1) -> 4.
        assertEquals(4, f90.lumaAt(0, 0)); assertEquals(0, f90.lumaAt(1, 0)); assertEquals(7, f90.lumaAt(0, 3))
        val f180 = LumaFrame(4, 2, raw, rotationDegrees = 180)
        assertEquals(7, f180.lumaAt(0, 0))
        val f270 = LumaFrame(4, 2, raw, rotationDegrees = 270)
        assertEquals(3, f270.lumaAt(0, 0))
        val mirrored = LumaFrame(4, 2, raw, mirrored = true)
        assertEquals(3, mirrored.lumaAt(0, 0))
    }

    @Test fun downscaleOfRotatedFrameMatchesRotation() {
        val w = 8; val h = 4
        val raw = ByteArray(w * h) { ((it % w) * 30).toByte() } // brightness grows with raw x
        val g = ImageOps.downscale(LumaFrame(w, h, raw, rotationDegrees = 90), 2)
        assertEquals(2, g.width); assertEquals(4, g.height)
        assertTrue(g[0, 3] > g[0, 0], "raw x maps to upright y for 90°")
    }

    @Test fun warpFillsAreaOutsideTheSource() {
        val src = com.mylo.vision.image.RgbImage(100, 60, IntArray(100 * 60) { 0xFF000000.toInt() })
        // Quad larger than the image: corners outside get the fill colour, the inside stays black.
        val out = KotlinPerspectiveWarper.warpRgb(src, Quad(Point(-50f, -30f), Point(149f, -30f), Point(149f, 89f), Point(-50f, 89f)), 200, 120, outsideColor = -1)
        assertEquals(-1, out.pixels[0])
        assertEquals(0xFF000000.toInt(), out.pixels[60 * 200 + 100])
    }

    @Test fun warpProducesRectifiedContent() {
        val truth = Synthetic.rotatedRect(320f, 240f, 320f, 202f, 30f)
        val img = Synthetic.scene(640, 480, truth)
        val crop = KotlinPerspectiveWarper.warpLuma(img, GeometryUtils.orderCorners(truth.corners), 320, 202)
        // Portrait block (dark) lands on the left/top part after rectification, background never appears.
        assertTrue(crop[20, 100] < 130 || crop[300, 100] < 130, "portrait block missing")
        assertTrue(crop[300, 15] > 150, "card background expected near the top-right")
    }
}

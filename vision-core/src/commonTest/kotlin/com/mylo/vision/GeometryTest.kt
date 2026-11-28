package com.mylo.vision

import com.mylo.vision.geometry.AspectRatioEstimator
import com.mylo.vision.geometry.GeometryUtils
import com.mylo.vision.geometry.Homography
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GeometryTest {
    private fun assertNear(e: Float, a: Float, tol: Float = 1e-3f) = assertTrue(abs(e - a) <= tol, "expected $e got $a")

    @Test
    fun orderCornersStartsWithUpperLongEdgeForAnyInputOrder() {
        val tl = Point(10f, 10f); val tr = Point(170f, 12f); val br = Point(168f, 110f); val bl = Point(8f, 108f)
        val perms = listOf(listOf(tl, tr, br, bl), listOf(br, tl, bl, tr), listOf(bl, br, tr, tl), listOf(tr, bl, tl, br))
        for (p in perms) assertEquals(Quad(tl, tr, br, bl), GeometryUtils.orderCorners(p))
    }

    @Test
    fun orderCornersMakesPortraitHeldCardLandscape() {
        // Card rotated 90°: long edges are vertical.
        val q = GeometryUtils.orderCorners(listOf(Point(100f, 0f), Point(160f, 0f), Point(160f, 95f), Point(100f, 95f)))
        assertTrue(q.topLeft.distanceTo(q.topRight) > q.topRight.distanceTo(q.bottomRight), "first edge must be the long one")
        assertTrue(GeometryUtils.isConvex(q))
    }

    @Test
    fun convexityAndAngles() {
        val sq = Quad(Point(0f, 0f), Point(10f, 0f), Point(10f, 10f), Point(0f, 10f))
        assertTrue(GeometryUtils.isConvex(sq))
        GeometryUtils.interiorAngles(sq).forEach { assertNear(90f, it, 0.01f) }
        assertFalse(GeometryUtils.isConvex(Quad(Point(0f, 0f), Point(10f, 0f), Point(2f, 2f), Point(0f, 10f))))
        assertNear(100f, sq.area())
    }

    @Test
    fun quadDistanceIgnoresLabelRotation() {
        val q = Quad(Point(0f, 0f), Point(10f, 0f), Point(10f, 6f), Point(0f, 6f))
        assertNear(0f, GeometryUtils.quadDistance(q, q.rotated180()))
    }

    @Test
    fun homographyMapsRectangleCornersOntoQuad() {
        val quad = Quad(Point(12f, 30f), Point(300f, 10f), Point(320f, 200f), Point(5f, 190f))
        val h = Homography.rectToQuad(101, 51, quad)
        val m = listOf(h.map(0.0, 0.0), h.map(100.0, 0.0), h.map(100.0, 50.0), h.map(0.0, 50.0))
        quad.corners.zip(m).forEach { (e, a) -> assertNear(e.x, a.x, 1e-2f); assertNear(e.y, a.y, 1e-2f) }
    }

    @Test
    fun aspectRatioRecoveredUnderPerspective() {
        // Project a 1.586 card tilted 35° about the horizontal axis with a pinhole camera (f = 900 px).
        val f = 900.0; val w = 1280; val hgt = 960
        val cw = 85.6; val ch = 53.98
        val tilt = Math.toRadiansCompat(35.0)
        fun project(x: Double, y: Double): Point {
            val yy = y * kotlin.math.cos(tilt); val z = 250.0 + y * kotlin.math.sin(tilt)
            return Point((w / 2 + f * x / z).toFloat(), (hgt / 2 + f * yy / z).toFloat())
        }
        val q = Quad(project(-cw / 2, -ch / 2), project(cw / 2, -ch / 2), project(cw / 2, ch / 2), project(-cw / 2, ch / 2))
        val apparent = AspectRatioEstimator.apparentRatio(q)
        val est = AspectRatioEstimator.estimate(q, w, hgt)
        assertTrue(abs(apparent - 1.586f) > 0.15f, "test setup must have strong perspective (apparent=$apparent)")
        assertNear(1.586f, est, 0.05f)
    }

    @Test
    fun aspectRatioOfFrontoParallelRectIsExact() {
        val q = Quad(Point(100f, 100f), Point(417f, 100f), Point(417f, 300f), Point(100f, 300f))
        assertNear(1.585f, AspectRatioEstimator.estimate(q, 640, 480), 0.01f)
    }
}

internal object Math {
    fun toRadiansCompat(d: Double) = d * kotlin.math.PI / 180.0
}

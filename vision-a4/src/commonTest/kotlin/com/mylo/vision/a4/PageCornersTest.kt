package com.mylo.vision.a4

import com.mylo.vision.a4.detection.PageCorners
import com.mylo.vision.a4.model.PageOrientation
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import kotlin.test.Test
import kotlin.test.assertEquals

class PageCornersTest {
    private val tl = Point(10f, 10f)
    private val tr = Point(110f, 12f)
    private val br = Point(108f, 150f)
    private val bl = Point(12f, 148f)

    @Test fun orderIsIndependentOfInputOrder() {
        val expected = Quad(tl, tr, br, bl)
        for (perm in listOf(listOf(br, tl, bl, tr), listOf(bl, br, tr, tl), listOf(tr, bl, tl, br))) {
            assertEquals(expected, PageCorners.order(perm))
        }
    }

    @Test fun portraitAndLandscape() {
        assertEquals(PageOrientation.PORTRAIT, PageCorners.orientation(Quad(tl, tr, br, bl)))
        val land = Quad(Point(0f, 0f), Point(141f, 0f), Point(141f, 100f), Point(0f, 100f))
        assertEquals(PageOrientation.LANDSCAPE, PageCorners.orientation(land))
        val square = Quad(Point(0f, 0f), Point(100f, 0f), Point(100f, 102f), Point(0f, 102f))
        assertEquals(PageOrientation.UNKNOWN, PageCorners.orientation(square))
    }

    @Test fun completeness() {
        val inside = Quad(Point(50f, 50f), Point(500f, 50f), Point(500f, 700f), Point(50f, 700f))
        assertEquals(1f, PageCorners.completeness(inside, 600, 800, 0.01f))
        val out = Quad(Point(50f, 50f), Point(500f, 50f), Point(500f, 900f), Point(50f, 900f))
        assertEquals(0f, PageCorners.completeness(out, 600, 800, 0.01f))
    }
}

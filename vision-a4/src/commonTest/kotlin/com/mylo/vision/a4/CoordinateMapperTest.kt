package com.mylo.vision.a4

import com.mylo.vision.a4.processing.CoordinateMapper
import com.mylo.vision.model.Point
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

class CoordinateMapperTest {
    private fun assertClose(e: Point, a: Point) =
        assertTrue(abs(e.x - a.x) < 1e-4f && abs(e.y - a.y) < 1e-4f, "expected $e got $a")

    @Test fun sameAspectIsIdentityOnNormalizedCoordinates() {
        val p = listOf(Point(0.1f, 0.2f), Point(0.9f, 0.7f))
        val m = CoordinateMapper.map(p, 480, 640, 3000, 4000)
        p.zip(m).forEach { (e, a) -> assertClose(e, a) }
    }

    @Test fun widerAnalysisFrameMapsIntoCentreCropOfTheCapture() {
        // Upright portrait: analysis 9:16 (1080x1920) vs capture 3:4 (3000x4000) using the full sensor.
        // The 9:16 stream covers full sensor height and 0.75 / (9/16)... i.e. width fraction (9/16)/(3/4) = 0.75.
        val m = CoordinateMapper.map(listOf(Point(0f, 0f), Point(1f, 1f), Point(0.5f, 0.5f)), 1080, 1920, 3000, 4000)
        assertClose(Point(0.125f, 0f), m[0])
        assertClose(Point(0.875f, 1f), m[1])
        assertClose(Point(0.5f, 0.5f), m[2])
    }

    @Test fun roundTripIsLossless() {
        val p = listOf(Point(0.3f, 0.4f), Point(0.62f, 0.81f))
        val there = CoordinateMapper.map(p, 1080, 1920, 3000, 4000)
        val back = CoordinateMapper.map(there, 3000, 4000, 1080, 1920, sensorAspect = 3000f / 4000f)
        p.zip(back).forEach { (e, a) -> assertClose(e, a) }
    }
}

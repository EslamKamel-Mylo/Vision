package com.mylo.vision.opencv

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.geometry.GeometryUtils
import com.mylo.vision.geometry.Homography
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.RgbImage
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import com.mylo.vision.profile.EgyptianNidProfile
import com.mylo.vision.cv.EdgeParams
import com.mylo.vision.cv.KotlinEdgeDetector
import com.mylo.vision.cv.QuadDetector
import com.mylo.vision.api.DetectionConfig
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.cos
import kotlin.math.sin
import kotlin.system.measureNanoTime

/** On-device checks: OpenCV loads, finds the same quad as the Kotlin backend, and timing. */
@RunWith(AndroidJUnit4::class)
class OpenCvBackendTest {
    private fun scene(w: Int, h: Int, q: Quad): GrayImage {
        val g = GrayImage(w, h)
        val inv = Homography.fromPoints(q.corners.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) }.toDoubleArray(), doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 1.0))
        for (y in 0 until h) for (x in 0 until w) {
            val p = inv.map(x.toDouble(), y.toDouble())
            g[x, y] = if (p.x in 0f..1f && p.y in 0f..1f) (if (p.x < 0.3f && p.y in 0.15f..0.6f) 90 else 210) else 50 + ((x * 7 + y * 3) % 23)
        }
        return g
    }

    private fun rect(cx: Float, cy: Float, w: Float, h: Float, deg: Float): Quad {
        val a = Math.toRadians(deg.toDouble()).toFloat(); val c = cos(a); val s = sin(a)
        fun p(dx: Float, dy: Float) = Point(cx + dx * c - dy * s, cy + dx * s + dy * c)
        return Quad(p(-w / 2, -h / 2), p(w / 2, -h / 2), p(w / 2, h / 2), p(-w / 2, h / 2))
    }

    @Test fun openCvLoadsAndMatchesKotlinBackend() {
        assertTrue("OpenCV native library failed to load", OpenCvVisionBackend.initialize())
        val truth = rect(320f, 240f, 320f, 202f, 17f)
        val img = scene(640, 480, truth)
        val cfg = DetectionConfig()
        val cvQuad = QuadDetector(cfg, EgyptianNidProfile.aspectRatio, OpenCvEdgeDetector()).detect(img).first().quad
        val ktQuad = QuadDetector(cfg, EgyptianNidProfile.aspectRatio, KotlinEdgeDetector()).detect(img).first().quad
        assertTrue(GeometryUtils.quadDistance(cvQuad, truth) < 3f)
        assertTrue(GeometryUtils.quadDistance(cvQuad, ktQuad) < 2f)
    }

    @Test fun edgeStageBenchmark() {
        OpenCvVisionBackend.initialize()
        val img = scene(640, 360, rect(320f, 180f, 300f, 189f, 5f))
        val cv = OpenCvEdgeDetector(); val kt = KotlinEdgeDetector(); val p = EdgeParams()
        repeat(10) { cv.detect(img, p); kt.detect(img, p) }
        val cvNs = (0 until 30).map { measureNanoTime { cv.detect(img, p) } }.sorted()[15]
        val ktNs = (0 until 30).map { measureNanoTime { kt.detect(img, p) } }.sorted()[15]
        println("NID_BENCH edge stage 640x360 median: opencv=${cvNs / 1e6} ms kotlin=${ktNs / 1e6} ms")
    }

    @Test fun warpRgbProducesRequestedSize() {
        OpenCvVisionBackend.initialize()
        val src = RgbImage(400, 300, IntArray(400 * 300) { -1 })
        val out = OpenCvPerspectiveWarper.warpRgb(src, Quad(Point(10f, 10f), Point(390f, 20f), Point(380f, 290f), Point(5f, 280f)), 320, 202)
        assertTrue(out.width == 320 && out.height == 202 && out.pixels[100] == -1)
    }

    @Test fun scannerUsesOpenCvBackend() {
        val scanner = EgyptianIdScanner.create { visionBackend = OpenCvVisionBackend.orFallback() }
        assertTrue(scanner.backend.name == "opencv")
    }
}

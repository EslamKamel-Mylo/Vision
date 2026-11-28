package com.mylo.vision.a4

import com.mylo.vision.a4.A4Synthetic.Background
import com.mylo.vision.a4.detection.A4PageDetector
import com.mylo.vision.a4.model.PageOrientation
import com.mylo.vision.model.Quad
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class A4DetectionTest {
    private val w = 960
    private val h = 1280
    private val diag = sqrt((w * w + h * h).toFloat())

    private fun assertDetected(quad: Quad, bg: Background = Background.DARK, orientation: PageOrientation? = null, paperLuma: Int = 225) {
        val img = A4Synthetic.scene(w, h, quad, bg, paperLuma = paperLuma)
        val outcome = A4PageDetector().detect(img)
        val r = assertNotNull(outcome.result, "page not detected (best rejected: ${outcome.bestRejected})")
        val err = A4Synthetic.cornerError(quad, r.corners, w, h)
        println("detected bg=$bg conf=${r.confidence} aspect=${r.estimatedAspectRatio} err=${err}px lowPass=${outcome.usedLowContrastPass} ${outcome.elapsedMs}ms")
        assertTrue(err < diag * 0.01f, "corner error ${err}px")
        assertTrue(r.isComplete, "page should be complete")
        if (orientation != null) assertEquals(orientation, r.orientation)
    }

    private fun assertRejected(quad: Quad, sheetW: Float, sheetH: Float, bg: Background = Background.DARK, config: com.mylo.vision.a4.detection.A4DetectionConfig = com.mylo.vision.a4.detection.A4DetectionConfig()) {
        val img = A4Synthetic.scene(w, h, quad, bg, sheetW = sheetW, sheetH = sheetH)
        val outcome = A4PageDetector(config).detect(img)
        assertNull(outcome.result, "non-A4 ${sheetW}x$sheetH reported as A4: ${outcome.result}")
    }

    @Test fun portraitFrontalOnDarkDesk() =
        assertDetected(A4Synthetic.rotatedRect(w / 2f, h / 2f, 660f, 660f * sqrt(2f), 0f), orientation = PageOrientation.PORTRAIT)

    @Test fun landscapePage() =
        assertDetected(A4Synthetic.rotatedRect(w / 2f, h / 2f, 880f, 880f / sqrt(2f), 0f), orientation = PageOrientation.LANDSCAPE)

    @Test fun rotatedPage() {
        for (deg in listOf(8f, 20f, -15f)) assertDetected(A4Synthetic.rotatedRect(w / 2f, h / 2f, 560f, 560f * sqrt(2f), deg), orientation = PageOrientation.PORTRAIT)
    }

    @Test fun pageRotated90IsLandscape() =
        assertDetected(A4Synthetic.rotatedRect(w / 2f, h / 2f, 620f, 620f * sqrt(2f), 90f), orientation = PageOrientation.LANDSCAPE)

    @Test fun perspectiveDistortedPage() {
        val cases = listOf(Triple(20f, 0f, 0f), Triple(0f, 18f, 5f), Triple(25f, -10f, -8f))
        for ((tx, ty, roll) in cases) assertDetected(A4Synthetic.projectedSheet(w, h, tx, ty, roll))
    }

    @Test fun smallerPageFartherAway() =
        assertDetected(A4Synthetic.projectedSheet(w, h, 10f, 0f, 3f, distanceMm = 700.0))

    @Test fun whitePaperOnLightDesk() =
        assertDetected(A4Synthetic.rotatedRect(w / 2f, h / 2f, 640f, 640f * sqrt(2f), 4f), Background.LIGHT, paperLuma = 236)

    @Test fun pageOnWoodGrain() =
        assertDetected(A4Synthetic.projectedSheet(w, h, 12f, 6f, -4f), Background.WOOD)

    @Test fun pageOnCheckeredSurface() =
        assertDetected(A4Synthetic.rotatedRect(w / 2f, h / 2f, 600f, 600f * sqrt(2f), -6f), Background.CHECKER)

    @Test fun rejectsIdCardShape() =
        assertRejected(A4Synthetic.rotatedRect(w / 2f, h / 2f, 760f, 760f / 1.586f, 0f), 85.6f, 53.98f)

    /** Letter (−8.5 %) is inside the default ±10 % (needed for tilted real photos); a tight tolerance rejects it. */
    @Test fun rejectsUsLetterWithTightTolerance() =
        assertRejected(A4Synthetic.rotatedRect(w / 2f, h / 2f, 680f, 680f * 11f / 8.5f, 0f), 215.9f, 279.4f,
            config = com.mylo.vision.a4.detection.A4DetectionConfig(aspectRatioTolerance = 0.07f))

    @Test fun rejectsSquareSheet() =
        assertRejected(A4Synthetic.rotatedRect(w / 2f, h / 2f, 700f, 700f, 0f), 200f, 200f)

    @Test fun rejectsLongReceiptLikeSheet() =
        assertRejected(A4Synthetic.rotatedRect(w / 2f, h / 2f, 420f, 420f * 2.2f, 0f), 100f, 220f)

    @Test fun blankFramesHaveNoPage() {
        assertNull(A4PageDetector().detect(A4Synthetic.flat(w, h, 40)).result)
        assertNull(A4PageDetector().detect(A4Synthetic.flat(w, h, 230)).result)
    }

    @Test fun partiallyVisiblePageIsNeverReportedComplete() {
        // Bottom ~56 px (4.4 % of the frame height) of the page outside the frame.
        val quad = A4Synthetic.rotatedRect(w / 2f, h / 2f + 230f, 660f, 660f * sqrt(2f), 0f)
        val r = A4PageDetector().detect(A4Synthetic.scene(w, h, quad)).result
        if (r != null) assertTrue(!r.isComplete, "page leaving the frame must be incomplete")
    }

    @Test fun cornersAreNormalizedAndClockwiseFromTopLeft() {
        val quad = A4Synthetic.rotatedRect(w / 2f, h / 2f, 600f, 600f * sqrt(2f), 12f)
        val r = assertNotNull(A4PageDetector().detect(A4Synthetic.scene(w, h, quad)).result)
        assertTrue(r.corners.all { it.x in 0f..1f && it.y in 0f..1f })
        val tl = r.corners[0]
        assertTrue(r.corners.all { tl.x + tl.y <= it.x + it.y + 1e-6f }, "first corner must be nearest the top-left")
        // Clockwise in y-down space: positive signed area.
        var s = 0f
        for (i in 0 until 4) { val a = r.corners[i]; val b = r.corners[(i + 1) % 4]; s += a.x * b.y - b.x * a.y }
        assertTrue(s > 0f, "corners must be clockwise")
    }
}

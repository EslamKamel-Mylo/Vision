package com.mylo.vision.a4

import com.mylo.vision.geometry.Homography
import com.mylo.vision.image.GrayImage
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Synthetic A4 scenes for platform-independent tests. These only exercise geometry; real photos
 * (lighting, paper texture, lens blur) are covered by the dataset test in jvmTest.
 */
object A4Synthetic {
    enum class Background { DARK, LIGHT, WOOD, CHECKER }

    /**
     * Renders a sheet with the physical size [sheetW] x [sheetH] (mm, any ratio) at [quad]
     * (TL, TR, BR, BL of the sheet), with contract-like text lines and a signature block.
     */
    fun scene(
        w: Int, h: Int, quad: Quad,
        background: Background = Background.DARK,
        paperLuma: Int = 225,
        sheetW: Float = 210f, sheetH: Float = 297f,
        withText: Boolean = true,
        withMarkers: Boolean = false,
        seed: Int = 11,
        /** Varies paragraph breaks, line lengths and headings: different values = different pages. */
        layoutSeed: Int = 0,
    ): GrayImage {
        val img = GrayImage(w, h)
        var s = seed
        fun rnd(): Int { s = s * 1103515245 + 12345; return (s ushr 16) and 0x7FFF }
        // Sheet in units of 0.25 mm.
        val pw = sheetW * 4f; val ph = sheetH * 4f
        val inv = Homography.fromPoints(
            quad.corners.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) }.toDoubleArray(),
            doubleArrayOf(0.0, 0.0, pw - 1.0, 0.0, pw - 1.0, ph - 1.0, 0.0, ph - 1.0),
        )
        val margin = 25f * 4f
        for (y in 0 until h) for (x in 0 until w) {
            val p = inv.map(x.toDouble(), y.toDouble())
            val v = if (p.x in 0f..(pw - 1f) && p.y in 0f..(ph - 1f)) {
                val inBody = p.x > margin && p.x < pw - margin && p.y > margin && p.y < ph - margin * 2.2f
                val line = ((p.y - margin) / 22f).toInt()
                val inLine = ((p.y - margin) % 22f) < 9f
                // Words: gaps every few characters, ragged right edge per line.
                val lineEnd = pw - margin - ((line * 37 + layoutSeed * 53) % 140) -
                    (if ((line + layoutSeed) % 7 == 6) (pw - 2 * margin) * ((line * 13 + layoutSeed * 29) % 60 + 20) / 100f else 0f)
                val gapLine = (line * 7 + layoutSeed * 13) % 11 == 0 || (layoutSeed > 0 && (line / (3 + layoutSeed % 4)) % 5 == 4)
                val heading = layoutSeed > 0 && (line + layoutSeed * 3) % 17 == 0
                val word = ((p.x / (if (heading) 12f else 7f)).toInt() + line + layoutSeed) % 9 != 0 && !gapLine
                val glyph = ((p.x / 2.5f).toInt() + (p.y / 3f).toInt()) % 3 != 0
                val text = withText && inBody && inLine && p.x < lineEnd && word && glyph
                val sig = withText && p.y > ph - margin * 1.9f && p.y < ph - margin * 1.75f &&
                    p.x > pw * 0.55f && p.x < pw - margin
                val marker = withMarkers && markerCentersMm(sheetW, sheetH).any { (mx, my) ->
                    val ddx = p.x / 4f - mx; val ddy = p.y / 4f - my
                    ddx * ddx + ddy * ddy <= MARKER_RADIUS_MM * MARKER_RADIUS_MM
                }
                when { marker -> 15; text -> 60; sig -> 50; else -> paperLuma - (rnd() % 7) }
            } else backgroundLuma(background, x, y, rnd())
            img[x, y] = v
        }
        return img
    }

    const val MARKER_RADIUS_MM = 5f

    /** Dark dots 15 mm in from each sheet corner (TL, TR, BR, BL), in sheet millimetres. */
    fun markerCentersMm(sheetW: Float = 210f, sheetH: Float = 297f): List<Pair<Float, Float>> =
        listOf(15f to 15f, sheetW - 15f to 15f, sheetW - 15f to sheetH - 15f, 15f to sheetH - 15f)

    fun toRgb(g: GrayImage): com.mylo.vision.image.RgbImage {
        val px = IntArray(g.width * g.height)
        for (i in px.indices) { val v = g.data[i].toInt() and 0xFF; px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
        return com.mylo.vision.image.RgbImage(g.width, g.height, px)
    }

    private fun backgroundLuma(bg: Background, x: Int, y: Int, r: Int): Int = when (bg) {
        Background.DARK -> 45 + (r % 24) - 12
        Background.LIGHT -> 190 + (r % 12) - 6
        // Wood: elongated grain in a mid tone.
        Background.WOOD -> 130 + (18 * sin(y * 0.09 + 3 * sin(x * 0.013))).toInt() + (r % 14) - 7
        Background.CHECKER -> 70 + ((x / 48 + y / 48) % 2) * 60 + (r % 10) - 5
    }

    /** Axis-aligned or rotated rectangle around ([cx], [cy]) with size [w] x [h], rotated [deg]. */
    fun rotatedRect(cx: Float, cy: Float, w: Float, h: Float, deg: Float): Quad {
        val a = deg * PI.toFloat() / 180f
        val c = cos(a); val s = sin(a)
        fun p(dx: Float, dy: Float) = Point(cx + dx * c - dy * s, cy + dx * s + dy * c)
        return Quad(p(-w / 2, -h / 2), p(w / 2, -h / 2), p(w / 2, h / 2), p(-w / 2, h / 2))
    }

    /**
     * Pinhole projection of a sheet ([sheetW] x [sheetH] mm) at [distanceMm], focal length
     * 0.75 x longest image side (typical phone main camera), with roll then tilts.
     * Returns corners in sheet order (sheet TL, TR, BR, BL).
     */
    fun projectedSheet(
        w: Int, h: Int, tiltXDeg: Float, tiltYDeg: Float, rollDeg: Float,
        sheetW: Float = 210f, sheetH: Float = 297f, distanceMm: Double = 420.0,
    ): Quad {
        val f = 0.75 * maxOf(w, h)
        val ax = tiltXDeg * PI / 180; val ay = tiltYDeg * PI / 180; val az = rollDeg * PI / 180
        fun proj(x0: Double, y0: Double): Point {
            var x = x0 * cos(az) - y0 * sin(az)
            var y = x0 * sin(az) + y0 * cos(az)
            var z = 0.0
            val y1 = y * cos(ax) - z * sin(ax); val z1 = y * sin(ax) + z * cos(ax)
            y = y1; z = z1
            val x2 = x * cos(ay) + z * sin(ay); val z2 = -x * sin(ay) + z * cos(ay)
            x = x2; z = z2 + distanceMm
            return Point((w / 2 + f * x / z).toFloat(), (h / 2 + f * y / z).toFloat())
        }
        val hw = sheetW / 2.0; val hh = sheetH / 2.0
        return Quad(proj(-hw, -hh), proj(hw, -hh), proj(hw, hh), proj(-hw, hh))
    }

    fun flat(w: Int, h: Int, v: Int): GrayImage = GrayImage(w, h).also { it.data.fill(v.toByte()) }

    /** Max distance between corresponding corners after aligning labels (label-independent). */
    fun cornerError(expected: Quad, actual: List<Point>, frameW: Int, frameH: Int): Float {
        val px = actual.map { Point(it.x * frameW, it.y * frameH) }
        var best = Float.MAX_VALUE
        val e = expected.corners
        for (shift in 0 until 4) for (dir in listOf(1, -1)) {
            var m = 0f
            for (i in 0 until 4) m = maxOf(m, e[i].distanceTo(px[((shift + dir * i) % 4 + 4) % 4]))
            best = minOf(best, m)
        }
        return best
    }
}

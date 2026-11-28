package com.mylo.vision

import com.mylo.vision.geometry.Homography
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.RgbImage
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import kotlin.math.cos
import kotlin.math.sin

/** Synthetic scenes for platform-independent tests (no real ID data). */
object Synthetic {
    /** Renders a textured light "card" onto a noisy dark background at the given corners. */
    fun scene(w: Int, h: Int, quad: Quad, cardLuma: Int = 215, bgLuma: Int = 50, seed: Int = 7, withPrint: Boolean = true): GrayImage {
        val img = GrayImage(w, h)
        var s = seed
        fun rnd(): Int { s = s * 1103515245 + 12345; return (s ushr 16) and 0x7FFF }
        val cw = 856; val ch = 540
        // Map scene pixel -> card coordinates through the inverse homography (card rect -> quad).
        val inv = Homography.fromPoints(
            quad.corners.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) }.toDoubleArray(),
            doubleArrayOf(0.0, 0.0, cw - 1.0, 0.0, cw - 1.0, ch - 1.0, 0.0, ch - 1.0),
        )
        for (y in 0 until h) for (x in 0 until w) {
            val p = inv.map(x.toDouble(), y.toDouble())
            val v = if (p.x in 0f..(cw - 1f) && p.y in 0f..(ch - 1f)) {
                // Some interior "print": text-like stripes and a dark portrait block.
                val inPhoto = p.x in 40f..230f && p.y in 70f..330f
                val stripe = (p.y.toInt() / 18) % 3 == 0 && p.x > 320 && p.x < 815 && p.y > 40 && p.y < 500 && (p.x.toInt() / 9) % 2 == 0
                when { withPrint && inPhoto -> 90; withPrint && stripe -> 110; else -> cardLuma }
            } else bgLuma + (rnd() % 30) - 15 + ((x / 40 + y / 40) % 2) * 10
            img[x, y] = v
        }
        return img
    }

    fun rotatedRect(cx: Float, cy: Float, w: Float, h: Float, deg: Float): Quad {
        val a = deg * kotlin.math.PI.toFloat() / 180f
        val c = cos(a); val s = sin(a)
        fun p(dx: Float, dy: Float) = Point(cx + dx * c - dy * s, cy + dx * s + dy * c)
        return Quad(p(-w / 2, -h / 2), p(w / 2, -h / 2), p(w / 2, h / 2), p(-w / 2, h / 2))
    }

    /** Pinhole projection of an 85.6 x 53.98 mm card at 260 mm, f = 0.75 * longest side. */
    fun projectedCard(w: Int, h: Int, tiltXDeg: Float, tiltYDeg: Float, rollDeg: Float): Quad {
        val f = 0.75 * maxOf(w, h)
        val ax = tiltXDeg * kotlin.math.PI / 180; val ay = tiltYDeg * kotlin.math.PI / 180; val az = rollDeg * kotlin.math.PI / 180
        fun proj(x0: Double, y0: Double): Point {
            // roll (z), then tilt about x, then about y.
            var x = x0 * kotlin.math.cos(az) - y0 * kotlin.math.sin(az)
            var y = x0 * kotlin.math.sin(az) + y0 * kotlin.math.cos(az)
            var z = 0.0
            val y1 = y * kotlin.math.cos(ax) - z * kotlin.math.sin(ax); val z1 = y * kotlin.math.sin(ax) + z * kotlin.math.cos(ax)
            y = y1; z = z1
            val x2 = x * kotlin.math.cos(ay) + z * kotlin.math.sin(ay); val z2 = -x * kotlin.math.sin(ay) + z * kotlin.math.cos(ay)
            x = x2; z = z2 + 260.0
            return Point((w / 2 + f * x / z).toFloat(), (h / 2 + f * y / z).toFloat())
        }
        val cw = 85.6 / 2; val ch = 53.98 / 2
        return com.mylo.vision.geometry.GeometryUtils.orderCorners(listOf(proj(-cw, -ch), proj(cw, -ch), proj(cw, ch), proj(-cw, ch)))
    }

    fun grayToRgb(g: GrayImage): RgbImage {
        val px = IntArray(g.width * g.height)
        for (i in px.indices) { val v = g.data[i].toInt() and 0xFF; px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
        return RgbImage(g.width, g.height, px)
    }

    fun flat(w: Int, h: Int, v: Int): GrayImage = GrayImage(w, h).also { it.data.fill(v.toByte()) }
}

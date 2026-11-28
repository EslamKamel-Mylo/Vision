package com.mylo.vision.a4.detection

import com.mylo.vision.a4.model.PageOrientation
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min

/** Corner ordering and orientation helpers for A4 pages (image-space conventions). */
public object PageCorners {

    /**
     * Orders 4 points clockwise (screen space, `y` down) starting with the point nearest the image's
     * top-left (smallest `x + y`). Unlike the ID-card ordering this does not force a long edge on top,
     * so a portrait page keeps its short edge as `TL–TR`.
     */
    public fun order(points: List<Point>): Quad {
        require(points.size == 4) { "A page needs exactly 4 corners" }
        val cx = points.sumOf { it.x.toDouble() }.toFloat() / 4f
        val cy = points.sumOf { it.y.toDouble() }.toFloat() / 4f
        val cw = points.sortedBy { atan2((it.y - cy).toDouble(), (it.x - cx).toDouble()) }
        var start = 0
        for (i in 1 until 4) if (cw[i].x + cw[i].y < cw[start].x + cw[start].y) start = i
        return Quad(cw[start], cw[(start + 1) % 4], cw[(start + 2) % 4], cw[(start + 3) % 4])
    }

    /**
     * [PageOrientation.PORTRAIT] when the left/right edges (TL–BL, TR–BR) are longer than the
     * top/bottom edges. [PageOrientation.UNKNOWN] when they are within [ambiguity] of each other
     * (strong foreshortening, or a page rotated ~45°).
     */
    public fun orientation(quad: Quad, ambiguity: Float = 0.05f): PageOrientation {
        val vertical = quad.meanHeight()
        val horizontal = quad.meanWidth()
        if (vertical <= 0f || horizontal <= 0f) return PageOrientation.UNKNOWN
        val ratio = max(vertical, horizontal) / min(vertical, horizontal)
        if (ratio < 1f + ambiguity) return PageOrientation.UNKNOWN
        return if (vertical > horizontal) PageOrientation.PORTRAIT else PageOrientation.LANDSCAPE
    }

    /**
     * Fraction (0..1) of how far the page sits inside the frame: 1 when every corner is at least
     * [margin] (fraction of the frame size) from the border, decreasing as corners leave the frame.
     */
    public fun completeness(quad: Quad, frameWidth: Int, frameHeight: Int, margin: Float): Float {
        val mx = margin * frameWidth; val my = margin * frameHeight
        var worst = 0f
        for (p in quad.corners) {
            val outX = max(mx - p.x, p.x - (frameWidth - 1 - mx)).coerceAtLeast(0f) / frameWidth
            val outY = max(my - p.y, p.y - (frameHeight - 1 - my)).coerceAtLeast(0f) / frameHeight
            worst = max(worst, max(outX, outY))
        }
        // 10 % of the frame outside -> 0.
        return (1f - worst / 0.10f).coerceIn(0f, 1f)
    }
}

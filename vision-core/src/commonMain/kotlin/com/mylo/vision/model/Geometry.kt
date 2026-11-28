package com.mylo.vision.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A 2D point.
 *
 * Unless stated otherwise, points exposed by the public API are **normalized** to the *upright*
 * image (i.e. after the camera/EXIF rotation has been applied):
 *  - origin `(0, 0)` is the top-left corner of the upright image,
 *  - `x` grows to the right and `y` grows downwards,
 *  - `(1, 1)` is the bottom-right corner.
 *
 * Multiply by the upright width/height to obtain pixel coordinates.
 */
public data class Point(val x: Float, val y: Float) {
    public operator fun plus(o: Point): Point = Point(x + o.x, y + o.y)
    public operator fun minus(o: Point): Point = Point(x - o.x, y - o.y)
    public operator fun times(s: Float): Point = Point(x * s, y * s)
    public fun distanceTo(o: Point): Float {
        val dx = x - o.x
        val dy = y - o.y
        return sqrt(dx * dx + dy * dy)
    }
    public fun scale(sx: Float, sy: Float): Point = Point(x * sx, y * sy)
}

/** Axis-aligned rectangle; same coordinate conventions as [Point]. */
public data class Rect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/**
 * A quadrilateral with corners in **document order**: top-left, top-right, bottom-right,
 * bottom-left (clockwise in image space, `y` down). "Top" refers to the document's own top edge
 * once orientation is resolved, which is not necessarily the top of the camera frame.
 */
public data class Quad(val topLeft: Point, val topRight: Point, val bottomRight: Point, val bottomLeft: Point) {
    public val corners: List<Point> get() = listOf(topLeft, topRight, bottomRight, bottomLeft)

    public fun boundingBox(): Rect {
        val xs = corners.map { it.x }
        val ys = corners.map { it.y }
        return Rect(xs.min(), ys.min(), xs.max(), ys.max())
    }

    /** Shoelace area (always positive). */
    public fun area(): Float {
        val c = corners
        var s = 0f
        for (i in 0 until 4) {
            val a = c[i]
            val b = c[(i + 1) % 4]
            s += a.x * b.y - b.x * a.y
        }
        return abs(s) / 2f
    }

    public fun map(transform: (Point) -> Point): Quad =
        Quad(transform(topLeft), transform(topRight), transform(bottomRight), transform(bottomLeft))

    public fun scale(sx: Float, sy: Float): Quad = map { it.scale(sx, sy) }

    /** Rotates corner labels by 180°: the same physical quad, seen with the document upside down. */
    public fun rotated180(): Quad = Quad(bottomRight, bottomLeft, topLeft, topRight)

    /** Mean of the two horizontal (top/bottom) edge lengths. */
    public fun meanWidth(): Float = (topLeft.distanceTo(topRight) + bottomLeft.distanceTo(bottomRight)) / 2f

    /** Mean of the two vertical (left/right) edge lengths. */
    public fun meanHeight(): Float = (topLeft.distanceTo(bottomLeft) + topRight.distanceTo(bottomRight)) / 2f

    public companion object {
        public fun fromList(points: List<Point>): Quad {
            require(points.size == 4) { "A quad needs exactly 4 points" }
            return Quad(points[0], points[1], points[2], points[3])
        }
    }
}

internal fun Float.clamp01(): Float = max(0f, min(1f, this))

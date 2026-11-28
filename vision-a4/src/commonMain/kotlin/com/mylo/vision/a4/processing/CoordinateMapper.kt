package com.mylo.vision.a4.processing

import com.mylo.vision.model.Point

/**
 * Maps normalized upright coordinates between two images of the **same scene** taken by the same
 * camera but with different resolutions and possibly different aspect ratios, e.g. the 640×480
 * analysis stream and the 4000×3000 still capture.
 *
 * Model: both images are the largest centred rectangle of their own aspect ratio inside the sensor
 * (CameraX / AVFoundation behaviour without a custom crop or ViewPort). With equal aspect ratios this
 * is a plain identity on normalized coordinates. When they differ, the narrower field of view is a
 * centred crop of the wider one.
 *
 * Rotation and mirroring are **not** handled here: both inputs must already be upright (camera
 * rotation applied, EXIF applied) and both mirrored or both not mirrored.
 */
public object CoordinateMapper {

    /**
     * @param sensorAspect upright width/height of the full sensor area. Defaults to the target's aspect,
     *   which is right when the still capture uses the full sensor (the usual case).
     */
    public fun map(
        points: List<Point>,
        fromWidth: Int, fromHeight: Int,
        toWidth: Int, toHeight: Int,
        sensorAspect: Float = toWidth.toFloat() / toHeight,
    ): List<Point> {
        require(fromWidth > 0 && fromHeight > 0 && toWidth > 0 && toHeight > 0) { "Invalid image size" }
        val from = coverage(fromWidth.toFloat() / fromHeight, sensorAspect)
        val to = coverage(toWidth.toFloat() / toHeight, sensorAspect)
        return points.map { p ->
            // normalized(from) -> sensor fraction (centred) -> normalized(to)
            val sx = 0.5f + (p.x - 0.5f) * from.first
            val sy = 0.5f + (p.y - 0.5f) * from.second
            Point(0.5f + (sx - 0.5f) / to.first, 0.5f + (sy - 0.5f) / to.second)
        }
    }

    /** Normalized → pixel coordinates (pixel centres at integers, matching the warper). */
    public fun toPixels(points: List<Point>, width: Int, height: Int): List<Point> =
        points.map { Point(it.x * width, it.y * height) }

    /** Fraction of the sensor width/height covered by an image of aspect [aspect]. */
    private fun coverage(aspect: Float, sensor: Float): Pair<Float, Float> =
        if (aspect >= sensor) 1f to sensor / aspect else aspect / sensor to 1f
}

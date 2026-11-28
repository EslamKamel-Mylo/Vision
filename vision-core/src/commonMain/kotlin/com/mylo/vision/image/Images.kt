package com.mylo.vision.image

/**
 * Something that can be sampled as 8-bit luminance in **upright** coordinates.
 * Implementations: [GrayImage] (already upright), [LumaFrame] (raw camera buffer + rotation),
 * [RgbImage] (via luma conversion).
 */
public interface LumaSource {
    public val uprightWidth: Int
    public val uprightHeight: Int

    /** Bilinear luminance sample at upright pixel coordinates (pixel centers at integer values). */
    public fun sampleLuma(u: Float, v: Float): Float
}

/** Single channel 8-bit image. `data[y * width + x]`, values read as unsigned. */
public class GrayImage(public val width: Int, public val height: Int, public val data: ByteArray = ByteArray(width * height)) : LumaSource {
    init {
        require(width > 0 && height > 0) { "Invalid size ${width}x$height" }
        require(data.size >= width * height) { "Buffer too small" }
    }

    override val uprightWidth: Int get() = width
    override val uprightHeight: Int get() = height

    public operator fun get(x: Int, y: Int): Int = data[y * width + x].toInt() and 0xFF

    public operator fun set(x: Int, y: Int, v: Int) {
        data[y * width + x] = v.coerceIn(0, 255).toByte()
    }

    override fun sampleLuma(u: Float, v: Float): Float = bilinear(data, width, height, width, 0, u, v)
}

/** 32-bit ARGB image, upright. `pixels[y * width + x]`. */
public class RgbImage(public val width: Int, public val height: Int, public val pixels: IntArray = IntArray(width * height)) : LumaSource {
    init {
        require(width > 0 && height > 0) { "Invalid size ${width}x$height" }
        require(pixels.size >= width * height) { "Buffer too small" }
    }

    override val uprightWidth: Int get() = width
    override val uprightHeight: Int get() = height

    override fun sampleLuma(u: Float, v: Float): Float {
        val xc = u.coerceIn(0f, (width - 1).toFloat()); val yc = v.coerceIn(0f, (height - 1).toFloat())
        val x0 = xc.toInt(); val y0 = yc.toInt()
        val x1 = if (x0 + 1 < width) x0 + 1 else x0
        val y1 = if (y0 + 1 < height) y0 + 1 else y0
        val fx = xc - x0; val fy = yc - y0
        val a = luma(pixels[y0 * width + x0]); val b = luma(pixels[y0 * width + x1])
        val c = luma(pixels[y1 * width + x0]); val d = luma(pixels[y1 * width + x1])
        val top = a + (b - a) * fx
        val bot = c + (d - c) * fx
        return top + (bot - top) * fy
    }

    public fun toGray(): GrayImage {
        val out = ByteArray(width * height)
        for (i in 0 until width * height) out[i] = luma(pixels[i]).toByte()
        return GrayImage(width, height, out)
    }

    /** Zeroes the pixel buffer (used to drop sensitive data early). */
    public fun wipe() {
        pixels.fill(0)
    }

    public companion object {
        public fun luma(argb: Int): Int {
            val r = (argb shr 16) and 0xFF
            val g = (argb shr 8) and 0xFF
            val b = argb and 0xFF
            return (r * 77 + g * 150 + b * 29) shr 8
        }
    }
}

/**
 * A raw camera luminance plane (e.g. the Y plane of YUV_420_888 / NV12) plus the rotation needed
 * to make it upright. No copy or rotation is performed: the analysis pipeline samples it directly.
 *
 * @param rotationDegrees clockwise rotation (0, 90, 180, 270) that turns the raw buffer upright.
 *   This matches CameraX `ImageInfo.rotationDegrees`.
 * @param mirrored whether the upright image should be mirrored horizontally (front camera).
 */
public class LumaFrame(
    public val width: Int,
    public val height: Int,
    public val data: ByteArray,
    public val rowStride: Int = width,
    public val rotationDegrees: Int = 0,
    public val mirrored: Boolean = false,
    public val timestampNanos: Long = 0L,
) : LumaSource {
    init {
        require(rotationDegrees in setOf(0, 90, 180, 270)) { "rotationDegrees must be 0/90/180/270" }
        require(rowStride >= width && data.size >= rowStride * (height - 1) + width) { "Buffer too small for ${width}x$height stride $rowStride" }
    }

    override val uprightWidth: Int = if (rotationDegrees % 180 == 0) width else height
    override val uprightHeight: Int = if (rotationDegrees % 180 == 0) height else width

    // raw = A * upright + c (affine), precomputed.
    internal val ax: Float
    internal val bx: Float
    internal val cx: Float
    internal val ay: Float
    internal val by: Float
    internal val cy: Float

    init {
        var a1 = 0f; var b1 = 0f; var c1 = 0f; var a2 = 0f; var b2 = 0f; var c2 = 0f
        when (rotationDegrees) {
            0 -> { a1 = 1f; b2 = 1f }
            90 -> { b1 = 1f; a2 = -1f; c2 = (height - 1).toFloat() }
            180 -> { a1 = -1f; c1 = (width - 1).toFloat(); b2 = -1f; c2 = (height - 1).toFloat() }
            270 -> { b1 = -1f; c1 = (width - 1).toFloat(); a2 = 1f }
        }
        if (mirrored) {
            // u -> (uprightWidth - 1 - u)
            val w1 = (uprightWidth - 1).toFloat()
            c1 += a1 * w1; a1 = -a1
            c2 += a2 * w1; a2 = -a2
        }
        ax = a1; bx = b1; cx = c1; ay = a2; by = b2; cy = c2
    }

    override fun sampleLuma(u: Float, v: Float): Float {
        val x = ax * u + bx * v + cx
        val y = ay * u + by * v + cy
        return bilinear(data, width, height, rowStride, 0, x, y)
    }

    /** Integer (nearest) access in upright coordinates. */
    public fun lumaAt(u: Int, v: Int): Int {
        val x = (ax * u + bx * v + cx).toInt()
        val y = (ay * u + by * v + cy).toInt()
        return data[y * rowStride + x].toInt() and 0xFF
    }
}

internal fun bilinear(data: ByteArray, w: Int, h: Int, stride: Int, offset: Int, x: Float, y: Float): Float {
    val xc = x.coerceIn(0f, (w - 1).toFloat())
    val yc = y.coerceIn(0f, (h - 1).toFloat())
    val x0 = xc.toInt()
    val y0 = yc.toInt()
    val x1 = if (x0 + 1 < w) x0 + 1 else x0
    val y1 = if (y0 + 1 < h) y0 + 1 else y0
    val fx = xc - x0
    val fy = yc - y0
    val r0 = offset + y0 * stride
    val r1 = offset + y1 * stride
    val p00 = data[r0 + x0].toInt() and 0xFF
    val p10 = data[r0 + x1].toInt() and 0xFF
    val p01 = data[r1 + x0].toInt() and 0xFF
    val p11 = data[r1 + x1].toInt() and 0xFF
    val top = p00 + (p10 - p00) * fx
    val bot = p01 + (p11 - p01) * fx
    return top + (bot - top) * fy
}

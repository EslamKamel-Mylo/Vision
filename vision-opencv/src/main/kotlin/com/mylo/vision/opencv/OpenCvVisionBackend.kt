package com.mylo.vision.opencv

import android.graphics.Bitmap
import android.util.Log
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.LumaSource
import com.mylo.vision.image.RgbImage
import com.mylo.vision.image.bitmapToRgb
import com.mylo.vision.image.rgbToBitmap
import com.mylo.vision.model.Quad
import com.mylo.vision.cv.EdgeDetector
import com.mylo.vision.cv.EdgeMap
import com.mylo.vision.cv.EdgeParams
import com.mylo.vision.cv.KotlinPerspectiveWarper
import com.mylo.vision.cv.KotlinVisionBackend
import com.mylo.vision.cv.PerspectiveWarper
import com.mylo.vision.cv.VisionBackend
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Scalar
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max

/**
 * OpenCV-accelerated pixel operations (native, NEON optimised). Candidate assembly, scoring,
 * classification and quality remain the shared Kotlin implementation, so results match the
 * portable backend.
 */
public object OpenCvVisionBackend : VisionBackend {
    override val name: String = "opencv"
    override fun createEdgeDetector(): EdgeDetector = OpenCvEdgeDetector()
    override val warper: PerspectiveWarper = OpenCvPerspectiveWarper

    @Volatile private var loaded: Boolean? = null

    /** Loads the native library once. Returns false when OpenCV is unavailable on this device/ABI. */
    public fun initialize(): Boolean {
        loaded?.let { return it }
        synchronized(this) {
            loaded?.let { return it }
            val ok = runCatching { OpenCVLoader.initLocal() }.getOrElse {
                Log.w("Vision", "OpenCV failed to load: ${it.javaClass.simpleName}")
                false
            }
            loaded = ok
            return ok
        }
    }

    /** OpenCV when it loads, otherwise the portable Kotlin backend. */
    public fun orFallback(): VisionBackend = if (initialize()) this else KotlinVisionBackend
}

/** Blur + Sobel + Canny in OpenCV; gradients are exported for the shared edge-support scoring. */
public class OpenCvEdgeDetector : EdgeDetector {
    private val src = Mat(); private val blurred = Mat()
    private val dx = Mat(); private val dy = Mat(); private val edges = Mat()
    // Reused between frames: the returned EdgeMap is only valid until the next detect() call.
    private var gxBuf = ShortArray(0); private var gyBuf = ShortArray(0)
    private var eBuf = ByteArray(0); private var bBuf = ByteArray(0)

    override fun detect(gray: GrayImage, params: EdgeParams): EdgeMap {
        val w = gray.width; val h = gray.height; val n = w * h
        if (src.rows() != h || src.cols() != w) src.create(h, w, CvType.CV_8UC1)
        src.put(0, 0, gray.data)
        val k = if (params.blurKernel >= 5) 5 else 3
        Imgproc.GaussianBlur(src, blurred, Size(k.toDouble(), k.toDouble()), 0.0)
        Imgproc.Sobel(blurred, dx, CvType.CV_16S, 1, 0, 3)
        Imgproc.Sobel(blurred, dy, CvType.CV_16S, 0, 1, 3)
        if (gxBuf.size != n) { gxBuf = ShortArray(n); gyBuf = ShortArray(n); eBuf = ByteArray(n); bBuf = ByteArray(n) }
        val gx = gxBuf; val gy = gyBuf
        dx.get(0, 0, gx); dy.get(0, 0, gy)
        // Same auto-threshold rule as the Kotlin detector (percentile of the L1 magnitude).
        val hist = IntArray(2048)
        for (i in 0 until n) { val m = abs(gx[i].toInt()) + abs(gy[i].toInt()); hist[if (m > 2047) 2047 else m]++ }
        val nonZero = (n - hist[0]).coerceAtLeast(1)
        val target = (nonZero * params.highPercentile).toInt()
        var acc = 0; var pct = 2047
        for (v in 1 until 2048) { acc += hist[v]; if (acc >= target) { pct = v; break } }
        val high = max(params.minHighThreshold, pct).toDouble()
        Imgproc.Canny(dx, dy, edges, high * params.lowRatio, high, false)
        val e = eBuf
        edges.get(0, 0, e)
        for (i in 0 until n) if (e[i].toInt() != 0) e[i] = 1
        val b = bBuf
        blurred.get(0, 0, b)
        return EdgeMap(w, h, e, gx, gy, GrayImage(w, h, b))
    }

    /** Releases native buffers. The detector must not be used afterwards. */
    public fun release() {
        src.release(); blurred.release(); dx.release(); dy.release(); edges.release()
    }

    protected fun finalize(): Unit = release()
}

public object OpenCvPerspectiveWarper : PerspectiveWarper {
    override fun warpRgb(source: RgbImage, quad: Quad, outWidth: Int, outHeight: Int, outsideColor: Int): RgbImage {
        val srcBmp = rgbToBitmap(source)
        val srcMat = Mat(); val dstMat = Mat()
        val from = MatOfPoint2f(*quad.corners.map { Point(it.x.toDouble(), it.y.toDouble()) }.toTypedArray())
        val to = MatOfPoint2f(
            Point(0.0, 0.0), Point(outWidth - 1.0, 0.0), Point(outWidth - 1.0, outHeight - 1.0), Point(0.0, outHeight - 1.0),
        )
        var m: Mat? = null
        try {
            Utils.bitmapToMat(srcBmp, srcMat)
            m = Imgproc.getPerspectiveTransform(from, to)
            // INTER_AREA is not supported by warpPerspective; LINEAR on a pre-bounded source is fine.
            // Bitmap -> Mat gives RGBA channel order.
            val fill = Scalar(((outsideColor shr 16) and 0xFF).toDouble(), ((outsideColor shr 8) and 0xFF).toDouble(), (outsideColor and 0xFF).toDouble(), 255.0)
            Imgproc.warpPerspective(srcMat, dstMat, m, Size(outWidth.toDouble(), outHeight.toDouble()), Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, fill)
            val out = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(dstMat, out)
            return bitmapToRgb(out).also { out.recycle() }
        } finally {
            srcBmp.recycle(); srcMat.release(); dstMat.release(); from.release(); to.release(); m?.release()
        }
    }

    /** Small luma crops (classification/quality) sample camera buffers directly; Kotlin is faster here. */
    override fun warpLuma(source: LumaSource, quad: Quad, outWidth: Int, outHeight: Int): GrayImage =
        KotlinPerspectiveWarper.warpLuma(source, quad, outWidth, outHeight)
}

package com.mylo.vision.a4

import com.mylo.vision.a4.capture.A4AutoCaptureConfig
import com.mylo.vision.a4.capture.A4AutoCaptureEngine
import com.mylo.vision.a4.capture.PageSignature
import com.mylo.vision.a4.detection.A4PageDetector
import com.mylo.vision.a4.detection.A4SourceKind
import com.mylo.vision.a4.detection.PageCorners
import com.mylo.vision.geometry.GeometryUtils
import com.mylo.vision.geometry.Homography
import com.mylo.vision.image.GrayImage
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import com.mylo.vision.a4.quality.PageQualityMetrics
import com.mylo.vision.a4.quality.PageQualityConfig
import com.mylo.vision.cv.KotlinPerspectiveWarper
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.RgbImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Reproduces the layout of real Mylo/B.TECH contract pages (landscape A4, printed rounded frame a few
 * mm inside the paper edge, vertical column divider, header logo band, barcode, signature box, dense
 * two-column text) and replays a hand-held live sequence through the same detector + auto-capture
 * engine + page signature as the scanner. Prints which gate blocks capture on each frame.
 */
class ContractLiveDiagnosticTest {

    /** Page content in sheet millimetres (landscape 297 x 210). Returns ink luma or -1 for paper. */
    private fun contractInk(xm: Float, ym: Float): Int {
        // Header logo band.
        if (ym in 3f..11f && xm in 110f..190f && ((xm * 1.7f).toInt() % 5 != 0)) return if (xm < 140f) 150 else 25
        // Printed rounded frame (0.6 mm line): x 2..295, y 12..201, corner radius 4 mm.
        val fx0 = 2f; val fx1 = 295f; val fy0 = 12f; val fy1 = 201f; val r = 4f; val t = 0.6f
        val onV = (kotlin.math.abs(xm - fx0) < t || kotlin.math.abs(xm - fx1) < t) && ym in fy0 + r..fy1 - r
        val onH = (kotlin.math.abs(ym - fy0) < t || kotlin.math.abs(ym - fy1) < t) && xm in fx0 + r..fx1 - r
        if (onV || onH) return 30
        for ((cx, cy) in listOf(fx0 + r to fy0 + r, fx1 - r to fy0 + r, fx1 - r to fy1 - r, fx0 + r to fy1 - r)) {
            val d = kotlin.math.sqrt((xm - cx) * (xm - cx) + (ym - cy) * (ym - cy))
            val inCorner = (xm < fx0 + r || xm > fx1 - r) && (ym < fy0 + r || ym > fy1 - r)
            if (inCorner && kotlin.math.abs(d - r) < t && ((xm - cx) * (if (cx < 100) -1 else 1) >= 0) && ((ym - cy) * (if (cy < 100) -1 else 1) >= 0)) return 30
        }
        // Column divider.
        if (kotlin.math.abs(xm - 148.5f) < 0.5f && ym in fy0..190f) return 30
        // Barcode bottom-left.
        if (ym in 186f..196f && xm in 6f..66f && ((xm * 3.1f).toInt() % 3 != 0) && ((xm * 7.3f).toInt() % 5 < 3)) return 15
        // Signature box.
        val sb = (ym in 185f..200f && xm in 104f..192f) && (kotlin.math.abs(xm - 104f) < 0.4f || kotlin.math.abs(xm - 192f) < 0.4f || kotlin.math.abs(ym - 185f) < 0.4f || kotlin.math.abs(ym - 200f) < 0.4f)
        if (sb) return 40
        // Dense two-column text, 3.3 mm line pitch, ragged right, paragraph headings.
        for ((c0, c1) in listOf(6f to 144f, 153f to 291f)) {
            if (xm !in c0..c1 || ym !in 16f..180f) continue
            val line = ((ym - 16f) / 3.3f).toInt()
            if ((ym - 16f) % 3.3f > 2.0f) return -1
            if (line % 11 == 7) return -1 // paragraph gap
            val end = c1 - (line * 23 % 40)
            if (xm > end) return -1
            val glyph = ((xm / 0.7f).toInt() + line) % 4 != 0 && ((xm / 4.1f).toInt() + line) % 7 != 0
            return if (glyph) 35 else -1
        }
        return -1
    }

    /** Renders the sheet at [quad] (sheet TL, TR, BR, BL) on a textured mid-tone desk with sensor noise. */
    private fun render(w: Int, h: Int, quad: Quad, seed: Int, desk: Int = 140, paper: Int = 228): GrayImage {
        val img = GrayImage(w, h)
        val sw = 297f; val sh = 210f
        val inv = Homography.fromPoints(
            quad.corners.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) }.toDoubleArray(),
            doubleArrayOf(0.0, 0.0, sw.toDouble(), 0.0, sw.toDouble(), sh.toDouble(), 0.0, sh.toDouble()),
        )
        var s = seed
        fun rnd(): Int { s = s * 1103515245 + 12345; return (s ushr 16) and 0x7FFF }
        for (y in 0 until h) for (x in 0 until w) {
            val p = inv.map(x.toDouble(), y.toDouble())
            val n = rnd() % 9 - 4
            img[x, y] = if (p.x in 0f..sw && p.y in 0f..sh) {
                // Mild lighting gradient across the sheet.
                val light = (paper - (p.x / sw) * 12f - (p.y / sh) * 8f).toInt()
                val ink = contractInk(p.x, p.y)
                (if (ink >= 0) ink else light) + n
            } else desk + (14 * sin(y * 0.05 + 2 * sin(x * 0.01))).toInt() + n
        }
        return img
    }

    private fun rect(cx: Float, cy: Float, w: Float, h: Float, deg: Float): Quad {
        val a = deg * PI.toFloat() / 180f; val c = cos(a); val s = sin(a)
        fun p(dx: Float, dy: Float) = Point(cx + dx * c - dy * s, cy + dx * s + dy * c)
        return Quad(p(-w / 2, -h / 2), p(w / 2, -h / 2), p(w / 2, h / 2), p(-w / 2, h / 2))
    }

    @Test fun handHeldContractSequence() {
        // Phone held in portrait over a landscape contract page: the sheet appears rotated ~90°.
        val w = 960; val h = 1280
        val detector = A4PageDetector()
        var t = 0L
        val engine = A4AutoCaptureEngine(A4AutoCaptureConfig(), true) { t }.also { it.start() }
        var captured = -1
        var paperHits = 0; var other = 0
        for (i in 0 until 30) {
            t += 66 // ~15 fps analysis
            val jx = (sin(i * 1.3) * 1.5).toFloat(); val jy = (cos(i * 0.9) * 1.5).toFloat(); val jr = (sin(i * 0.7) * 0.15).toFloat()
            val truth = rect(w / 2f + jx, h / 2f + jy, 880f, 880f * 297f / 210f / 1.414f * 1.414f / 1.414f, 90f + 2f + jr)
            // 880 px long side mapped from 297 mm: build from long/short explicitly.
            val sheet = rect(w / 2f + jx, h / 2f + jy, 1060f, 1060f / 1.41428f, 90f + 2f + jr)
            val frame = render(w, h, sheet, seed = 100 + i)
            val out = detector.detect(frame, A4SourceKind.LIVE_FRAME)
            val r = out.result
            val sig = if (r != null && out.quadPx != null) PageSignature.compute(frame, out.quadPx!!) else null
            val d = engine.onFrame(r, sig)
            val err = out.quadPx?.let { GeometryUtils.quadDistance(PageCorners.order(sheet.corners), it) }
            if (err != null && err < 15f) paperHits++ else if (r != null) other++
            println(
                "frame $i: ${d.state} hint=${d.hint} progress=${"%.2f".format(d.stabilityProgress)} " +
                    "conf=${r?.confidence?.let { "%.2f".format(it) }} aspect=${r?.estimatedAspectRatio?.let { "%.3f".format(it) }} " +
                    "cornerErr=${err?.let { "%.1f".format(it) }}px complete=${r?.isComplete} q=${r?.quality?.issues} " +
                    "cand=${out.candidate?.let { "geo %.2f asp %.2f paper %.2f cont %.2f".format(it.geometryScore, it.aspectScore, it.paperScore, it.edgeContinuation) }} " +
                    "rejected=${out.bestRejected?.let { "conf %.2f".format(it.confidence) }} ${"%.0f".format(out.elapsedMs)}ms",
            )
            if (d.triggerCapture) { captured = i; break }
            @Suppress("UNUSED_VARIABLE") val unused = truth
        }
        println("RESULT: captured at frame $captured; frames on the paper outline: $paperHits, on something else: $other")
    }

    /**
     * Real photos: `./gradlew :vision-a4:jvmTest --tests '*ContractLiveDiagnosticTest*' -Pa4.dataset.dir=<folder>`.
     * Each photo is downscaled to the sample app's live stream size (long side 1280) and analysed as a
     * LIVE frame, then the full photo is analysed as a STILL. Prints the gates and raw measurements.
     */
    @Test fun realPhotosAsLiveFrames() {
        val dir = System.getProperty("a4.dataset.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }
            ?: run { println("a4.dataset.dir not set; skipping"); return }
        val cfg = PageQualityConfig()
        val files = dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png") }.sortedBy { it.name }.toList()
        for (f in files) {
            val b = ImageIO.read(f) ?: continue
            val px = IntArray(b.width * b.height); b.getRGB(0, 0, b.width, b.height, px, 0, b.width)
            val full = RgbImage(b.width, b.height, px)
            val s = 1280f / maxOf(b.width, b.height)
            val live = if (s < 1f) ImageOps.resize(full, (b.width * s).toInt(), (b.height * s).toInt()) else full
            val debug = System.getProperty("a4.debug.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.also { it.mkdirs() }
            for ((label, img, kind) in listOf(Triple("LIVE ${live.width}x${live.height}", live.toGray(), A4SourceKind.LIVE_FRAME), Triple("STILL ${b.width}x${b.height}", full.toGray(), A4SourceKind.STILL))) {
                val out = A4PageDetector().detect(img, kind)
                val r = out.result
                if (debug != null && kind == A4SourceKind.LIVE_FRAME) {
                    val bi = java.awt.image.BufferedImage(live.width, live.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
                    bi.setRGB(0, 0, live.width, live.height, live.pixels, 0, live.width)
                    val g = bi.createGraphics()
                    g.stroke = java.awt.BasicStroke(4f)
                    fun draw(q: Quad?, c: java.awt.Color) {
                        if (q == null) return
                        g.color = c
                        for (k in 0 until 4) { val a = q.corners[k]; val bb = q.corners[(k + 1) % 4]; g.drawLine(a.x.toInt(), a.y.toInt(), bb.x.toInt(), bb.y.toInt()) }
                    }
                    draw(out.bestRejected?.quadPx, java.awt.Color.RED)
                    draw(out.quadPx, java.awt.Color.GREEN)
                    g.dispose()
                    ImageIO.write(bi, "jpg", File(debug, f.nameWithoutExtension.replace(" ", "_") + "_live.jpg"))
                }
                val m = out.quadPx?.let { q ->
                    val long = (0 until 4).maxOf { q.corners[it].distanceTo(q.corners[(it + 1) % 4]) }
                    val ml = minOf(800f, long).toInt(); val ms = (ml / 1.41421f).toInt()
                    val portrait = PageCorners.orientation(q, 0f) != com.mylo.vision.a4.model.PageOrientation.LANDSCAPE
                    PageQualityMetrics.measure(KotlinPerspectiveWarper.warpLuma(img, q, if (portrait) ms else ml, if (portrait) ml else ms), cfg)
                }
                println(
                    "${f.name} [$label]: ${if (r == null) "NO PAGE" else "page"} conf=${r?.confidence?.let { "%.2f".format(it) }} " +
                        "aspect=${r?.estimatedAspectRatio?.let { "%.3f".format(it) }} complete=${r?.isComplete} issues=${r?.quality?.issues} " +
                        "sharp=${r?.quality?.sharpnessScore?.let { "%.2f".format(it) }} blurLevel=${m?.blurLevel?.let { "%.3f".format(it) }} " +
                        "paper=${m?.paperLuma} ink=${m?.inkLuma} glare=${m?.glareFraction?.let { "%.3f".format(it) }} shadow=${m?.shadowFraction?.let { "%.3f".format(it) }} " +
                        "cand=${out.candidate?.let { "geo %.2f asp %.2f paper %.2f cont %.2f".format(it.geometryScore, it.aspectScore, it.paperScore, it.edgeContinuation) }} " +
                        "rejected=${out.bestRejected?.let { "conf %.2f aspect %.3f geo %.2f asp %.2f paper %.2f cont %.2f".format(it.confidence, it.aspectRatio, it.geometryScore, it.aspectScore, it.paperScore, it.edgeContinuation) }} " +
                        "autoCaptureGate=${when { r == null -> "no page"; r.confidence < 0.6f -> "CONFIDENCE<0.6 (engine)"; !r.isComplete -> "INCOMPLETE"; r.quality?.isAcceptable == false -> "QUALITY ${r.quality.issues}"; else -> "passes" }}",
                )
            }
        }
    }
}

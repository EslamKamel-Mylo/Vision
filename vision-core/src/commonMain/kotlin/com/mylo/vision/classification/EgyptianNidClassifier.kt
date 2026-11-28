package com.mylo.vision.classification

import com.mylo.vision.image.GrayImage
import com.mylo.vision.model.DocumentSide
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Rule-based (no ML) Egyptian NID side classifier working on coarse layout features that are
 * stable across card generations and holders:
 *
 * - **Back**: a wide 2D barcode occupies the lower ~40% of the card -> a band of very dense,
 *   high-contrast, roughly 50% dark micro-texture spanning almost the full width.
 * - **Front**: a portrait photo on the left (dark hair/clothes, high local variance) next to a
 *   light background with sparse text on the right, and **no** barcode band.
 *
 * Both orientations (0° and 180°) are scored; the best one gives side + orientation. Region
 * coordinates are fractions of the card, so the classifier is resolution independent. No pixel
 * coordinates from any reference image are hard-coded.
 */
public class EgyptianNidClassifier : DocumentClassifier {
    override val inputWidth: Int = 320
    override val inputHeight: Int = 202

    private data class Features(
        val bandTexture: Float,   // mean local std in the barcode band, normalized image
        val bandCoverage: Float,  // fraction of band blocks that are strongly textured
        val bandDark: Float,      // dark pixel fraction in band
        val topTexture: Float,    // mean local std in the upper area
        val emblems: Float,       // weaker of the two back emblem windows' mean local std (mask left, eagle right)
        val photoMean: Float,     // mean luminance of the portrait window (normalized image)
        val photoTexture: Float,
        val refMean: Float,       // 75th-percentile luminance of the text area right of the portrait (card background)
        val digitsCoverage: Float,// textured-block coverage of the ID-number row
        val photoEdge: Float,     // strength of the vertical portrait border relative to its surroundings
    )

    override fun classify(card: GrayImage): Classification {
        val norm = normalize(card)
        val f0 = features(norm, rotated = false)
        val f180 = features(norm, rotated = true) // region coordinates mirrored: no image rotation/copy

        // Outlines that cut through a card back (around the barcode only, or barcode plus a strip of
        // text) look like a back to the band features. A whole back has its barcode in one half only
        // and both emblems (pharaoh mask, eagle) above it.
        val barcodeBoth = barcodeInBothHalves(norm)
        val wholeBack = 1f - sigmoid(barcodeBoth, BARCODE_BOTH_HALVES_MAX, 0.02f)
        val back0 = backScore(f0) * wholeBack * sigmoid(f0.emblems, EMBLEM_TEXTURE_MIN, 0.8f)
        val back180 = backScore(f180) * wholeBack * sigmoid(f180.emblems, EMBLEM_TEXTURE_MIN, 0.8f)
        // A barcode band in *either* orientation rules out the front side.
        val barcodePresence = max(sigmoid(f0.bandCoverage, 0.65f, 0.08f), sigmoid(f180.bandCoverage, 0.65f, 0.08f))
        val layout = LayoutDescriptor.computeDetrended(norm)
        val flipped = LayoutDescriptor.rotate180(layout)
        val corr0 = FRONT_TEMPLATES.maxOf { LayoutDescriptor.robustCorrelation(layout, it) }
        val corr180 = FRONT_TEMPLATES.maxOf { LayoutDescriptor.robustCorrelation(flipped, it) }
        val front0 = frontScore(f0, corr0) * (1f - barcodePresence)
        val front180 = frontScore(f180, corr180) * (1f - barcodePresence)

        val bestBack = max(back0, back180)
        val bestFront = max(front0, front180)
        val side: DocumentSide
        val rotated: Boolean
        val conf: Float
        if (bestBack >= bestFront) {
            side = DocumentSide.BACK
            rotated = back180 > back0
            // Confidence: margin over the competing hypothesis.
            conf = (bestBack * (0.5f + 0.5f * (bestBack - bestFront).coerceAtLeast(0f) / max(bestBack, 1e-3f))).coerceIn(0f, 1f)
        } else {
            side = DocumentSide.FRONT
            rotated = front180 > front0
            conf = (bestFront * (0.5f + 0.5f * (bestFront - bestBack).coerceAtLeast(0f) / max(bestFront, 1e-3f))).coerceIn(0f, 1f)
        }
        val likelihood = max(bestBack, bestFront)
        val fs = if (rotated) f180 else f0
        val finalSide = if (likelihood < 0.25f) DocumentSide.UNKNOWN else side
        return Classification(
            side = finalSide,
            sideConfidence = if (finalSide == DocumentSide.UNKNOWN) 0f else conf,
            documentLikelihood = likelihood,
            rotated180 = rotated,
            features = mapOf(
                "layout0" to corr0, "layout180" to corr180, "back0" to back0, "back180" to back180, "front0" to front0, "front180" to front180,
                "bandTexture" to fs.bandTexture, "bandCoverage" to fs.bandCoverage, "bandDark" to fs.bandDark,
                "topTexture" to fs.topTexture, "emblems0" to f0.emblems, "emblems180" to f180.emblems, "photoMean" to fs.photoMean, "photoTexture" to fs.photoTexture,
                "refMean" to fs.refMean, "digitsCoverage" to fs.digitsCoverage, "barcodeBoth" to barcodeBoth,
            ),
        )
    }

    /**
     * Fraction of 6 px block rows that look like barcode (>= 75 % of blocks across 6-94 % of the width
     * strongly textured) in the half of the card that has *fewer* of them. A real card's barcode sits
     * in one half only; a crop made mostly of barcode has barcode rows in both halves.
     */
    private fun barcodeInBothHalves(img: GrayImage): Float {
        val rows = img.height / 6
        var upper = 0; var lower = 0; var upperN = 0; var lowerN = 0
        for (r in 0 until rows) {
            val y0 = r * 6f / img.height; val y1 = (r + 1) * 6f / img.height
            val isBarcode = region(img, 0.06f, y0, 0.94f, y1).coverage >= 0.75f
            if ((y0 + y1) / 2 < 0.5f) { upperN++; if (isBarcode) upper++ } else { lowerN++; if (isBarcode) lower++ }
        }
        return minOf(upper.toFloat() / maxOf(1, upperN), lower.toFloat() / maxOf(1, lowerN))
    }

    private fun backScore(f: Features): Float {
        val texture = sigmoid(f.bandTexture, 38f, 7f)
        val coverage = sigmoid(f.bandCoverage, 0.65f, 0.08f)
        val dark = bell(f.bandDark, 0.45f, 0.18f)
        // The barcode band must be busier than the upper part of the card.
        val contrast = sigmoid(f.bandTexture - f.topTexture, 8f, 5f)
        return (texture * coverage * (0.5f + 0.5f * dark) * (0.6f + 0.4f * contrast)).coerceIn(0f, 1f)
    }

    private fun frontScore(f: Features, layoutCorr: Float): Float {
        val noBarcode = 1f - sigmoid(f.bandCoverage, 0.65f, 0.08f)
        // The portrait is clearly darker than the card's light background.
        val photo = sigmoid(f.refMean - f.photoMean, 45f, 12f)
        val photoBusy = sigmoid(f.photoTexture, 18f, 5f)
        val digits = sigmoid(f.digitsCoverage, 0.15f, 0.06f)
        val rules = noBarcode * photo * (0.5f + 0.5f * photoBusy) * (0.55f + 0.45f * digits)
        // Layout correlation is the primary cue (LOO-validated); the hand-written rules refine it.
        val layout = sigmoid(layoutCorr, 0.55f, 0.06f)
        return (0.7f * layout + 0.3f * rules).coerceIn(0f, 1f) * (0.5f + 0.5f * layout)
    }

    private fun features(img: GrayImage, rotated: Boolean): Features {
        // For the 180° hypothesis the card's region (x0,y0)-(x1,y1) sits at (1-x1,1-y1)-(1-x0,1-y0).
        fun r(x0: Float, y0: Float, x1: Float, y1: Float) =
            if (rotated) region(img, 1f - x1, 1f - y1, 1f - x0, 1f - y0) else region(img, x0, y0, x1, y1)
        val band = r(0.06f, 0.62f, 0.94f, 0.93f)
        val top = r(0.06f, 0.08f, 0.94f, 0.45f)
        val photo = r(0.06f, 0.14f, 0.25f, 0.56f)
        val ref = r(0.36f, 0.14f, 0.96f, 0.70f)
        val digits = r(0.42f, 0.76f, 0.97f, 0.89f)
        return Features(
            bandTexture = band.texture, bandCoverage = band.coverage, bandDark = band.dark,
            topTexture = top.texture,
            emblems = minOf(r(0.04f, 0.10f, 0.20f, 0.50f).texture, r(0.80f, 0.08f, 0.96f, 0.50f).texture),
            photoMean = photo.mean, photoTexture = photo.texture,
            refMean = ref.p75, digitsCoverage = digits.coverage,
            photoEdge = 0f,
        )
    }

    private class RegionStats(val texture: Float, val coverage: Float, val dark: Float, val mean: Float, val p75: Float)

    private fun region(img: GrayImage, x0f: Float, y0f: Float, x1f: Float, y1f: Float, block: Int = 6): RegionStats {
        val x0 = (x0f * img.width).toInt(); val x1 = (x1f * img.width).toInt()
        val y0 = (y0f * img.height).toInt(); val y1 = (y1f * img.height).toInt()
        var stdSum = 0f; var blocks = 0; var busy = 0; var dark = 0; var total = 0; var sumAll = 0L
        val hist = IntArray(256)
        var by = y0
        while (by + block <= y1) {
            var bx = x0
            while (bx + block <= x1) {
                var s = 0; var s2 = 0
                for (y in by until by + block) for (x in bx until bx + block) {
                    val v = img[x, y]
                    s += v; s2 += v * v
                    if (v < 90) dark++
                    total++; sumAll += v; hist[v]++
                }
                val n = block * block
                val mean = s.toFloat() / n
                val std = sqrt(max(0f, s2.toFloat() / n - mean * mean))
                stdSum += std; blocks++
                if (std > 40f) busy++
                bx += block
            }
            by += block
        }
        if (blocks == 0) return RegionStats(0f, 0f, 0f, 0f, 0f)
        return RegionStats(
            stdSum / blocks, busy.toFloat() / blocks, dark.toFloat() / max(1, total),
            sumAll.toFloat() / max(1, total), percentile(hist, total, 0.75f).toFloat(),
        )
    }

    /** Percentile stretch (p2..p98 -> 0..255) so features are exposure independent. */
    private fun normalize(src: GrayImage): GrayImage {
        val hist = IntArray(256)
        val n = src.width * src.height
        for (i in 0 until n) hist[src.data[i].toInt() and 0xFF]++
        val lo = percentile(hist, n, 0.02f); val hi = percentile(hist, n, 0.98f)
        val range = max(1, hi - lo)
        val out = ByteArray(n)
        for (i in 0 until n) {
            val v = ((src.data[i].toInt() and 0xFF) - lo) * 255 / range
            out[i] = min(255, max(0, v)).toByte()
        }
        return GrayImage(src.width, src.height, out)
    }

    private fun percentile(hist: IntArray, n: Int, p: Float): Int {
        val target = (n * p).toInt(); var acc = 0
        for (v in 0 until 256) { acc += hist[v]; if (acc > target) return v }
        return 255
    }

    internal companion object {
        /**
         * Back-side whole-card checks, measured on 23 accepted real backs vs 8 outlines cutting through
         * a card back (7 synthetic cuts, 1 real white-on-white close-up):
         * barcode rows in the emptier half: real <= 0.06, cut-throughs >= 0.19;
         * weaker emblem window texture: real >= 10.4 (an overexposed back), the barcode+text crop 5.4.
         */
        const val BARCODE_BOTH_HALVES_MAX = 0.13f
        const val EMBLEM_TEXTURE_MIN = 7.5f

        /**
         * Mean [LayoutDescriptor]s of upright Egyptian NID fronts, one per card design generation
         * (generated by LayoutTemplateTool; see docs/CALIBRATION.md):
         *
         * - **Generation A** (light blue/orange pyramids, current): 24 real hand-held photos
         *   (dim rooms, white tables, glare on the date box, soft focus, washed-out/faded cards,
         *   light clothing). Leave-one-out [LayoutDescriptor.robustCorrelation] 0.59-0.92 (mean 0.79),
         *   one faded card at 0.34; orientation 24/24; backs <= 0.34, background quads <= 0.36.
         * - **Generation B** (pink sphinx background, larger portrait): a **single** reference scan.
         *   Not validated beyond its source image; collect more samples before relying on it.
         *   Stored as generated (not detrended) and detrended on load, which is exact for one scan.
         *
         * Add a template here to support another design; the engine does not change.
         */
        val FRONT_TEMPLATES: List<FloatArray> = listOf(
            floatArrayOf(
            0.870f, 0.860f, 0.391f, 1.238f, 1.216f, 1.295f, 1.109f, 0.159f, -0.443f, -0.664f, -0.407f, -0.624f, -0.781f, -0.009f, 0.800f, 0.634f,
            0.881f, -1.593f, -1.615f, -0.136f, 1.235f, 1.239f, 1.140f, 0.437f, -0.608f, -0.899f, -0.950f, -1.496f, -0.896f, 0.325f, 0.788f, 0.580f,
            0.323f, -1.310f, 0.447f, -0.737f, 1.115f, 1.269f, 1.281f, 1.333f, 1.184f, 1.201f, 0.865f, 1.010f, 1.016f, 0.947f, 0.417f, 0.471f,
            0.569f, -0.384f, 0.179f, 0.252f, 1.139f, 1.313f, 1.144f, -0.085f, -0.663f, 0.231f, -0.233f, -0.386f, 0.420f, 0.111f, -1.476f, -0.736f,
            -0.541f, -2.300f, -1.177f, -1.216f, 0.821f, 0.928f, 0.983f, -0.577f, -1.168f, -0.693f, -0.981f, -1.224f, -1.303f, -1.020f, -1.208f, -0.214f,
            -2.373f, -3.820f, -3.493f, -3.962f, -0.890f, 0.190f, 0.217f, -0.131f, -0.495f, -0.549f, -0.714f, -0.669f, -1.322f, -1.436f, -0.971f, 0.549f,
            1.217f, 0.378f, 0.121f, 0.321f, 0.761f, -0.040f, -0.013f, 0.134f, 0.190f, -0.176f, -1.027f, -1.074f, -1.106f, -0.496f, -0.650f, 0.478f,
            1.216f, 0.430f, 0.454f, 0.322f, -0.760f, 0.565f, 0.353f, 0.234f, 0.712f, 0.624f, 0.445f, 0.657f, 0.292f, -0.309f, 0.105f, 0.710f,
            1.058f, 0.369f, 0.231f, 0.291f, -0.652f, 0.905f, 1.171f, 0.016f, -0.168f, 0.231f, 0.100f, 0.111f, -0.170f, -0.746f, -0.375f, -0.034f,
            0.996f, -0.480f, -1.283f, -1.100f, -1.364f, 0.603f, 1.269f, 1.267f, 1.239f, 1.201f, 1.050f, 0.910f, 0.847f, 0.739f, 0.641f, 0.515f,
        ),
            LayoutDescriptor.detrend(floatArrayOf(
            1.765f, 0.629f, 1.294f, 1.794f, 1.535f, 1.422f, 1.141f, -0.390f, -1.101f, -1.406f, -1.307f, -1.459f, -1.762f, -1.129f, -0.278f, -0.484f,
            -0.548f, -1.221f, -2.114f, 0.404f, 1.063f, 1.088f, 0.811f, -0.133f, -1.248f, -1.681f, -1.755f, -2.355f, -1.701f, -0.973f, -0.371f, -0.665f,
            -0.419f, 0.681f, 0.294f, -0.278f, 0.741f, 0.822f, 0.656f, 0.420f, 0.064f, -0.176f, -0.182f, -0.196f, -0.291f, -0.220f, -0.440f, -0.602f,
            -0.534f, 0.328f, 0.373f, -0.028f, 0.635f, 0.575f, 0.346f, 0.025f, -0.564f, -0.553f, -0.033f, -0.425f, -0.322f, -0.648f, -1.553f, -1.065f,
            -0.320f, -1.892f, -2.064f, 0.540f, 0.506f, 0.364f, 0.142f, -0.168f, -1.192f, -1.371f, -1.169f, -1.124f, -1.349f, -1.963f, -1.796f, -0.745f,
            1.649f, -1.636f, -1.078f, 1.603f, 0.470f, 0.153f, 0.129f, 0.149f, 0.144f, 0.429f, 0.670f, -0.593f, -0.958f, -1.510f, -1.292f, -0.468f,
            2.024f, 1.474f, 1.616f, 1.932f, 1.483f, 0.645f, 0.625f, 0.607f, 0.443f, 0.010f, -0.025f, 0.547f, -0.363f, 0.233f, -0.471f, 0.297f,
            1.277f, 1.045f, 1.128f, 0.876f, 0.133f, 0.727f, 0.898f, 0.728f, 1.111f, 0.758f, 0.484f, 0.630f, 0.634f, 0.622f, 1.072f, 1.711f,
            0.440f, -0.357f, -0.433f, -0.624f, -3.796f, -0.201f, 0.806f, -0.345f, -0.613f, -0.047f, 0.880f, 0.795f, 0.753f, 0.096f, 0.545f, 1.401f,
            0.733f, 0.258f, -0.134f, -0.404f, -0.818f, -0.191f, 0.127f, -0.116f, 0.137f, 0.502f, 0.630f, 0.761f, 0.907f, 0.957f, 0.980f, 0.905f,
        )),
        )
    }

    private fun sigmoid(x: Float, center: Float, width: Float): Float = 1f / (1f + exp(-(x - center) / width))
    private fun bell(x: Float, center: Float, width: Float): Float = exp(-((x - center) * (x - center)) / (2 * width * width))
}

package com.mylo.vision.a4.classification

import com.mylo.vision.cv.KotlinPerspectiveWarper
import com.mylo.vision.cv.PerspectiveWarper
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.LumaSource
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import kotlin.math.sqrt
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.RgbImage
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One known document layout, upright. A type may have several templates (prototypes), e.g. with and
 * without a stamp.
 */
public class DocumentTemplate(public val typeId: String, public val fingerprint: Fingerprint)

/**
 * A trained set of document layouts plus its acceptance thresholds.
 *
 * @property minScore correlation the best template must reach (below it the page is UNKNOWN).
 * @property minMargin how far the best type must be ahead of the best *other* type to name it
 *   without context (and to call a page a *different* document than the one expected).
 * @property expectedMargin the smaller lead that suffices when the best type is the document the user
 *   was asked for (guided scanning): the expectation is evidence too. Never more than [minMargin].
 */
public class DocumentTypeModel(
    public val templates: List<DocumentTemplate>,
    public val minScore: Float,
    public val minMargin: Float,
    public val expectedMargin: Float = minMargin,
) {
    init {
        require(templates.isNotEmpty()) { "model has no templates" }
        require(minScore in 0f..1f && minMargin in 0f..1f && expectedMargin in 0f..minMargin)
    }

    public val typeIds: List<String> get() = templates.map { it.typeId }.distinct()

    /** Same templates, other thresholds. */
    public fun withThresholds(minScore: Float = this.minScore, minMargin: Float = this.minMargin, expectedMargin: Float = this.expectedMargin.coerceAtMost(minMargin)): DocumentTypeModel =
        DocumentTypeModel(templates, minScore, minMargin, expectedMargin)

    public companion object {
        /**
         * Decodes the compact form written by the trainer: `typeId:width:height:base64(int8 values)`,
         * templates separated by `;`.
         */
        @OptIn(ExperimentalEncodingApi::class)
        public fun decode(encoded: String, minScore: Float, minMargin: Float, expectedMargin: Float = minMargin): DocumentTypeModel {
            val templates = encoded.split(';').filter { it.isNotBlank() }.map { entry ->
                val (id, w, h, data) = entry.trim().split(':')
                val bytes = Base64.decode(data)
                val v = FloatArray(bytes.size) { bytes[it] / 127f }
                PageFingerprint.standardise(v)
                DocumentTemplate(id, Fingerprint(w.toInt(), h.toInt(), v))
            }
            return DocumentTypeModel(templates, minScore, minMargin, expectedMargin)
        }

        /** Inverse of [decode] (templates only). */
        @OptIn(ExperimentalEncodingApi::class)
        public fun encode(templates: List<DocumentTemplate>): String = templates.joinToString(";") { t ->
            val v = t.fingerprint.values
            val peak = v.maxOf { kotlin.math.abs(it) }.coerceAtLeast(1e-6f)
            val bytes = ByteArray(v.size) { (v[it] / peak * 127f).roundToInt().coerceIn(-127, 127).toByte() }
            "${t.typeId}:${t.fingerprint.width}:${t.fingerprint.height}:${Base64.encode(bytes)}"
        }
    }
}

/**
 * Result of classifying one page.
 *
 * @property typeId recognised type, or null when the page matches no known layout well enough.
 * @property rotationDegrees clockwise rotation that makes the page upright (0/90/180/270). Only
 *   meaningful when [typeId] is not null.
 * @property score correlation with the best template (−1..1).
 * @property margin score minus the best score of any other type.
 * @property bestGuess best-scoring type even when rejected (diagnostics).
 * @property likelyType [bestGuess] when it clears the model's score and its smaller [DocumentTypeModel.expectedMargin]:
 *   good enough to confirm the document that was asked for, not to name one without that context.
 */
public data class DocumentClassification(
    val typeId: String?,
    val rotationDegrees: Int,
    val score: Float,
    val margin: Float,
    val bestGuess: String,
    val runnerUp: String?,
    val likelyType: String? = typeId,
) {
    val isRecognized: Boolean get() = typeId != null

    /** The page is [expected]: named outright, or the likely type when that is what was asked for. */
    public fun confirms(expected: String): Boolean = typeId == expected || (typeId == null && likelyType == expected)
}

/**
 * Recognises which known document a rectified page is, and which way up it lies, by correlating its
 * [PageFingerprint] (in all four rotations) with the model's templates. Pure Kotlin, a few ms per page.
 */
public class DocumentClassifier(public val model: DocumentTypeModel) {

    /** [page] is a tight, perspective-corrected page (no padding). */
    public fun classify(page: RgbImage): DocumentClassification {
        val small = shrink(page, 640)
        val gray = PageFingerprint.printLayer(small)
        if (small !== page) small.wipe()
        return classify(gray).also { gray.data.fill(0) }
    }

    public fun classify(page: GrayImage): DocumentClassification = classify(PageFingerprint.compute(page))

    /**
     * Classifies the page outlined by [quadPx] (pixels, TL TR BR BL) directly on a live frame: the page
     * is rectified to ≈ 560 px on its long side (enough for the 40 x 28 grid) and fingerprinted.
     */
    public fun classify(source: LumaSource, quadPx: Quad, warper: PerspectiveWarper = KotlinPerspectiveWarper): DocumentClassification {
        val c = quadPx.corners
        fun d(a: Point, b: Point) = sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y))
        val w = (d(c[0], c[1]) + d(c[3], c[2])) / 2f
        val h = (d(c[0], c[3]) + d(c[1], c[2])) / 2f
        val long = LIVE_LONG_SIDE; val short = (LIVE_LONG_SIDE / 1.4142f).roundToInt()
        val page = if (w >= h) warper.warpLuma(source, quadPx, long, short) else warper.warpLuma(source, quadPx, short, long)
        return classify(page).also { page.data.fill(0) }
    }

    public fun classify(fp: Fingerprint): DocumentClassification {
        // Best score per type over all its templates and the four rotations.
        val best = HashMap<String, Pair<Float, Int>>()
        for (rot in ROTATIONS) {
            val r = fp.rotated(rot)
            for (t in model.templates) {
                val s = r.correlation(t.fingerprint)
                val cur = best[t.typeId]
                if (cur == null || s > cur.first) best[t.typeId] = s to rot
            }
        }
        val ranked = best.entries.sortedByDescending { it.value.first }
        val top = ranked.first()
        val second = ranked.getOrNull(1)
        val score = top.value.first
        val margin = score - (second?.value?.first ?: 0f)
        val accepted = score >= model.minScore && margin >= model.minMargin
        val likely = score >= model.minScore && margin >= model.expectedMargin
        return DocumentClassification(
            typeId = if (accepted) top.key else null,
            rotationDegrees = top.value.second,
            score = score, margin = margin, bestGuess = top.key, runnerUp = second?.key,
            likelyType = if (likely) top.key else null,
        )
    }

    private fun shrink(img: RgbImage, longSide: Int): RgbImage {
        val l = max(img.width, img.height)
        if (l <= longSide) return img
        val s = longSide.toFloat() / l
        return ImageOps.resize(img, max(1, (img.width * s).roundToInt()), max(1, (img.height * s).roundToInt()))
    }

    private companion object {
        val ROTATIONS = intArrayOf(0, 90, 180, 270)
        const val LIVE_LONG_SIDE = 560
    }
}

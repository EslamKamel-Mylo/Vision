package com.mylo.vision.a4.detection

import com.mylo.vision.a4.quality.PageQualityConfig
import com.mylo.vision.api.DetectionConfig
import com.mylo.vision.cv.EdgeParams

/**
 * A4 page detection parameters.
 *
 * Defaults were chosen from geometry (see docs/A4_SCANNER_PLAN.md) and checked on synthetic scenes
 * only. Re-calibrate on real photos with `-Pa4.dataset.dir` before relying on them.
 */
public data class A4DetectionConfig(
    /** Minimum combined confidence for a page to be reported. */
    val minimumConfidence: Float = 0.45f,
    /** Longest side of the downscaled analysis image. Cost grows with its square. */
    val analysisMaxSide: Int = 640,
    /**
     * Accepted relative deviation of the perspective-corrected aspect ratio from √2.
     * 0.10 accepts 1.273..1.556: rejects ID-1 cards (1.586) and receipts; accepts US Letter (1.294).
     * Real hand-held photos of a √2 page measured up to 1.513 under strong tilt (perspective estimation
     * error), so ±7 % rejected real pages. Use 0.07 to also reject Letter when tilt is limited.
     */
    val aspectRatioTolerance: Float = 0.10f,
    /** Page area relative to the frame. A page smaller than this is too far away to be readable. */
    val minAreaRatio: Float = 0.08f,
    val maxAreaRatio: Float = 0.99f,
    /** Interior angles must be within [minCornerAngle, 180 - minCornerAngle] degrees. */
    val minCornerAngle: Float = 55f,
    /** Max angle (deg) between opposite edges; larger allows stronger perspective. */
    val maxOppositeEdgeAngle: Float = 30f,
    /** Minimum fraction of each side backed by image edges. */
    val minEdgeSupport: Float = 0.35f,
    /**
     * Corners must be at least this far (fraction of frame size) inside the border to be complete.
     * 0 = anywhere inside the photo: field photos of whole sheets had a corner 0.1–0.3 % from the edge and
     * never auto-captured with the former 1 %; a sheet really cut off has its corner outside the frame.
     */
    val completenessMargin: Float = 0f,
    /** Sub-pixel corner refinement on the full-resolution source. */
    val refineCorners: Boolean = true,
    /** Run a second, low-contrast edge pass when the first finds no page (white paper on light desks). */
    val lowContrastFallback: Boolean = true,
    /** Canny settings for the normal and the low-contrast pass. */
    val edgeParams: EdgeParams = EdgeParams(),
    val lowContrastEdgeParams: EdgeParams = EdgeParams(minHighThreshold = 20, highPercentile = 0.5f),
    /**
     * Rebuild the whole sheet from one panel of a two-panel form when the sheet's own outline cannot be
     * seen (white paper on a white desk). Only runs when nothing else passed [minimumConfidence].
     */
    val completeHalfPages: Boolean = true,
    /**
     * Penalty for sides whose image edge keeps going past the quad's corners. A real page's sides
     * end at its corners; a quad built from the page's sides plus two text lines (or half a page,
     * which is A5 and also √2) does not. 0 disables, 1 can zero the confidence.
     */
    val edgeContinuationPenalty: Float = 0.7f,
    /** Candidates evaluated after the geometric stage. */
    val maxCandidates: Int = 6,
    /** Measure [com.mylo.vision.a4.model.PageQuality] for the reported page (one extra rectification). */
    val evaluateQuality: Boolean = true,
    val quality: PageQualityConfig = PageQualityConfig(completenessMargin = completenessMargin),
) {
    init {
        require(minimumConfidence in 0f..1f) { "minimumConfidence must be in [0, 1]" }
        require(analysisMaxSide >= 160) { "analysisMaxSide too small" }
        require(aspectRatioTolerance in 0.01f..0.5f) { "aspectRatioTolerance out of range" }
        require(minAreaRatio in 0f..1f && maxAreaRatio in minAreaRatio..1f) { "invalid area ratios" }
        require(maxCandidates >= 1)
    }

    internal fun toQuadConfig(): DetectionConfig = DetectionConfig(
        analysisMaxSide = analysisMaxSide,
        // The analysis-resolution estimate is noisier than the refined one: pre-filter loosely,
        // the final check on refined full-resolution corners uses [aspectRatioTolerance].
        aspectRatioTolerance = (aspectRatioTolerance * 1.4f).coerceAtMost(0.5f),
        minAreaRatio = minAreaRatio,
        maxAreaRatio = maxAreaRatio,
        minCornerAngle = minCornerAngle,
        maxOppositeEdgeAngle = maxOppositeEdgeAngle,
        minEdgeSupport = minEdgeSupport,
        completenessMargin = completenessMargin,
        refineCorners = refineCorners,
    )
}

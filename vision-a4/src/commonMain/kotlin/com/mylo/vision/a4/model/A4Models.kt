package com.mylo.vision.a4.model

import com.mylo.vision.model.Point
import com.mylo.vision.model.Rect

/** Physical A4 constants (ISO 216). */
public object A4 {
    public const val WIDTH_MM: Float = 210f
    public const val HEIGHT_MM: Float = 297f

    /** Long side / short side = 1.4142 (√2). Always >= 1, independent of orientation. */
    public const val ASPECT_RATIO: Float = HEIGHT_MM / WIDTH_MM
}

/**
 * Orientation of the page **as it appears in the upright camera image**: [PORTRAIT] when the
 * page's long edges run closer to vertical than its short edges. It says nothing about text
 * direction: an upside-down portrait page is still [PORTRAIT].
 */
public enum class PageOrientation { PORTRAIT, LANDSCAPE, UNKNOWN }

/** Why a page is not acceptable. One issue per failed validator. */
public enum class PageQualityIssue { BLURRY, TOO_DARK, TOO_BRIGHT, LOW_CONTRAST, GLARE, SHADOW, INCOMPLETE, LOW_RESOLUTION }

/**
 * Per-dimension page quality, measured on the perspective-corrected page.
 *
 * Every score is in `[0, 1]`, **1 is best**, and is produced by an independent validator
 * (`com.mylo.vision.a4.quality.PageQualityMetrics`). A score below its configured minimum
 * (`PageQualityConfig`) adds the matching [PageQualityIssue]:
 *
 * - [sharpnessScore]: focus / motion blur (re-blur metric). 1 at or below the sharp level, 0 at or above the blurry level.
 * - [brightnessScore]: paper (background) luminance inside the comfortable range; falls off when under/over-exposed.
 * - [contrastScore]: ink-to-paper luminance difference; low for washed-out or very faint print.
 * - [glareScore]: 1 − (fraction of the page covered by saturated hotspots brighter than the paper) / max fraction.
 * - [shadowScore]: 1 − (fraction of the page whose paper level is well below the rest) / max fraction.
 * - [completenessScore]: 1 when all corners are inside the frame margin; 0 when ≥ 10 % of the frame outside.
 * - [resolutionScore]: page long side in source pixels / required long side, capped at 1.
 * - [overallScore]: weighted geometric mean of the above (one very bad score pulls it down).
 * - [isAcceptable]: no [issues].
 */
public data class PageQuality(
    val sharpnessScore: Float,
    val brightnessScore: Float,
    val contrastScore: Float,
    val glareScore: Float,
    val shadowScore: Float,
    val completenessScore: Float,
    val resolutionScore: Float,
    val overallScore: Float,
    val isAcceptable: Boolean,
    val issues: Set<PageQualityIssue>,
)

/**
 * One detected A4 page.
 *
 * Coordinate system: [corners] and [boundingBox] are **normalized to the upright image** (after the
 * camera rotation / EXIF orientation): origin top-left, `x` right, `y` down, `(1, 1)` bottom-right.
 * Multiply by [frameWidth]/[frameHeight] for pixels. Corners are clockwise, starting with the corner
 * nearest the image's top-left (`TL, TR, BR, BL` in image space), not reordered by text direction.
 *
 * @property confidence combined likelihood that this quad is an A4 page, `[0, 1]`.
 * @property isComplete all four corners lie inside the frame (with the configured margin).
 * @property estimatedAspectRatio perspective-corrected long/short side ratio (A4 = 1.414).
 */
public data class A4DetectionResult(
    val corners: List<Point>,
    val boundingBox: Rect,
    val orientation: PageOrientation,
    val confidence: Float,
    val isComplete: Boolean,
    val quality: PageQuality?,
    val estimatedAspectRatio: Float,
    val frameWidth: Int,
    val frameHeight: Int,
)

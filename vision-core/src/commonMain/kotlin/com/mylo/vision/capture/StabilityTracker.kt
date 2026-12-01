package com.mylo.vision.capture

import com.mylo.vision.geometry.GeometryUtils
import com.mylo.vision.model.Quad
import kotlin.math.sqrt

/**
 * Tracks the document outline across consecutive frames. A document is *stable* once the corners
 * moved less than `threshold` (fraction of the frame diagonal, measured in normalized coordinates
 * with aspect correction) for `requiredFrames` consecutive frames.
 *
 * Label-independent distance is used so a 180° relabel between frames does not reset stability.
 */
public class StabilityTracker(private val requiredFrames: Int, private val threshold: Float) {
    private var last: Quad? = null
    private var stableCount = 0

    /** Last measured inter-frame movement (diagonal fraction), for diagnostics/UI. */
    public var lastMovement: Float = Float.NaN
        private set

    public val progress: Float get() = (stableCount.toFloat() / requiredFrames).coerceIn(0f, 1f)
    public val isStable: Boolean get() = stableCount >= requiredFrames

    /**
     * @param quad normalized corners.
     * @param aspect upright frame width / height (to measure distances isotropically).
     * @param elapsedMs time since the previous frame. The movement allowance is per 33 ms (30 fps):
     *   frames further apart (slow devices, paced analysis) may move proportionally more, up to 3×,
     *   so a steady hand counts as steady at any frame rate.
     */
    public fun update(quad: Quad, aspect: Float, elapsedMs: Long = REFERENCE_FRAME_MS): Boolean {
        val scaled = quad.scale(aspect, 1f)
        val diag = sqrt(aspect * aspect + 1f)
        val prev = last
        if (prev != null) {
            lastMovement = GeometryUtils.quadDistance(prev, scaled) / diag
            val allowance = threshold * (elapsedMs.toFloat() / REFERENCE_FRAME_MS).coerceIn(1f, 3f)
            if (lastMovement <= allowance) stableCount++ else stableCount = 0
        } else {
            stableCount = 0
        }
        last = scaled
        return isStable
    }

    public fun reset() {
        last = null
        stableCount = 0
        lastMovement = Float.NaN
    }

    private companion object {
        const val REFERENCE_FRAME_MS = 33L
    }
}

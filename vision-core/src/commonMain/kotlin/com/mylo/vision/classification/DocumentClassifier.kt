package com.mylo.vision.classification

import com.mylo.vision.image.GrayImage
import com.mylo.vision.model.DocumentSide

/**
 * Classifies a **rectified** (perspective-corrected, landscape) document crop.
 * Independent from geometric detection: it never sees the camera frame.
 */
public interface DocumentClassifier {
    /** Preferred input size; callers rectify to this size to keep features scale-independent. */
    public val inputWidth: Int
    public val inputHeight: Int

    public fun classify(card: GrayImage): Classification
}

/**
 * @property side detected side.
 * @property sideConfidence confidence of [side] in [0, 1].
 * @property documentLikelihood how much the crop looks like this document at all (either side), [0, 1].
 * @property rotated180 the crop is upside down; the caller should relabel the corners.
 * @property features raw feature values for diagnostics/calibration (no image content).
 */
public data class Classification(
    val side: DocumentSide,
    val sideConfidence: Float,
    val documentLikelihood: Float,
    val rotated180: Boolean,
    val features: Map<String, Float> = emptyMap(),
)

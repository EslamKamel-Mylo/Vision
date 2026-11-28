package com.mylo.vision.profile

import com.mylo.vision.classification.DocumentClassifier
import com.mylo.vision.classification.EgyptianNidClassifier
import com.mylo.vision.model.DocumentType

/**
 * Describes a document family. The detection engine is generic; everything specific to a
 * document (physical shape, side classifier) lives here so new documents can be added without
 * touching the engine.
 */
public interface DocumentProfile {
    public val documentType: DocumentType

    /** Physical width/height ratio (landscape, >= 1). */
    public val aspectRatio: Float

    /** Physical width in millimetres, used to derive output resolution. */
    public val widthMm: Float

    public fun createClassifier(): DocumentClassifier
}

/** Egyptian National ID: ISO/IEC 7810 ID-1 card (85.60 x 53.98 mm). */
public object EgyptianNidProfile : DocumentProfile {
    override val documentType: DocumentType = DocumentType.EGYPTIAN_NATIONAL_ID
    override val aspectRatio: Float = 85.60f / 53.98f
    override val widthMm: Float = 85.60f
    override fun createClassifier(): DocumentClassifier = EgyptianNidClassifier()
}

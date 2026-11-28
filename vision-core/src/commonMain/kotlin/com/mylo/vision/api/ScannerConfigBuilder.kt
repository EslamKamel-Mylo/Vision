package com.mylo.vision.api

import com.mylo.vision.image.ImageCodec
import com.mylo.vision.model.OutputFormat
import com.mylo.vision.profile.DocumentProfile
import com.mylo.vision.profile.EgyptianNidProfile
import com.mylo.vision.cv.KotlinVisionBackend
import com.mylo.vision.cv.VisionBackend

@DslMarker
public annotation class ScannerDsl

/** Kotlin DSL for [ScannerConfig]. Every block starts from the defaults. */
@ScannerDsl
public class ScannerConfigBuilder {
    public var documentProfile: DocumentProfile = EgyptianNidProfile
    public var visionBackend: VisionBackend = KotlinVisionBackend
    public var imageCodec: ImageCodec? = null
    private var detection = DetectionConfig()
    private var quality = QualityConfig()
    private var autoCapture = AutoCaptureConfig()
    private var processing = ImageProcessingConfig()
    private var output = OutputConfig()

    public fun detection(block: DetectionBuilder.() -> Unit) { detection = DetectionBuilder(detection).apply(block).build() }
    public fun quality(block: QualityBuilder.() -> Unit) { quality = QualityBuilder(quality).apply(block).build() }
    public fun autoCapture(block: AutoCaptureBuilder.() -> Unit) { autoCapture = AutoCaptureBuilder(autoCapture).apply(block).build() }
    public fun imageProcessing(block: ImageProcessingBuilder.() -> Unit) { processing = ImageProcessingBuilder(processing).apply(block).build() }
    public fun output(block: OutputBuilder.() -> Unit) { output = OutputBuilder(output).apply(block).build() }

    public fun build(): ScannerConfig = ScannerConfig(documentProfile, detection, quality, autoCapture, processing, output)
}

@ScannerDsl
public class DetectionBuilder internal constructor(c: DetectionConfig) {
    public var minimumConfidence: Float = c.minimumConfidence
    public var minimumClassificationConfidence: Float = c.minimumClassificationConfidence
    public var detectFront: Boolean = c.detectFront
    public var detectBack: Boolean = c.detectBack
    public var analysisMaxSide: Int = c.analysisMaxSide
    public var aspectRatioTolerance: Float = c.aspectRatioTolerance
    public var minAreaRatio: Float = c.minAreaRatio
    public var refineCorners: Boolean = c.refineCorners
    public var liveMaxCandidates: Int = c.liveMaxCandidates
    public var liveQualityInterval: Int = c.liveQualityInterval
    private val base = c
    internal fun build() = base.copy(
        minimumConfidence = minimumConfidence, minimumClassificationConfidence = minimumClassificationConfidence,
        detectFront = detectFront, detectBack = detectBack, analysisMaxSide = analysisMaxSide,
        aspectRatioTolerance = aspectRatioTolerance, minAreaRatio = minAreaRatio, refineCorners = refineCorners,
        liveMaxCandidates = liveMaxCandidates, liveQualityInterval = liveQualityInterval,
    )
}

@ScannerDsl
public class QualityBuilder internal constructor(c: QualityConfig) {
    public var detectBlur: Boolean = c.detectBlur
    public var detectGlare: Boolean = c.detectGlare
    public var requireCompleteDocument: Boolean = c.requireCompleteDocument
    public var minimumSharpness: Float = c.minimumSharpness
    public var minimumBrightness: Float = c.minimumBrightness
    public var minimumGlare: Float = c.minimumGlare
    public var minDocumentWidthPx: Int = c.minDocumentWidthPx
    private val base = c
    internal fun build() = base.copy(
        detectBlur = detectBlur, detectGlare = detectGlare, requireCompleteDocument = requireCompleteDocument,
        minimumSharpness = minimumSharpness, minimumBrightness = minimumBrightness, minimumGlare = minimumGlare,
        minDocumentWidthPx = minDocumentWidthPx,
    )
}

@ScannerDsl
public class AutoCaptureBuilder internal constructor(c: AutoCaptureConfig) {
    public var enabled: Boolean = c.enabled
    public var requireStableFrames: Int = c.requireStableFrames
    public var stabilityThreshold: Float = c.stabilityThreshold
    public var cooldownMs: Long = c.cooldownMs
    public var fallbackToAnalysisFrame: Boolean = c.fallbackToAnalysisFrame
    private val base = c
    internal fun build() = base.copy(
        enabled = enabled, requireStableFrames = requireStableFrames, stabilityThreshold = stabilityThreshold,
        cooldownMs = cooldownMs, fallbackToAnalysisFrame = fallbackToAnalysisFrame,
    )
}

@ScannerDsl
public class ImageProcessingBuilder internal constructor(c: ImageProcessingConfig) {
    public var autoCrop: Boolean = c.autoCrop
    public var perspectiveCorrection: Boolean = c.perspectiveCorrection
    public var normalizeOrientation: Boolean = c.normalizeOrientation
    /** Shortcut to switch all enhancement steps on/off. */
    public var enhancement: Boolean = c.enhancement.enabled
    public var enhancementConfig: EnhancementConfig = c.enhancement
    public var maxProcessingSide: Int = c.maxProcessingSide
    private val base = c
    internal fun build() = base.copy(
        autoCrop = autoCrop, perspectiveCorrection = perspectiveCorrection, normalizeOrientation = normalizeOrientation,
        enhancement = enhancementConfig.copy(enabled = enhancement), maxProcessingSide = maxProcessingSide,
    )
}

@ScannerDsl
public class OutputBuilder internal constructor(c: OutputConfig) {
    public var format: OutputFormat = c.format
    public var jpegQuality: Int = c.jpegQuality
    public var maxOutputWidth: Int = c.maxOutputWidth
    public var keepOriginal: Boolean = c.keepOriginal
    /** Margin around the card, fraction of card width per side (0 = tight crop). */
    public var padding: Float = c.padding
    /** ARGB fill where the padding falls outside the photo. */
    public var paddingColor: Int = c.paddingColor
    internal fun build() = OutputConfig(format, jpegQuality.coerceIn(1, 100), maxOutputWidth, keepOriginal, padding.coerceIn(0f, 0.5f), paddingColor)
}

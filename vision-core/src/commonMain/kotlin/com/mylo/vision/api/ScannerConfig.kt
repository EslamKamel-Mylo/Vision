package com.mylo.vision.api

import com.mylo.vision.model.OutputFormat
import com.mylo.vision.profile.DocumentProfile
import com.mylo.vision.profile.EgyptianNidProfile

/**
 * Scanner configuration. Defaults were calibrated on real hand-held phone photos of Egyptian IDs
 * (see docs/CALIBRATION.md); treat them as a starting point and re-calibrate on your own data.
 */
public data class ScannerConfig(
    val documentProfile: DocumentProfile = EgyptianNidProfile,
    val detection: DetectionConfig = DetectionConfig(),
    val quality: QualityConfig = QualityConfig(),
    val autoCapture: AutoCaptureConfig = AutoCaptureConfig(),
    val imageProcessing: ImageProcessingConfig = ImageProcessingConfig(),
    val output: OutputConfig = OutputConfig(),
)

public data class DetectionConfig(
    /** Overall confidence required to report a document. */
    val minimumConfidence: Float = 0.55f,
    /** Required classification confidence before auto-capture. */
    val minimumClassificationConfidence: Float = 0.5f,
    val detectFront: Boolean = true,
    val detectBack: Boolean = true,
    /** Longest side of the downscaled analysis image. Detection cost grows with its square. */
    val analysisMaxSide: Int = 640,
    /** Accepted deviation of the estimated true aspect ratio from the profile's, relative (0.15 = ±15%). */
    val aspectRatioTolerance: Float = 0.15f,
    /** Card area relative to the frame. */
    val minAreaRatio: Float = 0.04f,
    val maxAreaRatio: Float = 0.98f,
    /** Interior corner angles must be within [minCornerAngle, 180 - minCornerAngle]. */
    val minCornerAngle: Float = 55f,
    /** Max angle (deg) between opposite edges; larger means stronger perspective. */
    val maxOppositeEdgeAngle: Float = 30f,
    /** Minimum fraction of each edge that must be supported by image edges. */
    val minEdgeSupport: Float = 0.35f,
    /** Corners must be at least this far (fraction of frame size) from the border to be "complete". */
    val completenessMargin: Float = 0.01f,
    /** Run sub-pixel edge refinement on the full-resolution source. */
    val refineCorners: Boolean = true,
    /**
     * Outline candidates classified per *live* frame (stills always try 10). Each costs a perspective
     * warp + classification; lower values make every frame cheaper on slow devices.
     */
    val liveMaxCandidates: Int = 5,
    /**
     * Live frames: the image-quality check runs on every n-th frame (and on every frame once the card
     * is nearly stable); the frames in between reuse the last result. 1 = every frame.
     */
    val liveQualityInterval: Int = 3,
)

public data class QualityConfig(
    val detectBlur: Boolean = true,
    val detectGlare: Boolean = true,
    val requireCompleteDocument: Boolean = true,
    /** Score thresholds, each in [0, 1]. */
    val minimumSharpness: Float = 0.45f,
    val minimumBrightness: Float = 0.5f,
    val minimumGlare: Float = 0.5f,
    val minimumUniformity: Float = 0.3f,
    val minimumResolution: Float = 1.0f,
    /**
     * Re-blur blur-level calibration (see QualityMetrics.reblurBlur, measured on a 512 px wide
     * rectified card): sharpness is 1 at or below [sharpBlurLevel] and 0 at or above [blurryBlurLevel].
     * Calibrated on real phone photos: sharp captures 0.18-0.33, visibly soft ones >= 0.45.
     */
    val sharpBlurLevel: Float = 0.30f,
    val blurryBlurLevel: Float = 0.50f,
    /** Comfortable mean luminance range. */
    val minLuma: Float = 70f,
    val maxLuma: Float = 215f,
    val minContrast: Float = 60f,
    /** Max fraction of the card covered by saturated glare before glareScore reaches 0. */
    val maxGlareFraction: Float = 0.04f,
    /** Minimum width (px) of the card in the source used for capture. Below that resolutionScore < 1. */
    val minDocumentWidthPx: Int = 480,
    /** Minimum width (px) of the card in a *live analysis* frame (lower than capture). */
    val minLiveDocumentWidthPx: Int = 260,
    /**
     * Small analysis streams (e.g. CameraX's default 640×480): the live requirement becomes
     * `min(minLiveDocumentWidthPx, fraction × frame short side)`, so a card filling ~half of the frame
     * width still counts. Has no effect on 1280×960 streams (the calibrated setup). The capture keeps
     * [minDocumentWidthPx].
     */
    val minLiveDocumentWidthFraction: Float = 0.45f,
    /**
     * Flag cards photographed from a screen (laptop, phone, tablet) by the regular moiré / pixel-grid
     * pattern screens leave in camera images ([QualityIssue.SCREEN]). Heuristic: calibrate
     * [screenPatternThreshold] on your own captures (`DocumentQuality.screenScore`).
     */
    val detectScreen: Boolean = true,
    /** Share of card rows/columns (0–1) carrying the same sharp periodic peak from which the card counts as shown on a screen. */
    val screenPatternThreshold: Float = 0.5f,
    /** Cards narrower than this (source px) are too small to resolve a screen pattern: not checked. */
    val minScreenCheckWidthPx: Int = 300,
    /**
     * Live frames without a card: a mean frame luminance below this shows "too dark" instead of
     * "point the camera at your ID". 0 disables.
     */
    val darkFrameLuma: Float = 40f,
    /**
     * Live frames: global frame-to-frame change (mean |Δluma| on a coarse thumbnail, per 33 ms,
     * exposure changes removed) above which the camera counts as shaking. 0 disables.
     */
    val shakeThreshold: Float = 9f,
)

public data class AutoCaptureConfig(
    val enabled: Boolean = true,
    /** Consecutive good + stable frames required before capture. */
    val requireStableFrames: Int = 6,
    /** Max corner movement between consecutive frames, as a fraction of the frame diagonal. */
    val stabilityThreshold: Float = 0.012f,
    /** Frames without detection tolerated before falling back to SEARCHING. */
    val lostFrameTolerance: Int = 3,
    /** Minimum time between two automatic captures (ms). */
    val cooldownMs: Long = 1500,
    /** When the high-resolution capture fails or is unavailable, process the last analysis frame. */
    val fallbackToAnalysisFrame: Boolean = true,
)

public data class ImageProcessingConfig(
    val autoCrop: Boolean = true,
    val perspectiveCorrection: Boolean = true,
    val normalizeOrientation: Boolean = true,
    val enhancement: EnhancementConfig = EnhancementConfig(),
    /** Longest side the decoded capture is bounded to before processing (memory bound). */
    val maxProcessingSide: Int = 2560,
)

/** Each step is optional and conservative by default (no aggressive sharpening/denoising). */
public data class EnhancementConfig(
    val enabled: Boolean = true,
    val whiteBalance: Boolean = true,
    val contrast: Boolean = true,
    val brightness: Boolean = false,
    val denoise: Boolean = false,
    val sharpen: Boolean = true,
    val sharpenAmount: Float = 0.35f,
    val contrastClipPercent: Float = 0.5f,
)

public data class OutputConfig(
    val format: OutputFormat = OutputFormat.JPEG,
    /** JPEG quality 1..100. */
    val jpegQuality: Int = 92,
    /** Output card width in px; height follows the profile aspect ratio. Capped by source resolution. */
    val maxOutputWidth: Int = 1280,
    val keepOriginal: Boolean = false,
    /**
     * Margin added around the card in the output image, as a fraction of the card width on every
     * side (0.04 = 4%). The margin shows the real surroundings from the photo (perspective-corrected
     * like the card); parts outside the photo are filled with [paddingColor]. 0 = tight crop.
     */
    val padding: Float = 0.04f,
    /** ARGB fill for padding that falls outside the captured photo. Default opaque white. */
    val paddingColor: Int = -1,
    /**
     * Upper bound of the encoded JPEG (an upload budget). When the first encode at [jpegQuality] is
     * larger, the in-memory image is re-encoded at the highest of 92/85/78/70/60 that fits, then
     * downscaled 15 % at a time (no decode round trip). Null = no limit.
     */
    val maxBytes: Int? = null,
)

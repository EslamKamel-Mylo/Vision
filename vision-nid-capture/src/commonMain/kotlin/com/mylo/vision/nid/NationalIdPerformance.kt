package com.mylo.vision.nid

import androidx.compose.runtime.Composable
import com.mylo.vision.api.ScannerConfig

/**
 * How much work the live card check does per second. Pass to [rememberNationalIdCaptureController].
 */
public enum class NationalIdPerformanceMode {
    /**
     * [LIGHTWEIGHT] on low-end / old devices and in battery saver mode; otherwise [STANDARD] that
     * switches to the lightweight live check by itself when frames turn out slow on this phone
     * (average analysis ≥ 70 ms, e.g. budget phones with plenty of RAM but a slow CPU).
     */
    AUTO,

    /** Full-rate analysis (a 1280×960 analysis stream, up to the camera frame rate). */
    STANDARD,

    /**
     * For old and low-end devices: a 640×480 analysis stream and a lighter preview (Android), analysis
     * paced to ≤ 15 fps leaving a third of the CPU to the preview / UI, fewer outline candidates per
     * frame, the quality check on fewer frames, 3 steady frames to auto-capture, and reduced overlay
     * effects. Detection and the captured still (full resolution) are unchanged.
     */
    LIGHTWEIGHT,
}

/** True on devices that should use [NationalIdPerformanceMode.LIGHTWEIGHT] in [NationalIdPerformanceMode.AUTO]. */
@Composable
internal expect fun rememberIsLowEndDevice(): Boolean

/** Live-analysis tuning derived from the resolved performance mode. */
internal class LivePacing(
    /** Minimum time between the starts of two analysed frames. */
    val minIntervalNs: Long,
    /** Idle time after a frame, relative to its analysis time (1.0 = CPU busy at most 50%). */
    val restRatio: Float,
) {
    companion object {
        // ~30 fps cap; 20% breathing room so the preview/UI threads always get CPU.
        val STANDARD = LivePacing(minIntervalNs = 33_000_000L, restRatio = 0.25f)
        // ~15 fps cap; analysis uses at most ≈ 2/3 of a core, the rest stays with the preview / UI.
        val LIGHTWEIGHT = LivePacing(minIntervalNs = 66_000_000L, restRatio = 0.5f)
    }
}

/** The live scanner config for lightweight mode: cheaper frames, tuned for the lower frame rate. */
internal fun ScannerConfig.lightweightLive(): ScannerConfig = copy(
    detection = detection.copy(
        liveMaxCandidates = minOf(detection.liveMaxCandidates, 3),
        liveQualityInterval = maxOf(detection.liveQualityInterval, 4),
    ),
    autoCapture = autoCapture.copy(
        // Slow frames are far apart: 3 steady ones already span ≈ 0.3–0.6 s. (The per-frame movement
        // allowance scales with the time between frames, see StabilityTracker.)
        requireStableFrames = minOf(autoCapture.requireStableFrames, 3),
    ),
)

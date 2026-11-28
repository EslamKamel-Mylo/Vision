package com.mylo.vision.nid

import androidx.compose.runtime.Composable
import com.mylo.vision.api.ScannerConfig

/**
 * How much work the live card check does per second. Pass to [rememberNationalIdCaptureController].
 */
public enum class NationalIdPerformanceMode {
    /** [LIGHTWEIGHT] on low-end / old devices and in battery saver mode, [STANDARD] otherwise. */
    AUTO,

    /** Full-rate analysis (a 1280×960 analysis stream, up to the camera frame rate). */
    STANDARD,

    /**
     * For old and low-end devices: a 640×480 analysis stream and a lighter preview, analysis paced to
     * ≈ 10 fps with the CPU left idle at least half of the time, fewer outline candidates per frame, a
     * slightly more tolerant stability check (fewer frames needed), and reduced overlay effects. Detection
     * and the captured still (full resolution) are unchanged; only the live check gets cheaper.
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
        // ~10 fps cap; analysis never uses more than half of a core.
        val LIGHTWEIGHT = LivePacing(minIntervalNs = 95_000_000L, restRatio = 1.0f)
    }
}

/** The live scanner config for lightweight mode: cheaper frames, tuned for the lower frame rate. */
internal fun ScannerConfig.lightweightLive(): ScannerConfig = copy(
    detection = detection.copy(
        liveMaxCandidates = minOf(detection.liveMaxCandidates, 3),
        liveQualityInterval = maxOf(detection.liveQualityInterval, 4),
    ),
    autoCapture = autoCapture.copy(
        // At ≈ 10 fps, 4 frames still means ≈ 0.4 s of steadiness; the hand moves further between
        // two frames that are further apart, so the per-frame movement allowance grows a little.
        requireStableFrames = minOf(autoCapture.requireStableFrames, 4),
        stabilityThreshold = maxOf(autoCapture.stabilityThreshold, 0.016f),
    ),
)

package com.mylo.vision.cv

/**
 * Pluggable implementation of the heavy pixel operations. The portable Kotlin backend is the
 * reference and is used on iOS and in tests; `vision-opencv` provides an OpenCV backend on Android.
 * Geometry, candidate scoring, classification and quality stay in common code, so behaviour is the
 * same on all platforms.
 */
public interface VisionBackend {
    public val name: String

    /** A new (non thread-safe) edge detector for one analysis thread. */
    public fun createEdgeDetector(): EdgeDetector

    public val warper: PerspectiveWarper
}

public object KotlinVisionBackend : VisionBackend {
    override val name: String = "kotlin"
    override fun createEdgeDetector(): EdgeDetector = KotlinEdgeDetector()
    override val warper: PerspectiveWarper = KotlinPerspectiveWarper
}

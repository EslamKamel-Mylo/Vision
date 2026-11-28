package com.mylo.vision.api

import com.mylo.vision.image.ImageCodec
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.LumaSource
import com.mylo.vision.image.RgbImage
import com.mylo.vision.image.platformImageCodec
import com.mylo.vision.model.DocumentDetectionResult
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.ScanError
import com.mylo.vision.model.ScanResult
import com.mylo.vision.pipeline.DocumentDetector
import com.mylo.vision.pipeline.SourceKind
import com.mylo.vision.processing.DocumentProcessor
import com.mylo.vision.cv.KotlinVisionBackend
import com.mylo.vision.cv.VisionBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

/**
 * Entry point of the SDK. Everything runs **on-device**; no network access is ever performed.
 *
 * ```
 * val scanner = EgyptianIdScanner.create {
 *     detection { minimumConfidence = 0.6f }
 *     autoCapture { requireStableFrames = 6 }
 * }
 * val result = scanner.processImage(jpegBytes)     // Option B: your own camera / gallery
 * val session = scanner.createSession(scope)       // Option A building block (see vision-camera)
 * ```
 *
 * Instances are immutable and thread-safe. Detectors handed out by [newDetector] are not.
 */
public class EgyptianIdScanner private constructor(
    public val config: ScannerConfig,
    public val backend: VisionBackend,
    public val codec: ImageCodec,
) {
    /** Low-level: a detector for live frames or still images (one per thread). */
    public fun newDetector(): DocumentDetector = DocumentDetector(config, backend.createEdgeDetector(), backend.warper)

    /** Low-level: detection only, no cropping/encoding. Allocates a detector; prefer [newDetector] in loops. */
    public fun detect(source: LumaSource, kind: SourceKind = SourceKind.CAPTURE): DocumentDetectionResult? = newDetector().detect(source, kind).result

    /** Option B: full pipeline on an encoded still image (JPEG/PNG...), off the caller's thread. */
    public suspend fun processImage(imageBytes: ByteArray, requiredSide: DocumentSide? = null): ScanResult =
        withContext(Dispatchers.Default) { processImageBlocking(imageBytes, requiredSide) }

    /** Blocking variant of [processImage] for callers that manage their own threads. */
    public fun processImageBlocking(imageBytes: ByteArray, requiredSide: DocumentSide? = null): ScanResult {
        val mark = TimeSource.Monotonic.markNow()
        val image = try {
            codec.decode(imageBytes, config.imageProcessing.maxProcessingSide)
        } catch (t: Throwable) {
            return ScanResult.Failure(ScanError.DecodeFailed(t.message ?: t::class.simpleName.orEmpty()))
        }
        val decodeMs = mark.elapsedNow().inWholeMilliseconds
        return try {
            processor().process(image, if (config.output.keepOriginal) imageBytes else null, requiredSide, decodeMs)
        } finally {
            image.wipe()
        }
    }

    /** Full pipeline on already decoded, upright pixels. */
    public fun processImage(image: RgbImage, requiredSide: DocumentSide? = null): ScanResult {
        val bounded = boundSize(image)
        return processor().process(bounded, null, requiredSide)
    }

    /**
     * Creates a live scanning session (frame analysis + auto-capture state machine). Camera
     * integrations feed frames into it; see `vision-camera` for ready-made Android/iOS drivers.
     */
    public fun createSession(scope: CoroutineScope, requiredSide: DocumentSide? = null): ScanSession = ScanSession(this, scope, requiredSide)

    internal fun processor(): DocumentProcessor = DocumentProcessor(config, newDetector(), backend.warper, codec)

    internal fun boundSize(image: RgbImage): RgbImage {
        val maxSide = config.imageProcessing.maxProcessingSide
        val longest = maxOf(image.width, image.height)
        if (longest <= maxSide) return image
        val s = maxSide.toFloat() / longest
        return ImageOps.resize(image, (image.width * s).toInt(), (image.height * s).toInt())
    }

    public companion object {
        public fun create(
            config: ScannerConfig,
            backend: VisionBackend = KotlinVisionBackend,
            codec: ImageCodec = platformImageCodec(),
        ): EgyptianIdScanner = EgyptianIdScanner(config, backend, codec)

        public fun create(block: ScannerConfigBuilder.() -> Unit = {}): EgyptianIdScanner {
            val b = ScannerConfigBuilder().apply(block)
            return EgyptianIdScanner(b.build(), b.visionBackend, b.imageCodec ?: platformImageCodec())
        }
    }
}

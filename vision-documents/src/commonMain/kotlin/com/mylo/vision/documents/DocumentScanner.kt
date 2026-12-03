package com.mylo.vision.documents

import com.mylo.vision.a4.capture.A4AutoCaptureConfig
import com.mylo.vision.a4.capture.A4AutoCaptureEngine
import com.mylo.vision.a4.detection.A4PageDetector
import com.mylo.vision.a4.processing.A4CropConfig
import com.mylo.vision.a4.processing.A4CropError
import com.mylo.vision.a4.processing.A4CropResult
import com.mylo.vision.a4.processing.A4PageCropper
import com.mylo.vision.a4.processing.DocumentEnhancer
import com.mylo.vision.a4.processing.EnhancementSettings
import com.mylo.vision.a4.quality.PageQualityEvaluator
import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.api.ScannerConfig
import com.mylo.vision.capture.AutoCaptureEngine
import com.mylo.vision.cv.KotlinVisionBackend
import com.mylo.vision.cv.VisionBackend
import com.mylo.vision.image.ImageCodec
import com.mylo.vision.image.RgbImage
import com.mylo.vision.image.platformImageCodec
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.OutputFormat
import com.mylo.vision.model.ScanError
import com.mylo.vision.model.ScanResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

/**
 * @property nationalId Egyptian ID pipeline settings. The image is cropped on-device; reading the
 *   printed fields is left to the backend.
 * @property a4Crop A4 detection / quality / crop thresholds.
 */
public data class DocumentScannerConfig(
    val nationalId: ScannerConfig = ScannerConfig(),
    val a4Crop: A4CropConfig = A4CropConfig(),
    val a4AutoCapture: A4AutoCaptureConfig = A4AutoCaptureConfig(),
    val a4Enhancement: EnhancementSettings = EnhancementSettings(),
    /** Long side cap of the decoded capture (memory bound; 4096 px ≈ 48 MB ARGB). */
    val maxDecodeSide: Int = 4096,
)

/**
 * One on-device entry point for apps that keep their own camera and screens:
 * - [newLiveAnalyzer]: detection, stability, quality and auto-capture on live frames;
 * - [process]: crop + perspective-correct a captured still and encode it within a byte budget.
 *
 * Thread-safe and cheap to keep as a singleton (e.g. a Koin `single`). Nothing leaves the device.
 */
public class DocumentScanner(
    public val config: DocumentScannerConfig = DocumentScannerConfig(),
    private val backend: VisionBackend = KotlinVisionBackend,
    private val codec: ImageCodec = platformImageCodec(),
) {
    // Captures are re-encoded with a byte budget, so the ID pipeline outputs lossless PNG internally.
    private val nidStrictConfig = config.nationalId.copy(
        output = config.nationalId.output.copy(format = OutputFormat.PNG, keepOriginal = false),
        imageProcessing = config.nationalId.imageProcessing.copy(maxProcessingSide = minOf(config.maxDecodeSide, config.nationalId.imageProcessing.maxProcessingSide)),
    )
    private val nidStrict = EgyptianIdScanner.create(nidStrictConfig, backend, codec)
    // Manual captures: same detection, no quality/completeness gate (problems are reported, not enforced).
    private val nidLenient = EgyptianIdScanner.create(
        nidStrictConfig.copy(
            quality = nidStrictConfig.quality.copy(
                minimumSharpness = 0f, minimumBrightness = 0f, minimumGlare = 0f, minimumUniformity = 0f,
                minimumResolution = 0f, requireCompleteDocument = false,
            ),
        ),
        backend, codec,
    )
    private val clockStart = TimeSource.Monotonic.markNow()
    private val clock: () -> Long = { clockStart.elapsedNow().inWholeMilliseconds }

    /**
     * @param expectedSide national ID only: frames showing the other side get [DocumentHint.WRONG_SIDE]
     *   and never trigger capture.
     * @param autoCapture when false, [LiveDocumentState.shouldCapture] is never set (manual shutter only).
     */
    public fun newLiveAnalyzer(kind: DocumentKind, expectedSide: DocumentSide? = null, autoCapture: Boolean = true): LiveDocumentAnalyzer = when (kind) {
        DocumentKind.NATIONAL_ID -> {
            val cfg = config.nationalId
            val engine = AutoCaptureEngine(cfg.autoCapture.copy(enabled = autoCapture), cfg.detection, expectedSide, clock)
            LiveDocumentAnalyzer(kind, nidStrict.newDetector() to engine, null, backend.warper)
        }
        DocumentKind.A4_PAGE -> {
            val engine = A4AutoCaptureEngine(config.a4AutoCapture, autoCapture, clock)
            LiveDocumentAnalyzer(kind, null, A4PageDetector(config.a4Crop.detection, backend) to engine, backend.warper)
        }
    }

    /** [processBlocking] on `Dispatchers.Default`. */
    public suspend fun process(imageBytes: ByteArray, kind: DocumentKind, options: CaptureOptions = CaptureOptions()): DocumentCaptureResult =
        withContext(Dispatchers.Default) { processBlocking(imageBytes, kind, options) }

    /**
     * Crops and perspective-corrects a captured photo (JPEG/PNG/HEIC as supported by the platform
     * decoder; EXIF orientation applied) and encodes it per [CaptureOptions.output]. Blocking.
     */
    public fun processBlocking(imageBytes: ByteArray, kind: DocumentKind, options: CaptureOptions = CaptureOptions()): DocumentCaptureResult {
        val t0 = TimeSource.Monotonic.markNow()
        val image = try {
            codec.decode(imageBytes, config.maxDecodeSide)
        } catch (t: Throwable) {
            return DocumentCaptureResult.Failure(CaptureFailure.DECODE_FAILED, t.message ?: "Image could not be decoded")
        }
        return try {
            when (kind) {
                DocumentKind.NATIONAL_ID -> processNid(image, options, t0)
                DocumentKind.A4_PAGE -> processA4(image, options, t0)
            }
        } catch (t: Throwable) {
            DocumentCaptureResult.Failure(CaptureFailure.ENCODE_FAILED, t.message ?: t::class.simpleName.orEmpty())
        } finally {
            image.wipe()
        }
    }

    private fun processNid(image: RgbImage, o: CaptureOptions, t0: TimeSource.Monotonic.ValueTimeMark): DocumentCaptureResult {
        val scanner = if (o.manual) nidLenient else nidStrict
        when (val r = scanner.processImage(image, requiredSide = null)) {
            is ScanResult.Success -> {
                val doc = r.document
                val problems = doc.quality.issues.map { LiveDocumentAnalyzer.problem(it) }.toSet()
                if (o.expectedSide != null && doc.side != DocumentSide.UNKNOWN && doc.side != o.expectedSide) {
                    doc.wipe()
                    return DocumentCaptureResult.Failure(CaptureFailure.WRONG_SIDE, "Expected ${o.expectedSide}, captured ${doc.side}", doc.side, problems)
                }
                val decoded = codec.decode(doc.image, Int.MAX_VALUE)
                val bounds = scaled(doc.cardBounds, doc.width, decoded.width)
                doc.wipe()
                val enc = BudgetEncoder.encode(decoded, o.output, codec)
                val sourceWidth = decoded.width
                decoded.wipe()
                return success(enc, o, DocumentKind.NATIONAL_ID, doc.side, true, r.detection.corners, doc.quality.overallScore, problems, t0,
                    scaled(bounds, sourceWidth, enc.width))
            }
            is ScanResult.Failure -> {
                val problems = r.detection?.quality?.issues?.map { LiveDocumentAnalyzer.problem(it) }?.toSet().orEmpty()
                val reason = when (r.error) {
                    is ScanError.LowQuality -> CaptureFailure.LOW_QUALITY
                    ScanError.DocumentIncomplete -> CaptureFailure.INCOMPLETE
                    ScanError.WrongSide -> CaptureFailure.WRONG_SIDE
                    is ScanError.DecodeFailed -> CaptureFailure.DECODE_FAILED
                    else -> CaptureFailure.NO_DOCUMENT
                }
                if (o.manual && o.fallbackToFullImage && reason == CaptureFailure.NO_DOCUMENT) return fullImage(image, o, DocumentKind.NATIONAL_ID, t0)
                return DocumentCaptureResult.Failure(reason, r.error.message, r.detection?.side ?: DocumentSide.UNKNOWN, problems)
            }
        }
    }

    private fun processA4(image: RgbImage, o: CaptureOptions, t0: TimeSource.Monotonic.ValueTimeMark): DocumentCaptureResult {
        val cropper = A4PageCropper(config.a4Crop.copy(maxOutputLongSide = o.output.maxLongSide ?: config.a4Crop.maxOutputLongSide), backend, codec)
        val r = cropper.crop(image, o.liveState?.a4, enforceQuality = !o.manual && config.a4Crop.rejectLowQuality)
        return when (r) {
            is A4CropResult.Success -> {
                val page = r.page
                val enhanced = DocumentEnhancer.enhance(page.image, o.output.mode, config.a4Enhancement)
                val enc = BudgetEncoder.encode(enhanced, o.output, codec)
                val bounds = scaled(page.pageBounds, page.image.width, enc.width)
                if (enhanced !== page.image) enhanced.wipe()
                page.image.wipe()
                val corners = page.quadPx.corners.map { com.mylo.vision.model.Point(it.x / page.sourceWidth, it.y / page.sourceHeight) }
                success(enc, o, DocumentKind.A4_PAGE, DocumentSide.UNKNOWN, true, corners, page.quality.overallScore,
                    page.quality.issues.map { LiveDocumentAnalyzer.problem(it) }.toSet(), t0, bounds)
            }
            is A4CropResult.Failure -> {
                val (reason, problems) = when (val e = r.error) {
                    A4CropError.DecodeFailed -> CaptureFailure.DECODE_FAILED to emptySet()
                    A4CropError.NoPageFound -> CaptureFailure.NO_DOCUMENT to emptySet()
                    A4CropError.PageIncomplete -> CaptureFailure.INCOMPLETE to setOf(QualityProblem.INCOMPLETE)
                    is A4CropError.LowResolution -> CaptureFailure.LOW_RESOLUTION to setOf(QualityProblem.LOW_RESOLUTION)
                    is A4CropError.LowQuality -> CaptureFailure.LOW_QUALITY to e.quality.issues.map { LiveDocumentAnalyzer.problem(it) }.toSet()
                    is A4CropError.InvalidOutput -> CaptureFailure.NO_DOCUMENT to emptySet()
                    is A4CropError.Blurry -> CaptureFailure.LOW_QUALITY to setOf(QualityProblem.BLURRY)
                }
                if (o.manual && o.fallbackToFullImage && reason != CaptureFailure.DECODE_FAILED) fullImage(image, o, DocumentKind.A4_PAGE, t0)
                else DocumentCaptureResult.Failure(reason, describe(r.error), DocumentSide.UNKNOWN, problems)
            }
        }
    }

    /** Manual capture without a usable outline: keep the whole photo (enhanced for A4), flagged uncropped. */
    private fun fullImage(image: RgbImage, o: CaptureOptions, kind: DocumentKind, t0: TimeSource.Monotonic.ValueTimeMark): DocumentCaptureResult {
        val gray = image.toGray()
        val q = PageQualityEvaluator(config.a4Crop.detection.quality).evaluateRectified(gray, 1f, maxOf(image.width, image.height).toFloat(), 1)
        gray.data.fill(0)
        val out = if (kind == DocumentKind.A4_PAGE) DocumentEnhancer.enhance(image, o.output.mode, config.a4Enhancement) else image
        val enc = BudgetEncoder.encode(out, o.output, codec)
        if (out !== image) out.wipe()
        val problems = (q.issues.map { LiveDocumentAnalyzer.problem(it) } + QualityProblem.INCOMPLETE).toSet()
        return success(enc, o, kind, DocumentSide.UNKNOWN, false, emptyList(), q.overallScore, problems, t0)
    }

    private fun success(
        enc: BudgetEncoded, o: CaptureOptions, kind: DocumentKind, side: DocumentSide, cropped: Boolean,
        corners: List<com.mylo.vision.model.Point>, score: Float, problems: Set<QualityProblem>, t0: TimeSource.Monotonic.ValueTimeMark,
        bounds: com.mylo.vision.model.Rect? = null,
    ) = DocumentCaptureResult.Success(
        enc.bytes, o.output.format, enc.width, enc.height, kind, side, cropped, corners, score, problems, enc.jpegQuality,
        t0.elapsedNow().inWholeMicroseconds / 1000.0,
        bounds ?: com.mylo.vision.model.Rect(0f, 0f, enc.width.toFloat(), enc.height.toFloat()),
    )

    /** Rect in an image [fromWidth] px wide, expressed in the same image resized to [toWidth] px (aspect kept). */
    private fun scaled(r: com.mylo.vision.model.Rect, fromWidth: Int, toWidth: Int): com.mylo.vision.model.Rect {
        val s = toWidth.toFloat() / fromWidth
        return com.mylo.vision.model.Rect(r.left * s, r.top * s, r.right * s, r.bottom * s)
    }

    private fun describe(e: A4CropError): String = when (e) {
        A4CropError.DecodeFailed -> "Image could not be decoded"
        A4CropError.NoPageFound -> "No A4 page found in the photo"
        A4CropError.PageIncomplete -> "The page is not fully inside the photo"
        is A4CropError.LowResolution -> "Page too small (${e.pageLongSidePx}px, need ${e.requiredPx}px)"
        is A4CropError.LowQuality -> "Image quality too low: ${e.quality.issues}"
        is A4CropError.InvalidOutput -> e.reason
        is A4CropError.Blurry -> "The photo is blurry"
    }
}

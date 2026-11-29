package com.mylo.vision.pipeline

import com.mylo.vision.api.ScannerConfig
import com.mylo.vision.classification.Classification
import com.mylo.vision.classification.DocumentClassifier
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.LumaSource
import com.mylo.vision.model.DocumentDetectionResult
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.DocumentType
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import com.mylo.vision.quality.QualityEvaluator
import com.mylo.vision.quality.QualityMetrics
import com.mylo.vision.cv.CornerRefiner
import com.mylo.vision.cv.EdgeDetector
import com.mylo.vision.cv.KotlinEdgeDetector
import com.mylo.vision.cv.KotlinPerspectiveWarper
import com.mylo.vision.cv.PerspectiveWarper
import com.mylo.vision.cv.QuadCandidate
import com.mylo.vision.cv.QuadDetector
import kotlin.math.sqrt
import kotlin.time.TimeSource

/** Where the analysed image comes from; drives the resolution requirement. */
public enum class SourceKind { LIVE_FRAME, CAPTURE }

/**
 * Detailed detection output.
 * @property quadPx corners in source (upright) pixels, document order, orientation resolved.
 */
public class DetectionOutcome(
    public val result: DocumentDetectionResult?,
    public val quadPx: Quad?,
    public val classification: Classification?,
    public val candidate: QuadCandidate?,
    public val candidatesEvaluated: Int,
    public val analysisWidth: Int,
    public val analysisHeight: Int,
    public val elapsedMs: Double,
    /** Per-stage breakdown (ms): downscale, candidates (edges+lines+quads), refine, classify, quality. */
    public val stageMs: Map<String, Double> = emptyMap(),
)

/**
 * Stateless-per-call document detector (it keeps reusable buffers, so use one instance per thread).
 * Pipeline: downscale -> quad candidates -> refine on full-res source -> rectify -> classify ->
 * orientation -> quality.
 */
public class DocumentDetector(
    private val config: ScannerConfig,
    edgeDetector: EdgeDetector = KotlinEdgeDetector(),
    private val warper: PerspectiveWarper = KotlinPerspectiveWarper,
) {
    private val profile = config.documentProfile
    internal val quadDetector: QuadDetector = QuadDetector(config.detection, profile.aspectRatio, edgeDetector)
    /** Second-chance detector for stills: lower Canny thresholds (low-contrast card borders). */
    private val sensitiveQuadDetector: QuadDetector = QuadDetector(
        config.detection, profile.aspectRatio, edgeDetector,
        // Percentile thresholds are set by the strongest texture in view: a barcode filling the frame
        // pushes them above a white card's faint border on a white table.
        com.mylo.vision.cv.EdgeParams(highPercentile = 0.70f, minHighThreshold = 20),
    )
    private val classifier: DocumentClassifier = profile.createClassifier()
    private val qualityEvaluator = QualityEvaluator(config.quality)
    private var analysisBuffer: GrayImage? = null

    /** The downscaled analysis image of the last [detect] call (reused buffer; valid until the next call). */
    internal val lastAnalysisImage: GrayImage? get() = analysisBuffer

    public fun detect(source: LumaSource, kind: SourceKind = SourceKind.LIVE_FRAME, evaluateQuality: Boolean = true): DetectionOutcome {
        val mark = TimeSource.Monotonic.markNow()
        val det = config.detection
        val factor = ImageOps.downscaleFactor(source, det.analysisMaxSide)
        val stages = LinkedHashMap<String, Double>()
        var lap = TimeSource.Monotonic.markNow()
        fun stage(name: String) { stages[name] = (stages[name] ?: 0.0) + lap.elapsedNow().inWholeMicroseconds / 1000.0; lap = TimeSource.Monotonic.markNow() }
        val gray = ImageOps.downscale(source, factor, analysisBuffer).also { analysisBuffer = it }
        stage("downscale")
        // Live frames: fewer candidates and early exit keep latency bounded; stills get the full search.
        val live = kind == SourceKind.LIVE_FRAME
        val detected = quadDetector.detect(gray, maxCandidates = if (live) det.liveMaxCandidates.coerceAtLeast(1) else 10)
        // Still images that are already cropped to the card (gallery uploads, exported scans) have no
        // background around the card, so there is no border to find: try the whole frame too.
        val frameCandidate = if (!live) preCroppedCandidate(gray.width, gray.height) else null
        val candidates = if (frameCandidate != null) detected + frameCandidate else detected
        stage("candidates")
        quadDetector.lastTimings.let { t -> stages["  edges"] = t[0]; stages["  segments"] = t[1]; stages["  quads"] = t[2] }
        val fw = source.uprightWidth; val fh = source.uprightHeight

        data class Scored(val cand: QuadCandidate, val quad: Quad, val cls: Classification, val confidence: Float)
        val offset = (factor - 1) / 2f
        fun score(cands: List<QuadCandidate>): Scored? {
            var best: Scored? = null
            for (cand in cands) {
                val isFrame = cand === frameCandidate
                var quad = if (isFrame) frameQuad(fw, fh) else cand.quad.map { Point(it.x * factor + offset, it.y * factor + offset) }
                if (det.refineCorners && !isFrame) quad = CornerRefiner.refine(source, quad, searchRadius = 2f * factor + 2f)
                stage("refine")
                val crop = warper.warpLuma(source, quad, classifier.inputWidth, classifier.inputHeight)
                val cls = classifier.classify(crop)
                stage("classify")
                val sideAllowed = when (cls.side) {
                    DocumentSide.FRONT -> det.detectFront
                    DocumentSide.BACK -> det.detectBack
                    DocumentSide.UNKNOWN -> true
                }
                if (!sideAllowed) continue
                val confidence = (0.45f * cand.score + 0.55f * cls.documentLikelihood).coerceIn(0f, 1f)
                if (best == null || confidence > best.confidence) best = Scored(cand, quad, cls, confidence)
                if (live && confidence >= EARLY_EXIT_CONFIDENCE) break
            }
            return best
        }
        var best = score(candidates)
        var evaluated = candidates.size
        // Stills only, when nothing (or only a weak outline) was accepted: retry with a larger line budget
        // (busy backgrounds such as wood grain or keyboards can crowd the card's sides out of the default
        // 30 lines) and more sensitive edges (white card on a white table). Live frames never pay this.
        // Also when the accepted outline is geometrically weak: on a close-up the inner print (barcode
        // block, text panel) can form the only rectangles found, while the card's own border is faint.
        if (!live && (best == null || best.confidence < det.minimumConfidence || best.cand.score < WEAK_GEOMETRY_SCORE)) {
            val retry = sensitiveQuadDetector.detect(gray, maxCandidates = 10, maxLines = RETRY_MAX_LINES)
            stage("retry candidates")
            evaluated += retry.size
            val second = score(retry)
            if (second != null && (best == null || second.confidence > best.confidence)) best = second
        }
        val elapsed = { mark.elapsedNow().inWholeMicroseconds / 1000.0 }
        val b = best
        if (b == null || b.confidence < det.minimumConfidence) {
            return DetectionOutcome(null, null, b?.cls, b?.cand, evaluated, gray.width, gray.height, elapsed(), stages)
        }
        val quadPx = if (b.cls.rotated180 && config.imageProcessing.normalizeOrientation) b.quad.rotated180() else b.quad
        // A pre-cropped image *is* the whole card: its corners touch the frame by construction.
        val preCropped = b.cand === frameCandidate
        val completeness = if (preCropped) 1f else QualityMetrics.completeness(quadPx.corners, fw, fh, det.completenessMargin)
        val docWidth = quadPx.meanWidth()
        val quality = if (evaluateQuality) {
            val w = qualityEvaluator.measureWidth
            val h = (w / profile.aspectRatio).toInt()
            val card = warper.warpLuma(source, quadPx, w, h)
            val minWidth = if (kind == SourceKind.CAPTURE) config.quality.minDocumentWidthPx
            else minOf(config.quality.minLiveDocumentWidthPx, (config.quality.minLiveDocumentWidthFraction * minOf(fw, fh)).toInt()).coerceAtLeast(1)
            qualityEvaluator.evaluate(card, quadPx, fw, fh, docWidth, minWidth, det.completenessMargin, preCropped)
        } else null
        stage("quality")
        val normalized = quadPx.scale(1f / fw, 1f / fh)
        val result = DocumentDetectionResult(
            documentType = if (b.cls.side == DocumentSide.UNKNOWN) DocumentType.UNKNOWN else profile.documentType,
            side = b.cls.side,
            corners = normalized.corners,
            boundingBox = normalized.boundingBox(),
            confidence = b.confidence,
            geometryConfidence = b.cand.score,
            classificationConfidence = b.cls.sideConfidence,
            isComplete = completeness >= 1f,
            quality = quality,
            frameWidth = fw,
            frameHeight = fh,
        )
        return DetectionOutcome(result, quadPx, b.cls, b.cand, evaluated, gray.width, gray.height, elapsed(), stages)
    }

    internal fun documentWidthPx(q: Quad): Float = q.meanWidth()

    /**
     * Whole-frame candidate for a still image whose own aspect ratio matches the card's (it is
     * already cropped to the card). Phone photos are 4:3 or 16:9, far outside the tolerance, so
     * ordinary captures never get it. The classifier still has to accept the content.
     */
    private fun preCroppedCandidate(w: Int, h: Int): QuadCandidate? {
        val aspect = maxOf(w, h).toFloat() / minOf(w, h).coerceAtLeast(1)
        if (kotlin.math.abs(aspect - profile.aspectRatio) / profile.aspectRatio > PRE_CROPPED_ASPECT_TOLERANCE) return null
        val quad = frameQuad(w, h)
        return QuadCandidate(quad, 1f, 1f, aspect, 1f, PRE_CROPPED_GEOMETRY_SCORE)
    }

    /** Frame rectangle inset by a hair so the warp never samples outside the image. */
    private fun frameQuad(w: Int, h: Int): Quad {
        val m = 0.004f * minOf(w, h)
        return com.mylo.vision.geometry.GeometryUtils.orderCorners(
            listOf(Point(m, m), Point(w - 1 - m, m), Point(w - 1 - m, h - 1 - m), Point(m, h - 1 - m)),
        )
    }

    private companion object {
        const val EARLY_EXIT_CONFIDENCE = 0.85f
        /** Accepted outlines scoring below this on geometry still trigger the still-image retry. */
        const val WEAK_GEOMETRY_SCORE = 0.5f
        /** Line budget of the still-image retry (default pass uses 30). */
        const val RETRY_MAX_LINES = 50
        /** Relative deviation of the image aspect from the card's for the whole-frame candidate. */
        const val PRE_CROPPED_ASPECT_TOLERANCE = 0.08f
        /** Neutral geometry score: content (classification) must carry the decision. */
        const val PRE_CROPPED_GEOMETRY_SCORE = 0.6f
    }

    @Suppress("unused")
    private fun diag(w: Int, h: Int) = sqrt((w * w + h * h).toFloat())
}

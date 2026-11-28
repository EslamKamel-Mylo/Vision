package com.mylo.vision.ui

import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.model.ProcessedDocument
import com.mylo.vision.model.ScanError
import com.mylo.vision.model.ScanResult
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.create
import platform.posix.memcpy

/**
 * Swift-friendly helpers (Swift sees them as `IosInteropKt.*`). They avoid element-by-element
 * `KotlinByteArray` conversions and handle threading.
 */
private val interopScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** Scanner for the test app (default configuration). */
public fun createTestScanner(): EgyptianIdScanner = EgyptianIdScanner.create()

/** Runs the full pipeline on photo bytes off the main thread; [onResult] is called on the main thread. */
@OptIn(ExperimentalForeignApi::class)
public fun processPhoto(scanner: EgyptianIdScanner, data: NSData, onResult: (ScanResult) -> Unit) {
    val bytes = ByteArray(data.length.toInt())
    if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
    interopScope.launch {
        val result = withContext(Dispatchers.Default) {
            try {
                scanner.processImageBlocking(bytes)
            } catch (t: Throwable) {
                ScanResult.Failure(ScanError.Internal(t.message ?: t::class.simpleName.orEmpty()))
            } finally {
                bytes.fill(0)
            }
        }
        onResult(result)
    }
}

/** Encoded output image (JPEG/PNG) as NSData, e.g. for `UIImage(data:)`. */
@OptIn(ExperimentalForeignApi::class)
public fun imageData(document: ProcessedDocument): NSData =
    document.image.usePinned { NSData.create(bytes = it.addressOf(0), length = document.image.size.convert()) }

/** Human-readable multi-line summary of a result (for test/demo UIs; contains personal data). */
public fun summary(result: ScanResult): String = when (result) {
    is ScanResult.Failure -> buildString {
        appendLine("FAILED: ${result.error.message}")
        result.detection?.let { appendLine("Detected side: ${it.side}, confidence %.2f".fmt(it.confidence)) }
        result.detection?.quality?.let { q -> appendLine("Quality: sharp %.2f, bright %.2f, glare %.2f, issues ${q.issues}".fmt(q.sharpnessScore, q.brightnessScore, q.glareScore)) }
    }.trim()
    is ScanResult.Success -> buildString {
        val d = result.document; val det = result.detection; val q = d.quality
        appendLine("Side: ${d.side}  (classification %.2f, detection %.2f)".fmt(d.classificationConfidence, det.confidence))
        appendLine("Output: ${d.width}x${d.height} ${d.format}, ${d.image.size / 1024} KB")
        appendLine("Quality: overall %.2f  sharp %.2f  bright %.2f  glare %.2f".fmt(q.overallScore, q.sharpnessScore, q.brightnessScore, q.glareScore))
        appendLine("         uniform %.2f  complete %.2f  resolution %.2f".fmt(q.uniformityScore, q.completenessScore, q.resolutionScore))
        if (q.issues.isNotEmpty()) appendLine("Issues: ${q.issues}")
        appendLine("Time: ${d.timings.totalMs} ms (detect ${d.timings.detectMs}, warp ${d.timings.warpMs}, enhance ${d.timings.enhanceMs})")
    }.trim()
}

private fun String.fmt(vararg args: Float): String {
    // Minimal %.2f formatter (String.format is not available in Kotlin/Native common code).
    var out = this
    for (a in args) {
        val r = kotlin.math.round(a * 100) / 100
        val s = r.toString().let { if ('.' !in it) "$it.00" else it.padEnd(it.indexOf('.') + 3, '0') }
        out = out.replaceFirst("%.2f", s)
    }
    return out
}

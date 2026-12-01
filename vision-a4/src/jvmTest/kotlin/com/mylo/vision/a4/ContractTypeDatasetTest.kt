package com.mylo.vision.a4

import com.mylo.vision.a4.classification.ContractDocumentTypes
import com.mylo.vision.a4.classification.DocumentClassifier
import com.mylo.vision.a4.processing.A4PageProcessor
import com.mylo.vision.a4.processing.PageProcessingResult
import com.mylo.vision.image.platformImageCodec
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * End-to-end document-type recognition through the capture pipeline (decode → crop → classify →
 * auto-rotate → enhance → encode) on labelled photos (`..._KYC_...`, `_PN_`, `_C1_`, `_C2_`; other
 * files are expected to be unrecognised). Skipped unless `-Pa4.dataset.dir` is set.
 * Also checks that the output page is upright: re-classifying it must need no rotation. Each photo is
 * additionally fed turned by 90/180/270° (reported; only the photos as taken are asserted).
 */
class ContractTypeDatasetTest {
    @Test fun recognisesEveryLabelledPhoto() {
        val root = System.getProperty("a4.dataset.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }
            ?: run { println("a4.dataset.dir not set; skipping"); return }
        val processor = A4PageProcessor(classifier = DocumentClassifier(ContractDocumentTypes.model))
        val check = DocumentClassifier(ContractDocumentTypes.model)
        val codec = platformImageCodec()
        val typeRe = Regex("_(KYC|PN|C1|C2)_")
        val failures = ArrayList<String>()
        var n = 0
        val times = ArrayList<Double>()
        root.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("png", "jpg", "jpeg") }.sortedBy { it.path }.forEach { f ->
            n += 4
            val expected = typeRe.find(f.name)?.groupValues?.get(1)
            // The photo as taken, then turned 90/180/270° (pages lying any way up on the desk).
            for (turn in listOf(0, 90, 180, 270)) {
            val bytes = if (turn == 0) f.readBytes() else codec.encode(com.mylo.vision.a4.processing.DocumentEnhancer.rotate(codec.decode(f.readBytes(), 4096), turn), com.mylo.vision.model.OutputFormat.JPEG, 92)
            val r = processor.process(bytes, hint = null, manual = false)
            if (r !is PageProcessingResult.Success) { failures += "${f.name} +$turn°: not processed (${(r as PageProcessingResult.Failure).error})"; continue }
            times += r.timings.totalMs
            val p = r.page
            val again = check.classify(codec.decode(p.image, 1200))
            println("${f.name} +$turn°: type=${p.documentType} score=${"%.2f".format(p.documentTypeScore)} rotated=${p.autoRotatedDegrees} ${p.width}x${p.height} residualRotation=${again.rotationDegrees}")
            if (p.documentType != expected) failures += "${f.name} +$turn°: expected $expected got ${p.documentType}"
            else if (expected != null && again.rotationDegrees != 0) failures += "${f.name} +$turn°: output not upright (needs ${again.rotationDegrees}°)"
            }
        }
        println("document types: ${n - failures.size}/$n correct (photos as taken + turned 90/180/270°); median processing ${times.sorted().getOrNull(times.size / 2)} ms")
        failures.forEach(::println)
        // Photos as taken must all pass. Turned copies are reported: a turned photo can make the page
        // detector pick a different outline on a bent sheet (a crop problem, not a recognition one).
        val asTaken = failures.filter { " +0°" in it }
        assertEquals(0, asTaken.size, asTaken.joinToString("\n"))
    }
}

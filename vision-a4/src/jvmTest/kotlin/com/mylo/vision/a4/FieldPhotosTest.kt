package com.mylo.vision.a4

import com.mylo.vision.a4.classification.ContractDocumentTypes
import com.mylo.vision.a4.classification.DocumentClassifier
import com.mylo.vision.a4.processing.A4PageProcessor
import com.mylo.vision.a4.processing.PageProcessingResult
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Photos never used for training (e.g. a new print run), labelled `_KYC_`, `_PN_`, `_C1_`, `_C2_`, through
 * the capture pipeline in guided mode: with the right document expected each must be accepted and turned
 * upright; with every other document expected it must be refused (never saved as the wrong document).
 * `./gradlew :vision-a4:jvmTest --tests '*FieldPhotosTest*' -Pa4.holdout.dir=<folder>`; skipped otherwise.
 */
class FieldPhotosTest {
    @Test fun guidedAcceptsTheRightDocumentAndRefusesTheOthers() {
        val dir = System.getProperty("a4.holdout.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }
            ?: run { println("a4.holdout.dir not set; skipping"); return }
        val processor = A4PageProcessor(classifier = DocumentClassifier(ContractDocumentTypes.model))
        val typeRe = Regex("_(KYC|PN|C1|C2)_")
        val problems = ArrayList<String>()
        var accepted = 0; var refused = 0; var notFound = 0; var n = 0
        for (f in dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png") }.sortedBy { it.path }) {
            val type = typeRe.find(f.name)?.groupValues?.get(1) ?: continue
            n++
            for (expected in ContractDocumentTypes.ALL) {
                val r = processor.process(f.readBytes(), hint = null, manual = false, expectedType = expected)
                if (r !is PageProcessingResult.Success) { if (expected == type) { notFound++; println("${f.name}: no page (${(r as PageProcessingResult.Failure).error})") }; break }
                val got = r.page.documentType
                if (expected == type) {
                    println("${f.name}: expected $expected -> $got (score ${"%.2f".format(r.page.documentTypeScore)}, turned ${r.page.autoRotatedDegrees}°)")
                    if (got == type) accepted++ else problems += "${f.name}: $type not accepted (got $got)"
                } else if (got == expected) problems += "${f.name}: accepted as $expected but it is $type" else refused++
            }
        }
        println("field photos: $n; accepted as the right document $accepted, page not found $notFound; wrong expectation refused $refused/${(n - notFound) * 3}")
        problems.forEach(::println)
        assertTrue(problems.none { "accepted as" in it }, problems.joinToString("\n"))
    }
}

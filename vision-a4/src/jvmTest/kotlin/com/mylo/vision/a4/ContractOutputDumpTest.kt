package com.mylo.vision.a4

import com.mylo.vision.a4.classification.ContractDocumentTypes
import com.mylo.vision.a4.classification.DocumentClassifier
import com.mylo.vision.a4.processing.A4PageProcessor
import com.mylo.vision.a4.processing.PageProcessingResult
import java.io.File
import kotlin.test.Test

/**
 * Photos through the capture pipeline (full-resolution still, no live hint): prints what each result is
 * (document type, turn applied, output size and orientation) and writes the pages to `a4.debug.dir`.
 * `./gradlew :vision-a4:jvmTest --tests '*ContractOutputDumpTest*' -Pa4.dataset.dir=<folder> -Pa4.debug.dir=<out>`
 */
class ContractOutputDumpTest {
    @Test fun resultPages() {
        val dir = System.getProperty("a4.dataset.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }
            ?: run { println("a4.dataset.dir not set; skipping"); return }
        val out = System.getProperty("a4.debug.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.also { it.mkdirs() }
        val processor = A4PageProcessor(classifier = DocumentClassifier(ContractDocumentTypes.model))
        for (f in dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png") }.sortedBy { it.path }) {
            val g = processor.process(f.readBytes(), hint = null, manual = false, expectedType = "KYC")
            println("OUT-GUIDED ${f.name}: ${if (g is PageProcessingResult.Success) "type=${g.page.documentType} score=${"%.2f".format(g.page.documentTypeScore)}" else (g as PageProcessingResult.Failure).error.toString()}")
            val r = processor.process(f.readBytes(), hint = null, manual = true)
            if (r is PageProcessingResult.Success) {
                val p = r.page
                println("OUT ${f.name}: type=${p.documentType} score=${"%.2f".format(p.documentTypeScore)} turned=${p.autoRotatedDegrees} ${p.width}x${p.height} ${if (p.width >= p.height) "LANDSCAPE" else "portrait"} uncropped=${p.isUncropped}")
                out?.resolve(f.nameWithoutExtension.replace(" ", "_") + "_out.jpg")?.writeBytes(p.image)
            } else println("OUT ${f.name}: FAILED ${(r as PageProcessingResult.Failure).error}")
        }
    }
}

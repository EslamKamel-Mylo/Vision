package com.mylo.vision.a4

import com.mylo.vision.a4.classification.DocumentClassifier
import com.mylo.vision.a4.classification.DocumentTemplate
import com.mylo.vision.a4.classification.DocumentTypeModel
import com.mylo.vision.a4.classification.Fingerprint
import com.mylo.vision.a4.classification.PageFingerprint
import com.mylo.vision.a4.processing.A4CropConfig
import com.mylo.vision.a4.processing.A4CropResult
import com.mylo.vision.a4.processing.A4PageCropper
import com.mylo.vision.a4.processing.DocumentEnhancer
import com.mylo.vision.image.RgbImage
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

/**
 * Trains the contract document-type model from labelled photos and validates it leave-one-consumer-out.
 *
 * ```
 * ./gradlew :vision-a4:jvmTest --tests '*ContractModelTrainer*' \
 *   -Pa4.dataset.dir="<Consumers Contracts>" [-Pa4.model.out=<path/MyloContractModelData.kt>] [-Pa4.debug.dir=<out>]
 * ```
 * Layout: `<dir>/<consumer>/..._<TYPE>_....png` where TYPE is one of [TYPES]; the consumer folder is the
 * cross-validation group (a consumer's pages share handwriting, lighting and desk). Photos are never committed.
 *
 * Training: crop each photo with the production cropper (no padding), fingerprint it, align every
 * sample to its type's upright orientation (seeded by [SEED_ROTATION], refined against the class mean),
 * and keep the class mean as the template. With `-Pa4.debug.dir` the upright crops are written so the
 * orientation labels can be checked by eye.
 */
class ContractModelTrainer {
    private val types = listOf("KYC", "PN", "C1", "C2")

    /** Clockwise rotation that makes the *first* sample of each type upright (checked by eye). */
    private val seedRotation = mapOf("KYC" to 0, "PN" to 270, "C1" to 0, "C2" to 0)

    private class Sample(val file: File, val type: String, val group: String, val fp: Fingerprint, val upright: () -> RgbImage) {
        var rotation = 0
        val aligned: Fingerprint get() = fp.rotated(rotation)
    }

    @Test fun train() {
        val root = System.getProperty("a4.dataset.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }
            ?: run { println("a4.dataset.dir not set; skipping"); return }
        val debug = System.getProperty("a4.debug.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.also { it.mkdirs() }
        val cropper = A4PageCropper(A4CropConfig(padding = 0f, rejectLowQuality = false, requireCompletePage = false))
        val samples = ArrayList<Sample>()
        // Luminance-only fingerprints: what the live camera stream (Y plane, no colour) sees.
        val lumaFp = HashMap<String, Fingerprint>()
        val typeRe = Regex("_(${types.joinToString("|")})_")
        val files = root.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("png", "jpg", "jpeg") }.sortedBy { it.path }.toList()
        for (f in files) {
            val type = typeRe.find(f.name)?.groupValues?.get(1) ?: continue
            val img = load(f)
            val crop = cropper.crop(img) as? A4CropResult.Success ?: run { println("NO CROP ${f.name}"); continue }
            val small = DocumentEnhancer.fit(crop.page.image, 640)
            val fp = PageFingerprint.compute(PageFingerprint.printLayer(small))
            lumaFp[f.path] = PageFingerprint.compute(small.toGray())
            samples += Sample(f, type, f.parentFile.name, fp) { small }
        }
        println("samples: ${samples.size} " + types.associateWith { t -> samples.count { it.type == t } })

        // 1. Orientation labels: seed with the first sample of each type, then align to the class mean.
        for (t in types) {
            val cls = samples.filter { it.type == t }
            if (cls.isEmpty()) continue
            var template = cls.first().fp.rotated(seedRotation.getValue(t))
            repeat(3) {
                for (s in cls) s.rotation = ROT.maxBy { r -> s.fp.rotated(r).correlation(template) }
                template = mean(cls.map { it.aligned })
            }
            val rots = cls.groupingBy { it.rotation }.eachCount()
            println("$t orientations in photos (clockwise fix -> count): $rots")
        }
        debug?.let { d ->
            for (s in samples) {
                val up = DocumentEnhancer.rotate(DocumentEnhancer.fit(s.upright(), 500), s.rotation)
                save(up, File(d, "${s.type}_${s.group}_${s.file.nameWithoutExtension.take(17)}.jpg"))
            }
        }

        // 2. Leave-one-consumer-out validation.
        val groups = samples.map { it.group }.distinct()
        var typeOk = 0; var rotOk = 0
        val correctScores = ArrayList<Float>(); val margins = ArrayList<Float>(); val wrongBest = ArrayList<Float>()
        for (g in groups) {
            val train = samples.filter { it.group != g }
            val model = DocumentTypeModel(buildTemplates(train), 0f, 0f)
            val clf = DocumentClassifier(model)
            for (s in samples.filter { it.group == g }) {
                val c = clf.classify(s.fp)
                val ok = c.bestGuess == s.type
                if (ok) typeOk++
                if (ok && c.rotationDegrees == s.rotation) rotOk++
                if (ok) { correctScores += c.score; margins += c.margin } else wrongBest += c.score
                // Best score of a wrong type, for the margin distribution.
                println("  LOCO $g ${s.type} -> ${c.bestGuess} rot=${c.rotationDegrees}/${s.rotation} score=${"%.3f".format(c.score)} margin=${"%.3f".format(c.margin)} 2nd=${c.runnerUp}")
            }
        }
        println("LOCO type accuracy: $typeOk/${samples.size}, type+orientation: $rotOk/${samples.size}")
        // Live frames are luminance only: the same leave-one-out check with luma fingerprints.
        var liveOk = 0; var liveAccepted = 0; val liveScores = ArrayList<Float>()
        for (g in groups) {
            val clf = DocumentClassifier(DocumentTypeModel(buildTemplates(samples.filter { it.group != g }), ContractDocumentTypesThresholds.MIN_SCORE, ContractDocumentTypesThresholds.MIN_MARGIN))
            for (s in samples.filter { it.group == g }) {
                val c = clf.classify(lumaFp.getValue(s.file.path))
                if (c.bestGuess == s.type) { liveOk++; liveScores += c.score }
                if (c.typeId == s.type) liveAccepted++
            }
        }
        println("LOCO live (luma input): best type $liveOk/${samples.size}, accepted $liveAccepted/${samples.size}, score min=${liveScores.minOrNull()} median=${liveScores.sorted().getOrNull(liveScores.size / 2)}")
        println("LOCO correct score min=${correctScores.minOrNull()} median=${correctScores.sorted().getOrNull(correctScores.size / 2)}; margin min=${margins.minOrNull()} median=${margins.sorted().getOrNull(margins.size / 2)}")

        // 3. Negatives: things that are not these forms must not match. Synthetic text page, blank, and
        // the other half of each form (a single A4 page of a two-page spread).
        val full = DocumentTypeModel(buildTemplates(samples), 0f, 0f)
        val clf = DocumentClassifier(full)
        val synthetic = textPage(1240, 1754)
        val negScores = ArrayList<Pair<String, Float>>()
        negScores += "synthetic text" to clf.classify(synthetic.toGray()).score
        negScores += "blank" to clf.classify(RgbImage(1754, 1240, IntArray(1754 * 1240) { -1 })).score
        for (s in samples.filter { it.type != "PN" }.take(12)) {
            val up = DocumentEnhancer.rotate(s.upright(), s.rotation)
            val half = crop(up, 0, 0, up.width / 2, up.height)
            negScores += "left half ${s.type} ${s.group}" to clf.classify(half).score
        }
        negScores.forEach { println("  NEG ${it.first}: ${"%.3f".format(it.second)}") }

        // 3b. Held-out photos (e.g. a new print run), never used for training: `-Pa4.holdout.dir=<folder>`,
        // labelled the same way (`_KYC_`, `_PN_`, `_C1_`, `_C2_` in the file name).
        System.getProperty("a4.holdout.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }?.let { hold ->
            val accepted = DocumentClassifier(DocumentTypeModel(full.templates, ContractDocumentTypesThresholds.MIN_SCORE, ContractDocumentTypesThresholds.MIN_MARGIN))
            for (f in hold.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("png", "jpg", "jpeg") }.sortedBy { it.path }) {
                val type = typeRe.find(f.name)?.groupValues?.get(1)
                val crop = cropper.crop(load(f)) as? A4CropResult.Success ?: run { println("  HOLDOUT ${f.name}: no page outline"); continue }
                val small = DocumentEnhancer.fit(crop.page.image, 640)
                val c = accepted.classify(PageFingerprint.compute(PageFingerprint.printLayer(small)))
                val live = accepted.classify(PageFingerprint.compute(small.toGray()))
                System.getProperty("a4.debug.dir")?.takeIf { it.isNotBlank() }?.let { d ->
                    val fp = PageFingerprint.compute(PageFingerprint.printLayer(small)).rotated(c.rotationDegrees)
                    File(d, "fp_holdout_${f.nameWithoutExtension}.txt").writeText("${fp.width} ${fp.height}\n" + fp.values.joinToString(" "))
                    full.templates.forEach { t -> File(d, "fp_template_${t.typeId}.txt").writeText("${t.fingerprint.width} ${t.fingerprint.height}\n" + t.fingerprint.values.joinToString(" ")) }
                }
                println("  HOLDOUT ${f.name}: expected $type -> ${c.typeId} (best ${c.bestGuess}, score ${"%.3f".format(c.score)}, margin ${"%.3f".format(c.margin)}, rot ${c.rotationDegrees}); live/luma -> ${live.typeId} (${"%.3f".format(live.score)}, margin ${"%.3f".format(live.margin)})")
            }
        }

        // 4. Write the model.
        System.getProperty("a4.model.out")?.takeIf { it.isNotBlank() }?.let { out ->
            val encoded = DocumentTypeModel.encode(full.templates)
            File(out).writeText(generated(encoded, samples.size, groups.size, typeOk, rotOk))
            println("model written to $out (${encoded.length} chars)")
        }
    }

    private fun buildTemplates(train: List<Sample>): List<DocumentTemplate> =
        types.mapNotNull { t -> train.filter { it.type == t }.takeIf { it.isNotEmpty() }?.let { DocumentTemplate(t, mean(it.map { s -> s.aligned })) } }

    private fun mean(fps: List<Fingerprint>): Fingerprint {
        val w = fps.first().width; val h = fps.first().height
        val v = FloatArray(w * h)
        for (f in fps) for (i in v.indices) v[i] += f.values[i]
        PageFingerprint.standardise(v)
        return Fingerprint(w, h, v)
    }

    private fun generated(encoded: String, n: Int, groups: Int, typeOk: Int, rotOk: Int): String = buildString {
        appendLine("package com.mylo.vision.a4.classification")
        appendLine()
        appendLine("// GENERATED by ContractModelTrainer (vision-a4 jvmTest). Do not edit by hand; retrain instead.")
        appendLine("// Trained on $n labelled photos from $groups consumers. Leave-one-consumer-out: type $typeOk/$n, type+orientation $rotOk/$n.")
        appendLine("internal object MyloContractModelData {")
        appendLine("    const val TEMPLATES: String =")
        encoded.chunked(100).forEachIndexed { i, c -> appendLine("        \"$c\"" + if (i < (encoded.length + 99) / 100 - 1) " +" else "") }
        appendLine("}")
    }

    /** Single-column page of ragged text lines (a generic printed letter). */
    private fun textPage(w: Int, h: Int): RgbImage {
        val px = IntArray(w * h) { -1 }
        var seed = 7
        fun rnd(n: Int): Int { seed = seed * 1103515245 + 12345; return ((seed ushr 16) and 0x7FFF) % n }
        var y = h / 10
        while (y < h * 9 / 10) {
            val end = w / 10 + w * 8 / 10 - rnd(w / 4)
            var x = w / 10
            while (x < end) { val ww = 8 + rnd(40); for (yy in y until y + 14) for (xx in x until minOf(x + ww, w)) px[yy * w + xx] = 0xFF202020.toInt(); x += ww + 8 }
            y += 30 + if (rnd(8) == 0) 40 else 0
        }
        return RgbImage(w, h, px)
    }

    private fun crop(img: RgbImage, x: Int, y: Int, w: Int, h: Int): RgbImage =
        RgbImage(w, h, IntArray(w * h) { i -> img.pixels[(y + i / w) * img.width + x + i % w] })

    private fun load(f: File): RgbImage {
        val b = ImageIO.read(f)
        val px = IntArray(b.width * b.height); b.getRGB(0, 0, b.width, b.height, px, 0, b.width)
        return RgbImage(b.width, b.height, px)
    }

    private fun save(img: RgbImage, f: File) {
        val b = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
        b.setRGB(0, 0, img.width, img.height, img.pixels, 0, img.width)
        ImageIO.write(b, "jpg", f)
    }

    private companion object { val ROT = listOf(0, 90, 180, 270) }

    private object ContractDocumentTypesThresholds {
        val MIN_SCORE = com.mylo.vision.a4.classification.ContractDocumentTypes.MIN_SCORE
        val MIN_MARGIN = com.mylo.vision.a4.classification.ContractDocumentTypes.MIN_MARGIN
    }
}

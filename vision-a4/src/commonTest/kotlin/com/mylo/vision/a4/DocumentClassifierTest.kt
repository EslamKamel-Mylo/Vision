package com.mylo.vision.a4

import com.mylo.vision.a4.classification.ContractDocumentTypes
import com.mylo.vision.a4.classification.DocumentClassifier
import com.mylo.vision.a4.classification.DocumentTypeModel
import com.mylo.vision.a4.classification.Fingerprint
import com.mylo.vision.a4.classification.PageFingerprint
import com.mylo.vision.image.GrayImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Photo-free checks of the document-type classifier. Real-photo accuracy is measured by
 * `ContractModelTrainer` / `ContractTypeDatasetTest` (jvmTest, `-Pa4.dataset.dir`), since the contract
 * photos hold personal data and are never committed.
 */
class DocumentClassifierTest {
    private val model = ContractDocumentTypes.model
    private val classifier = DocumentClassifier(model)

    @Test fun builtInModelHasTheFourContractDocuments() {
        assertEquals(ContractDocumentTypes.ALL.toSet(), model.typeIds.toSet())
        for (t in model.templates) {
            val portrait = t.typeId == ContractDocumentTypes.PROMISSORY_NOTE
            assertEquals(if (portrait) PageFingerprint.SHORT else PageFingerprint.LONG, t.fingerprint.width, t.typeId)
            assertTrue(t.fingerprint.correlation(t.fingerprint) > 0.99f, "template ${t.typeId} is not normalised")
        }
    }

    @Test fun encodeDecodeRoundTrip() {
        val again = DocumentTypeModel.decode(DocumentTypeModel.encode(model.templates), model.minScore, model.minMargin)
        for ((a, b) in model.templates.zip(again.templates)) {
            assertEquals(a.typeId, b.typeId)
            assertTrue(a.fingerprint.correlation(b.fingerprint) > 0.999f)
        }
    }

    @Test fun fourQuarterTurnsAreIdentity() {
        val fp = model.templates.first().fingerprint
        val back = fp.rotated(90).rotated(90).rotated(90).rotated(90)
        assertTrue(fp.values.contentEquals(back.values))
        assertEquals(fp.rotated(270).values.toList(), fp.rotated(90).rotated(180).values.toList())
    }

    /** A page drawn from each template's ink map is recognised, in every orientation, with the right fix. */
    @Test fun recognisesRenderedTemplatesInEveryOrientation() {
        for (t in model.templates) {
            val upright = render(t.fingerprint)
            for (turn in listOf(0, 90, 180, 270)) {
                val c = classifier.classify(rotate(upright, turn))
                assertEquals(t.typeId, c.typeId, "${t.typeId} turned $turn°: $c")
                assertEquals((360 - turn) % 360, c.rotationDegrees, "${t.typeId} turned $turn°")
            }
        }
    }

    @Test fun blankAndUnrelatedPagesAreNotRecognised() {
        assertNull(classifier.classify(GrayImage(800, 566).also { it.data.fill(-26) }).typeId, "blank")
        // A plain letter: evenly spaced full-width text lines.
        val letter = GrayImage(566, 800).also { it.data.fill(-26) }
        for (y in 80 until 720 step 22) for (yy in y until y + 9) for (x in 60 until 506) if ((x / 7) % 6 != 0) letter[x, yy] = 40
        assertNull(classifier.classify(letter).typeId, "letter: ${classifier.classify(letter)}")
    }

    /** Paper with ink proportional to the template's positive cells (8 px per cell). */
    private fun render(fp: Fingerprint): GrayImage {
        val cell = 8
        val img = GrayImage(fp.width * cell, fp.height * cell)
        val min = fp.values.min(); val max = fp.values.max()
        for (y in 0 until img.height) for (x in 0 until img.width) {
            val v = (fp.values[(y / cell) * fp.width + x / cell] - min) / (max - min)
            // Ink density → a fraction of dark pixels in a dither pattern, like print seen from afar.
            val dark = ((x * 7 + y * 13) % 16) / 16f < v * v
            img[x, y] = if (dark) 30 else 235
        }
        return img
    }

    private fun rotate(g: GrayImage, degrees: Int): GrayImage {
        val w = g.width; val h = g.height
        return when (degrees) {
            0 -> g
            180 -> GrayImage(w, h, ByteArray(w * h) { g.data[w * h - 1 - it] })
            90 -> GrayImage(h, w).also { o -> for (y in 0 until h) for (x in 0 until w) o.data[x * h + (h - 1 - y)] = g.data[y * w + x] }
            else -> GrayImage(h, w).also { o -> for (y in 0 until h) for (x in 0 until w) o.data[(w - 1 - x) * h + y] = g.data[y * w + x] }
        }
    }
}

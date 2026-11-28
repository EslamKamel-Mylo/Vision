package com.mylo.vision.a4

import com.mylo.vision.a4.model.DocumentOutputMode
import com.mylo.vision.a4.model.ImageFormat
import com.mylo.vision.a4.model.PageOrientation
import com.mylo.vision.a4.model.PageQuality
import com.mylo.vision.a4.model.TextLineDirection
import com.mylo.vision.a4.pdf.PdfDestination
import com.mylo.vision.a4.pdf.PdfExportConfig
import com.mylo.vision.a4.pdf.PdfExporter
import com.mylo.vision.a4.session.ContractSession
import com.mylo.vision.a4.session.NewPage
import com.mylo.vision.a4.storage.PageStorage
import com.mylo.vision.image.platformImageCodec
import com.mylo.vision.model.OutputFormat
import com.mylo.vision.model.Point
import com.mylo.vision.model.Quad
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FileStorageTest {
    private val q = PageQuality(1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, true, emptySet())
    private val codec = platformImageCodec()

    private fun jpegPage(seed: Int): NewPage {
        val w = 1240; val h = 1754 // A4 at 150 dpi
        val img = A4Synthetic.toRgb(A4Synthetic.scene(w, h, Quad(Point(0f, 0f), Point(w - 1f, 0f), Point(w - 1f, h - 1f), Point(0f, h - 1f)), layoutSeed = seed))
        return NewPage(codec.encode(img, OutputFormat.JPEG, 85), w, h, PageOrientation.PORTRAIT, q, ImageFormat.JPEG, DocumentOutputMode.COLOR, byteArrayOf(), TextLineDirection.HORIZONTAL)
    }

    @Test fun pagesLiveInFilesAndAreDeleted() {
        val root = Files.createTempDirectory("a4store").toFile()
        val stale = File(root, "a4-session-old").apply { mkdirs(); File(this, "img-x").writeBytes(byteArrayOf(1)) }
        val unrelated = File(root, "keep-me").apply { writeBytes(byteArrayOf(1)) }
        val s = ContractSession(storage = PageStorage.Directory(root.absolutePath), clock = { 0L })
        assertFalse(stale.exists(), "stale session directory not cleaned")
        assertTrue(unrelated.exists(), "unrelated files must not be touched")
        val dir = File(root, "a4-session-${s.id}")
        val a = s.addPage(jpegPage(1)); val b = s.addPage(jpegPage(2))
        assertEquals(2, dir.listFiles()!!.size)
        s.removePage(a.id)
        assertEquals(1, dir.listFiles()!!.size)
        s.cancel()
        assertFalse(dir.exists(), "cancel must delete the session directory")
        assertTrue(runCatching { b.image }.isFailure)
        root.deleteRecursively()
    }

    @Test fun largeContractStreamsPdfToFile() {
        val root = Files.createTempDirectory("a4pdf").toFile()
        val s = ContractSession(storage = PageStorage.Directory(root.absolutePath), clock = { 0L })
        val page = jpegPage(1)
        repeat(30) { s.addPage(NewPage(page.image, page.width, page.height, page.orientation, q, page.format, page.outputMode, byteArrayOf(), page.textLines)) }
        val contract = s.complete()
        val out = File(root, "contract.pdf")
        val rt = Runtime.getRuntime()
        System.gc()
        val before = rt.totalMemory() - rt.freeMemory()
        val t0 = System.nanoTime()
        val result = PdfExporter(codec).export(contract.pages, PdfExportConfig(destination = PdfDestination.File(out.absolutePath)))
        val ms = (System.nanoTime() - t0) / 1e6
        val after = rt.totalMemory() - rt.freeMemory()
        println("30-page PDF: ${result.byteCount / 1024} KB in ${"%.1f".format(ms)} ms; heap delta ≈ ${(after - before) / 1024} KB (page JPEG ${page.image.size / 1024} KB)")
        assertEquals(30, result.pageCount)
        assertEquals(out.length(), result.byteCount)
        assertFalse(File(out.absolutePath + ".part").exists())
        PdfChecks.assertValid(out.readBytes(), 30)
        // Keep a copy for external validation (PDFKit) in the build directory.
        val keep = File(System.getProperty("user.dir"), "build/a4-test-output").apply { mkdirs() }
        out.copyTo(File(keep, "contract-30-pages.pdf"), overwrite = true)
        contract.release()
        root.deleteRecursively()
    }
}

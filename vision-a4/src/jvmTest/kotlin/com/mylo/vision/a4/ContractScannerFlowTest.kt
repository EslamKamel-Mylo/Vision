package com.mylo.vision.a4

import com.mylo.vision.a4.api.A4ContractScannerConfig
import com.mylo.vision.a4.api.A4ScannerEvent
import com.mylo.vision.a4.api.CaptureRequest
import com.mylo.vision.a4.api.DefaultA4ContractScanner
import com.mylo.vision.a4.model.ContractScannerState
import com.mylo.vision.a4.model.DocumentOutputMode
import com.mylo.vision.a4.model.ScanHint
import com.mylo.vision.a4.pdf.PdfExportConfig
import com.mylo.vision.cv.KotlinVisionBackend
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.platformImageCodec
import com.mylo.vision.model.OutputFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end headless flow with synthetic camera frames: auto-capture of page 1, no duplicate while
 * page 1 stays in view, auto-capture of page 2, retake of page 1, rotation, completion, PDF export.
 */
class ContractScannerFlowTest {
    private val codec = platformImageCodec()
    private var clock = 0L

    private fun liveFrame(seed: Int): GrayImage =
        A4Synthetic.scene(960, 1280, A4Synthetic.rotatedRect(480f, 640f, 660f, 660f * sqrt(2f), 2f), layoutSeed = seed)

    private fun capture(seed: Int): ByteArray = codec.encode(
        A4Synthetic.toRgb(A4Synthetic.scene(1500, 2000, A4Synthetic.rotatedRect(750f, 1000f, 1030f, 1030f * sqrt(2f), 2f), layoutSeed = seed)),
        OutputFormat.PNG, 100,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Free scanning (synthetic pages are no known document); [guided] uses the default KYC → C1 → C2 → PN sequence. */
    private fun newScanner(guided: Boolean = false) = DefaultA4ContractScanner(
        if (guided) A4ContractScannerConfig(outputMode = DocumentOutputMode.DOCUMENT)
        else A4ContractScannerConfig(outputMode = DocumentOutputMode.DOCUMENT, documentSequence = null),
        scope, KotlinVisionBackend, clock = { clock },
    )

    /** Real dispatchers: wait (bounded) until [cond] holds. */
    private suspend fun awaitUntil(what: String, cond: () -> Boolean) {
        withTimeout(20_000) { while (!cond()) delay(5) }
        check(cond()) { what }
    }

    private fun test(block: suspend () -> Unit) = runBlocking { try { block() } finally { scope.cancel() } }

    /** Feeds [frame] until a capture is requested; returns the number of frames used. */
    private fun DefaultA4ContractScanner.feedUntilCapture(frame: GrayImage, max: Int = 40): Int {
        repeat(max) { i ->
            clock += 50
            analyzeFrame(frame)
            if (state.value == ContractScannerState.CAPTURING) return i + 1
        }
        error("no capture after $max frames; status=${status.value}")
    }

    /** Guided mode: a page that is not the expected document is rejected and the KYC is still asked for. */
    @Test fun guidedModeRejectsAPageThatIsNotTheExpectedDocument() = test {
        val scanner = newScanner(guided = true)
        val events = ArrayList<A4ScannerEvent>()
        scope.launch { scanner.events.collect { synchronized(events) { events += it } } }
        delay(100)
        scanner.startScanning()
        assertEquals(com.mylo.vision.a4.classification.ContractDocumentTypes.KYC, scanner.status.value.expectedDocument)
        scanner.feedUntilCapture(liveFrame(1))
        scanner.onCaptured(capture(1))
        awaitUntil("rejection") { synchronized(events) { events.any { it is A4ScannerEvent.CaptureRejected } } }
        val error = (events.first { it is A4ScannerEvent.CaptureRejected } as A4ScannerEvent.CaptureRejected).error
        val wrong = assertIs<com.mylo.vision.a4.model.ContractScannerError.WrongDocument>(error)
        assertEquals(com.mylo.vision.a4.classification.ContractDocumentTypes.KYC, wrong.expected)
        assertEquals(null, wrong.found)
        assertEquals(0, scanner.pages.value.size)
        assertEquals(com.mylo.vision.a4.classification.ContractDocumentTypes.KYC, scanner.status.value.expectedDocument)
    }

    @Test fun multiPageContractEndToEnd() = test {
        val scanner = newScanner()
        val requests = ArrayList<CaptureRequest>()
        val events = ArrayList<A4ScannerEvent>()
        scope.launch { scanner.captureRequests.collect { synchronized(requests) { requests += it } } }
        scope.launch { scanner.events.collect { synchronized(events) { events += it } } }
        delay(100)
        scanner.startScanning()
        assertEquals(ContractScannerState.SEARCHING, scanner.state.value)

        // Page 1: automatic capture.
        val frame1 = liveFrame(1)
        val frames1 = scanner.feedUntilCapture(frame1)
        awaitUntil("capture request") { requests.size == 1 }
        assertFalse(requests[0].manual)
        scanner.onCaptured(capture(1))
        awaitUntil("page 1 added, events=$events") { scanner.pages.value.size == 1 && scanner.state.value == ContractScannerState.PAGE_CAPTURED }
        assertEquals(ContractScannerState.PAGE_CAPTURED, scanner.state.value)
        println("page 1 captured after $frames1 frames; stats=${scanner.frameStats.value}")

        // Page 1 still in view: never captured again.
        clock += 2000
        repeat(30) { clock += 50; scanner.analyzeFrame(frame1) }
        delay(100)
        assertEquals(1, requests.size, "duplicate capture of the same page")
        assertEquals(ScanHint.NEXT_PAGE, scanner.status.value.hint)

        // Page 2.
        scanner.feedUntilCapture(liveFrame(2))
        scanner.onCaptured(capture(2))
        awaitUntil("page 2 added") { scanner.pages.value.size == 2 && scanner.state.value == ContractScannerState.PAGE_CAPTURED }
        val pages = scanner.pages.value
        assertEquals(2, pages.size)
        val (p1, p2) = pages

        // Retake page 1 with page 3's content: same position, new id.
        scanner.retakePage(p1.id)
        clock += 2000
        scanner.feedUntilCapture(liveFrame(3))
        scanner.onCaptured(capture(3))
        awaitUntil("page 1 replaced") { scanner.pages.value.firstOrNull()?.id != p1.id && scanner.state.value == ContractScannerState.PAGE_CAPTURED }
        awaitUntil("retake event") { events.filterIsInstance<A4ScannerEvent.PageCaptured>().size == 3 }
        val afterRetake = scanner.pages.value
        assertEquals(2, afterRetake.size)
        assertNotEquals(p1.id, afterRetake[0].id)
        assertEquals(p2.id, afterRetake[1].id)
        assertEquals(null, scanner.retakeTarget.value)
        val replaced = events.filterIsInstance<A4ScannerEvent.PageCaptured>().last()
        assertEquals(p1.id, replaced.replacedPageId)
        println("page processing timings: ${replaced.timings}")

        // Output: DOCUMENT mode, A4 proportions, text lines found.
        val page = afterRetake[0]
        // Output is padded (real surroundings); the page inside pageBounds has A4 proportions.
        val pb = page.pageBounds
        assertTrue(pb.left > 0f && page.width > pb.width, "page should be padded")
        assertTrue(abs(maxOf(pb.width, pb.height) / minOf(pb.width, pb.height) - 1.4142f) < 0.01f)
        assertEquals(com.mylo.vision.a4.model.TextLineDirection.HORIZONTAL, page.textLines)
        assertTrue(page.quality.isAcceptable)

        // Rotate page 2 by 90°.
        scanner.rotatePage(p2.id, 90)
        awaitUntil("rotation published") { scanner.pages.value[1].width == p2.height }
        val rotated = scanner.pages.value[1]
        assertEquals(p2.id, rotated.id)
        assertEquals(p2.width, rotated.height); assertEquals(p2.height, rotated.width)
        assertEquals(p2.pageBounds.width, rotated.pageBounds.height, "page bounds rotate with the image")

        // Reorder, complete, export.
        scanner.reorderPages(listOf(rotated.id, afterRetake[0].id))
        val contract = scanner.completeContract()
        assertEquals(2, contract.pageCount)
        assertEquals(rotated.id, contract.pages[0].id)
        val pdf = scanner.exportPdf(contract, PdfExportConfig())
        PdfChecks.assertValid(assertNotNull(pdf.bytes), 2)
        PdfChecks.save("contract-flow.pdf", pdf.bytes!!)
        contract.release()
        assertTrue(runCatching { contract.pages[0].image }.isFailure)
        scanner.close()
    }

    @Test fun manualCaptureWithoutPageKeepsFullFrame() = test {
        val scanner = newScanner()
        scanner.startScanning()
        assertTrue(scanner.captureManually())
        assertFalse(scanner.captureManually(), "second manual capture while one is running")
        val blank = codec.encode(A4Synthetic.toRgb(A4Synthetic.flat(1200, 1600, 120)), OutputFormat.PNG, 100)
        scanner.onCaptured(blank)
        awaitUntil("manual page added") { scanner.pages.value.size == 1 }
        val page = scanner.pages.value.single()
        assertTrue(page.isUncropped)
        scanner.cancelSession()
        awaitUntil("pages cleared") { scanner.pages.value.isEmpty() }
        assertTrue(runCatching { page.image }.isFailure, "cancel must delete pages")
    }

    @Test fun failedProcessingReturnsToSearching() = test {
        val scanner = newScanner()
        scanner.startScanning()
        scanner.feedUntilCapture(liveFrame(1))
        scanner.onCaptured(byteArrayOf(1, 2, 3))
        // Scanning resumed immediately; the background failure is then reported and re-arms the page.
        awaitUntil("failure handled") { scanner.status.value.error != null && scanner.pendingPages.value == 0 }
        assertEquals(ContractScannerState.SEARCHING, scanner.state.value)
        assertNotNull(scanner.status.value.error)
        assertEquals(0, scanner.pages.value.size)
    }

    private fun abs(v: Float) = kotlin.math.abs(v)
}

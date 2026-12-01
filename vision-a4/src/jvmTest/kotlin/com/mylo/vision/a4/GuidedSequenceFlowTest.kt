package com.mylo.vision.a4

import com.mylo.vision.a4.api.A4ContractScannerConfig
import com.mylo.vision.a4.api.A4ScannerEvent
import com.mylo.vision.a4.api.CaptureRequest
import com.mylo.vision.a4.api.DefaultA4ContractScanner
import com.mylo.vision.a4.classification.ContractDocumentTypes
import com.mylo.vision.a4.model.ContractScannerState
import com.mylo.vision.a4.model.ScanHint
import com.mylo.vision.cv.KotlinVisionBackend
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.ImageOps
import com.mylo.vision.image.LumaFrame
import com.mylo.vision.image.RgbImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Guided KYC → C1 → C2 → PN scanning on real photos replayed as hand-held live frames, per consumer:
 * 1. after the KYC, the promissory note is shown while C1 is expected → held with WRONG_DOCUMENT, no capture;
 * 2. then the documents in order → each captured and recognised; pages are never out of order and at
 *    least 90 % of the consumers finish hands-free (a bent sheet whose outline keeps jumping never steadies).
 * Skipped unless `-Pa4.dataset.dir` (folder of consumer folders) is set.
 */
class GuidedSequenceFlowTest {
    @Test fun guidedFlowPerConsumer() = runBlocking {
        val root = System.getProperty("a4.dataset.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }
            ?: run { println("a4.dataset.dir not set; skipping"); return@runBlocking }
        val consumers = root.listFiles()!!.filter { it.isDirectory }.sortedBy { it.name }
        val problems = ArrayList<String>()
        var wrongHeld = 0; var completed = 0
        val incomplete = ArrayList<String>()
        for (dir in consumers) {
            fun photo(type: String) = dir.listFiles()!!.filter { "_${type}_" in it.name }.minByOrNull { it.name }!!
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            var clock = 0L
            val scanner = DefaultA4ContractScanner(A4ContractScannerConfig(), scope, KotlinVisionBackend, clock = { clock })
            val requests = ArrayList<CaptureRequest>(); val rejected = ArrayList<String>()
            scope.launch { scanner.captureRequests.collect { synchronized(requests) { requests += it } } }
            scope.launch { scanner.events.collect { e -> if (e is A4ScannerEvent.CaptureRejected) synchronized(rejected) { rejected += e.error.message } } }
            delay(30)
            scanner.startScanning()

            /** Shows [f] for up to [frames] frames; captures when asked. Returns the states seen. */
            suspend fun show(f: File, frames: Int = 40): List<String> {
                val bytes = f.readBytes()
                val small = live(f)
                val seen = ArrayList<String>()
                for (i in 0 until frames) {
                    clock += 125
                    scanner.analyzeFrame(jittered(small, ((i * 7) % 5) - 2, ((i * 3) % 5) - 2))
                    val st = scanner.status.value
                    seen += "${st.state}/${st.hint}"
                    if (st.state == ContractScannerState.CAPTURING) {
                        delay(20)
                        scanner.onCaptured(bytes.copyOf())
                        val t0 = System.currentTimeMillis()
                        while (System.currentTimeMillis() - t0 < 15000 && scanner.pendingPages.value > 0) delay(10)
                        delay(50)
                        break
                    }
                }
                // Page taken away: a few empty frames.
                repeat(12) { clock += 125; scanner.analyzeFrame(blank) }
                return seen
            }

            show(photo("KYC"))
            val before = scanner.pages.value.size
            val wrong = show(photo("PN"), frames = 30)
            val held = wrong.count { it.endsWith(ScanHint.WRONG_DOCUMENT.name) }
            if (scanner.pages.value.size != before) problems += "${dir.name}: PN was added while C1 was expected"
            else if (held == 0) problems += "${dir.name}: PN not flagged as wrong document (${wrong.takeLast(5)})" else wrongHeld++
            for (t in listOf("C1", "C2", "PN")) show(photo(t))
            val types = scanner.pages.value.map { it.documentType }
            val final = scanner.status.value
            println("${dir.name}: pages=$types wrongHeldFrames=$held rejected=$rejected final=${final.state}/${final.hint} expected=${final.expectedDocument}")
            // Never out of order: the pages are always a prefix of the sequence.
            if (types != ContractDocumentTypes.ALL.take(types.size)) problems += "${dir.name}: out of order $types"
            if (types == ContractDocumentTypes.ALL && final.hint == ScanHint.ALL_DOCUMENTS_CAPTURED) completed++
            else incomplete += "${dir.name}: stopped at $types (expected ${final.expectedDocument})"
            scanner.close(); scope.cancel()
        }
        println("guided: wrong document held $wrongHeld/${consumers.size}, sequence completed $completed/${consumers.size}")
        (problems + incomplete).forEach(::println)
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
        // A page whose outline keeps jumping (a bent sheet) never steadies for auto-capture; the user then
        // gets "Hold still" and the shutter. Require ≥ 90 % of the consumers to finish hands-free.
        assertTrue(completed >= consumers.size * 0.9, "completed $completed/${consumers.size}")
    }

    private val blank = LumaFrame(960, 1280, ByteArray(960 * 1280) { 20 }, 960, rotationDegrees = 0)

    private fun live(f: File): GrayImage {
        val b = ImageIO.read(f)
        val px = IntArray(b.width * b.height); b.getRGB(0, 0, b.width, b.height, px, 0, b.width)
        val s = 1280f / maxOf(b.width, b.height)
        return ImageOps.resize(RgbImage(b.width, b.height, px), (b.width * s).toInt(), (b.height * s).toInt()).toGray()
    }

    /** Upright gray image shifted by (dx, dy), as a raw sensor buffer rotated 90°. */
    private fun jittered(src: GrayImage, dx: Int, dy: Int): LumaFrame {
        val w = src.width; val h = src.height
        val rw = h
        val raw = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val sx = (x - dx).coerceIn(0, w - 1); val sy = (y - dy).coerceIn(0, h - 1)
            raw[(w - 1 - x) * rw + y] = src.data[sy * w + sx]
        }
        return LumaFrame(rw, w, raw, rw, rotationDegrees = 90)
    }
}

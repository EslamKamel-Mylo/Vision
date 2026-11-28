package com.mylo.vision.a4

import com.mylo.vision.a4.api.A4ContractScannerConfig
import com.mylo.vision.a4.api.A4ScannerEvent
import com.mylo.vision.a4.api.CaptureRequest
import com.mylo.vision.a4.api.DefaultA4ContractScanner
import com.mylo.vision.a4.model.ContractScannerState
import com.mylo.vision.cv.KotlinVisionBackend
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

/**
 * Full scanner flow on real photos: each photo is turned into a hand-held live sequence (camera-like
 * Y plane with the sensor rotation, ±2 px jitter, ~8 fps), and when a capture is requested the photo
 * itself is handed over as the capture. Reports frames-to-capture and whether a page was added.
 * `./gradlew :vision-a4:jvmTest --tests '*RealPhotoFlowTest*' -Pa4.dataset.dir=<folder>`
 */
class RealPhotoFlowTest {
    @Test fun realPhotosThroughTheWholeScanner() = runBlocking {
        val dir = System.getProperty("a4.dataset.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }
            ?: run { println("a4.dataset.dir not set; skipping"); return@runBlocking }
        for (f in dir.listFiles()!!.filter { it.extension.lowercase() in setOf("jpg", "jpeg", "png") }.sortedBy { it.name }) {
            val b = ImageIO.read(f)
            val px = IntArray(b.width * b.height); b.getRGB(0, 0, b.width, b.height, px, 0, b.width)
            val full = RgbImage(b.width, b.height, px)
            val s = 1280f / maxOf(b.width, b.height)
            val small = ImageOps.resize(full, (b.width * s).toInt(), (b.height * s).toInt()).toGray()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            var clock = 0L
            val scanner = DefaultA4ContractScanner(A4ContractScannerConfig(), scope, KotlinVisionBackend, clock = { clock })
            val requests = ArrayList<CaptureRequest>(); val events = ArrayList<String>()
            scope.launch { scanner.captureRequests.collect { synchronized(requests) { requests += it } } }
            scope.launch { scanner.events.collect { e -> synchronized(events) { events += when (e) { is A4ScannerEvent.PageCaptured -> "PAGE"; is A4ScannerEvent.CaptureRejected -> "REJECTED: ${e.error.message}"; else -> e.toString() } } } }
            delay(50)
            scanner.startScanning()
            val states = ArrayList<String>()
            var captureFrame = -1
            for (i in 0 until 40) {
                clock += 125
                // Camera-like frame: landscape sensor buffer + rotation, small hand jitter.
                val dx = ((i * 7) % 5) - 2; val dy = ((i * 3) % 5) - 2
                val frame = jittered(small, dx, dy)
                scanner.analyzeFrame(frame)
                val st = scanner.status.value
                states += "${st.state}/${st.hint}/${"%.2f".format(st.stabilityProgress)}"
                if (st.state == ContractScannerState.CAPTURING) { captureFrame = i; break }
            }
            var added = false
            if (captureFrame >= 0) {
                delay(50)
                scanner.onCaptured(f.readBytes())
                val t0 = System.currentTimeMillis()
                while (System.currentTimeMillis() - t0 < 15000 && scanner.pendingPages.value > 0) delay(10)
                delay(100)
                added = scanner.pages.value.isNotEmpty()
                System.getProperty("a4.debug.dir")?.takeIf { it.isNotBlank() }?.let { d ->
                    scanner.pages.value.firstOrNull()?.let { p -> File(d).apply { mkdirs() }.resolve(f.nameWithoutExtension.replace(" ", "_") + "_page.jpg").writeBytes(p.image) }
                }
            }
            println("${f.name}: captureFrame=$captureFrame requests=${requests.size} pageAdded=$added events=$events")
            println("   states: ${states.joinToString(" ")}")
            scanner.close(); scope.cancel()
        }
    }

    /** Upright gray image shifted by (dx, dy), presented as a raw sensor buffer rotated 90° (as on a phone held upright). */
    private fun jittered(src: com.mylo.vision.image.GrayImage, dx: Int, dy: Int): LumaFrame {
        val w = src.width; val h = src.height
        // Raw buffer is the upright image rotated 90° counter-clockwise; rotationDegrees = 90 turns it back.
        val rw = h; val rh = w
        val raw = ByteArray(rw * rh)
        for (y in 0 until h) for (x in 0 until w) {
            val sx = (x - dx).coerceIn(0, w - 1); val sy = (y - dy).coerceIn(0, h - 1)
            // upright (x, y) -> raw (y, w - 1 - x)
            raw[(w - 1 - x) * rw + y] = src.data[sy * w + sx]
        }
        return LumaFrame(rw, rh, raw, rw, rotationDegrees = 90)
    }
}

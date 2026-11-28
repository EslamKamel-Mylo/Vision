package com.mylo.vision.opencv

import android.graphics.BitmapFactory
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.image.LumaFrame
import com.mylo.vision.image.bitmapToRgb
import com.mylo.vision.model.ScanResult
import com.mylo.vision.pipeline.SourceKind
import com.mylo.vision.cv.KotlinVisionBackend
import com.mylo.vision.cv.VisionBackend
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * On-device benchmark. Push real photos (never committed) to the test app's private external dir:
 *   adb push x.jpg /data/local/tmp/ && adb shell run-as com.mylo.vision.opencv.test cp /data/local/tmp/x.jpg files/bench/
 * Results are printed with the NID_BENCH tag. Delete the photos afterwards.
 */
@RunWith(AndroidJUnit4::class)
class DeviceBenchmarkTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    private fun benchDir(): File? = listOfNotNull(File(ctx.filesDir, "bench"), ctx.getExternalFilesDir(null)?.let { File(it, "bench") })
        .firstOrNull { it.isDirectory && !it.list().isNullOrEmpty() }

    private fun log(s: String) = println("NID_BENCH $s")

    @Test fun benchmarkDetectionAndProcessing() {
        val files = benchDir()?.listFiles { f -> f.extension.lowercase() in setOf("jpg", "jpeg", "png") && !f.name.contains("result") }?.sortedBy { it.name }.orEmpty()
        if (files.isEmpty()) { log("no images in bench dir - skipped"); return }
        OpenCvVisionBackend.initialize()
        log("device=${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} sdk=${android.os.Build.VERSION.SDK_INT} abi=${android.os.Build.SUPPORTED_ABIS.first()} cores=${Runtime.getRuntime().availableProcessors()}")
        for (backend in listOf<VisionBackend>(KotlinVisionBackend, OpenCvVisionBackend)) {
            val scanner = EgyptianIdScanner.create { visionBackend = backend; quality { minDocumentWidthPx = 380 } }
            val detector = scanner.newDetector()
            val frameTimes = ArrayList<Double>(); var detected = 0
            val nativeBefore = Debug.getNativeHeapAllocatedSize()
            val javaBefore = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
            var peakNative = 0L; var peakJava = 0L
            for (f in files) {
                val bmp = BitmapFactory.decodeFile(f.path)
                val gray = bitmapToRgb(bmp).toGray(); bmp.recycle()
                // Treat each photo as a camera Y plane (upright, no rotation).
                val frame = LumaFrame(gray.width, gray.height, gray.data)
                repeat(3) { detector.detect(frame, SourceKind.LIVE_FRAME) } // warm-up / JIT
                repeat(10) {
                    val t0 = SystemClock.elapsedRealtimeNanos()
                    val r = detector.detect(frame, SourceKind.LIVE_FRAME)
                    frameTimes += (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
                    if (it == 0 && r.result != null) detected++
                }
                peakNative = maxOf(peakNative, Debug.getNativeHeapAllocatedSize())
                peakJava = maxOf(peakJava, Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() })
            }
            // Stage breakdown (live mode) over all photos.
            val stages = LinkedHashMap<String, Double>()
            for (f in files) {
                val bmp = BitmapFactory.decodeFile(f.path); val gray = bitmapToRgb(bmp).toGray(); bmp.recycle()
                val frame = LumaFrame(gray.width, gray.height, gray.data)
                detector.detect(frame, SourceKind.LIVE_FRAME).stageMs.forEach { (k, v) -> stages[k] = (stages[k] ?: 0.0) + v / files.size }
            }
            log("[${backend.name}] stage avg ms: " + stages.entries.joinToString { "${it.key}=%.1f".format(it.value) })
            frameTimes.sort()
            val avg = frameTimes.average()
            log("[${backend.name}] live detect over ${files.size} photos x10: avg=%.1fms p50=%.1fms p90=%.1fms max=%.1fms -> ~%.0f fps single-thread; detected %d/%d".format(
                avg, frameTimes[frameTimes.size / 2], frameTimes[frameTimes.size * 9 / 10], frameTimes.last(), 1000 / avg, detected, files.size))
            log("[${backend.name}] heap growth during detection: native +%.1f MB, java +%.1f MB (peak, approximate)".format((peakNative - nativeBefore) / 1e6, (peakJava - javaBefore) / 1e6))

            val procTimes = ArrayList<Long>(); val warp = ArrayList<Long>(); var ok = 0
            for (f in files) {
                val bytes = f.readBytes()
                val t0 = SystemClock.elapsedRealtime()
                val r = scanner.processImageBlocking(bytes)
                procTimes += SystemClock.elapsedRealtime() - t0
                if (r is ScanResult.Success) { ok++; warp += r.document.timings.warpMs; r.document.wipe() }
            }
            log("[${backend.name}] processImage (decode+detect+crop+enhance+encode): avg=%.0fms max=%dms, crop/warp avg=%.1fms, success %d/%d".format(
                procTimes.average(), procTimes.max(), warp.average(), ok, files.size))

            // Live session with camera-like frames: 1280x960 raw buffer, rotated 90° (portrait phone/tablet).
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
            val session = scanner.createSession(scope)
            session.start()
            val sessionTimes = ArrayList<Double>()
            for (f in files.take(8)) {
                val bmp = BitmapFactory.decodeFile(f.path)
                val up = android.graphics.Bitmap.createScaledBitmap(bmp, 960, 1280, true); bmp.recycle()
                val g = bitmapToRgb(up).toGray(); up.recycle()
                val raw = ByteArray(1280 * 960)
                for (y in 0 until 960) for (x in 0 until 1280) raw[y * 1280 + x] = g.data[(959 - y) + x * 960] // inverse of 90° cw
                val frame = LumaFrame(1280, 960, raw, rotationDegrees = 90)
                repeat(15) {
                    val t0 = SystemClock.elapsedRealtimeNanos()
                    session.analyzeFrame(frame)
                    if (it >= 3) sessionTimes += (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
                    if (session.status.value.state.name in setOf("CAPTURING", "PROCESSING", "SUCCESS")) session.restart().also { Thread.sleep(20) }
                }
            }
            session.close(); kotlinx.coroutines.runBlocking { scope.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
            sessionTimes.sort()
            log("[${backend.name}] live session 1280x960 rotated frames: avg=%.1fms p50=%.1fms p90=%.1fms -> ~%.0f fps".format(
                sessionTimes.average(), sessionTimes[sessionTimes.size / 2], sessionTimes[sessionTimes.size * 9 / 10], 1000 / sessionTimes.average()))

            // Tablet-sized still: a 12 MP JPEG (photo upscaled to 3000x4000).
            val big = run {
                val bmp = BitmapFactory.decodeFile(files.first().path)
                val up = android.graphics.Bitmap.createScaledBitmap(bmp, 3000, 4000, true); bmp.recycle()
                java.io.ByteArrayOutputStream().also { up.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it); up.recycle() }.toByteArray()
            }
            val bigTimes = (0 until 4).map {
                val t0 = SystemClock.elapsedRealtime()
                val r = scanner.processImageBlocking(big)
                (SystemClock.elapsedRealtime() - t0).also { _ -> (r as? ScanResult.Success)?.let { s -> if (it == 3) log("[${backend.name}] 12MP stages ${s.document.timings}"); s.document.wipe() } }
            }.drop(1)
            log("[${backend.name}] processImage 12 MP JPEG: avg=%.0fms".format(bigTimes.average()))
        }
    }
}

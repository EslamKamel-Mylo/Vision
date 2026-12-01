package com.mylo.vision.a4.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import com.mylo.vision.a4.api.A4ContractScanner
import com.mylo.vision.a4.processing.DocumentEnhancer
import com.mylo.vision.image.GrayImage
import com.mylo.vision.image.RgbImage
import com.mylo.vision.image.platformImageCodec
import com.mylo.vision.model.OutputFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * **Testing/demo only** (simulators and emulators without a usable camera): plays [photos] as the live
 * camera. Each photo is framed like a phone held upright over the desk (a landscape sheet turned
 * sideways, desk-coloured margins to the screen's shape), analysed ~8 times a second through the real
 * scanner, and handed over as the high-resolution capture when one is requested. Tap for the next photo
 * (e.g. to show the wrong document on purpose). Enable with [A4CameraOptions.simulatedPhotos].
 */
@Composable
internal fun A4SimulatedPreview(scanner: A4ContractScanner, photos: List<ByteArray>, modifier: Modifier) {
    var index by remember { mutableIntStateOf(0) }
    BoxWithConstraints(modifier.pointerInput(photos.size) { detectTapGestures { index++ } }) {
        val aspect = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 0.5f
        val photo = photos[index % photos.size]
        val framed by produceState<Framed?>(null, photo, aspect) { value = withContext(Dispatchers.Default) { frame(photo, aspect) } }
        framed?.bitmap?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        val f = framed
        LaunchedEffect(scanner, f) {
            if (f == null) return@LaunchedEffect
            while (isActive) {
                withContext(Dispatchers.Default) { scanner.analyzeFrame(f.gray) }
                delay(120)
            }
        }
        LaunchedEffect(scanner, f) {
            if (f == null) return@LaunchedEffect
            scanner.captureRequests.collect { scanner.onCaptured(f.encoded.copyOf()) }
        }
    }
}

private class Framed(val bitmap: ImageBitmap?, val gray: GrayImage, val encoded: ByteArray)

private fun frame(photo: ByteArray, viewAspect: Float): Framed? = runCatching {
    val codec = platformImageCodec()
    var img = codec.decode(photo, 2400)
    if (img.width > img.height) img = DocumentEnhancer.rotate(img, 90)
    // Hand-held photos have generous desk margins; zoom in a little, as a user filling the screen would.
    val mx = (img.width * 0.06f).toInt(); val my = (img.height * 0.06f).toInt()
    val cw = img.width - 2 * mx; val ch = img.height - 2 * my
    img = RgbImage(cw, ch, IntArray(cw * ch) { i -> img.pixels[(my + i / cw) * img.width + mx + i % cw] })
    // Pad to the view's aspect so the aspect-fill preview shows the whole frame (as the overlay assumes).
    val w: Int; val h: Int
    if (img.width.toFloat() / img.height > viewAspect) { w = img.width; h = (img.width / viewAspect).roundToInt() }
    else { h = img.height; w = (img.height * viewAspect).roundToInt() }
    val desk = 0xFF14213A.toInt()
    val out = RgbImage(w, h, IntArray(w * h) { desk })
    val ox = (w - img.width) / 2; val oy = (h - img.height) / 2
    for (y in 0 until img.height) img.pixels.copyInto(out.pixels, (oy + y) * w + ox, y * img.width, (y + 1) * img.width)
    val encoded = codec.encode(out, OutputFormat.JPEG, 92)
    // A real camera stream is 4:3 with the sheet filling it; here the sheet is padded to the screen's
    // shape, so analyse at a higher resolution to keep the same pixels on the sheet.
    val gray = DocumentEnhancer.fit(out, 2400).toGray()
    Framed(decodeImageBitmap(encoded, 1600), gray, encoded)
}.getOrNull()

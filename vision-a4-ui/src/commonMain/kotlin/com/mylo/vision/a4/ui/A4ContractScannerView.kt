package com.mylo.vision.a4.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mylo.vision.a4.api.A4ContractScanner
import com.mylo.vision.a4.api.A4ContractScannerConfig
import com.mylo.vision.a4.api.A4ScannerEvent
import com.mylo.vision.a4.model.A4DetectionResult
import com.mylo.vision.a4.model.ContractScannerError
import com.mylo.vision.a4.model.ContractScannerState
import com.mylo.vision.a4.model.ContractScannerStatus
import com.mylo.vision.a4.model.ScanHint
import com.mylo.vision.a4.model.ScannedContract
import com.mylo.vision.a4.model.ScannedPage
import com.mylo.vision.cv.KotlinVisionBackend
import com.mylo.vision.cv.VisionBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

private val Accent = Color(0xFF1E88E5)
private val Ok = Color(0xFF2E7D32)
private val Warn = Color(0xFFF9A825)
private val Scrim = Color(0x99000000)

/**
 * Ready-made A4 contract scanner: live camera with automatic page detection and capture, page
 * counter, manual-capture fallback, torch, and a review screen (thumbnails, preview, delete, retake,
 * rotate, reorder, add more, finish). No alignment frame is shown or needed; the outline drawn on
 * detected pages is only feedback.
 *
 * Requires the camera permission to be granted already (permission UX belongs to the host app).
 *
 * @param onContractCompleted the finished contract. Its page images stay readable until you call
 *   `contract.release()`; export or copy them first.
 * @param onCancel the user closed the scanner; the session was discarded.
 */
@Composable
public fun A4ContractScannerView(
    config: A4ContractScannerConfig = A4ContractScannerConfig(),
    onStateChanged: (ContractScannerStatus) -> Unit = {},
    onPageCaptured: (ScannedPage) -> Unit = {},
    onContractCompleted: (ScannedContract) -> Unit,
    onError: (ContractScannerError) -> Unit = {},
    onCancel: () -> Unit = {},
    modifier: Modifier = Modifier,
    backend: VisionBackend = KotlinVisionBackend,
    cameraOptions: A4CameraOptions = A4CameraOptions(),
) {
    val scope = rememberCoroutineScope()
    val scanner = remember(config, backend) { A4ContractScanner.create(config, scope, backend) }
    DisposableEffect(scanner) { onDispose { scanner.close() } }
    A4ContractScannerView(scanner, onStateChanged, onPageCaptured, onContractCompleted, onError, onCancel, modifier, cameraOptions)
}

/** Same as above with a scanner you created (e.g. to observe its flows elsewhere). */
@Composable
public fun A4ContractScannerView(
    scanner: A4ContractScanner,
    onStateChanged: (ContractScannerStatus) -> Unit = {},
    onPageCaptured: (ScannedPage) -> Unit = {},
    onContractCompleted: (ScannedContract) -> Unit,
    onError: (ContractScannerError) -> Unit = {},
    onCancel: () -> Unit = {},
    modifier: Modifier = Modifier,
    cameraOptions: A4CameraOptions = A4CameraOptions(),
) {
    var reviewing by remember { mutableStateOf(false) }
    var finishing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val stateCb by rememberUpdatedState(onStateChanged)
    val pageCb by rememberUpdatedState(onPageCaptured)
    val errorCb by rememberUpdatedState(onError)
    val doneCb by rememberUpdatedState(onContractCompleted)

    LaunchedEffect(scanner) { scanner.status.collect { stateCb(it) } }
    LaunchedEffect(scanner) {
        scanner.events.collect { e ->
            when (e) {
                is A4ScannerEvent.PageCaptured -> pageCb(e.page)
                is A4ScannerEvent.CaptureRejected -> errorCb(e.error)
                else -> Unit
            }
        }
    }
    fun finish() {
        if (finishing) return
        finishing = true
        scope.launch {
            val contract = scanner.completeContract()
            doneCb(contract)
        }
    }

    Box(modifier.fillMaxSize().background(Color.Black)) {
        if (reviewing) {
            A4ReviewScreen(
                scanner = scanner,
                onAddMore = { reviewing = false },
                onRetake = { id -> scanner.retakePage(id); reviewing = false },
                onFinish = { finish() },
                onCancel = { scanner.cancelSession(); onCancel() },
            )
        } else {
            A4CameraScreen(
                scanner = scanner,
                cameraOptions = cameraOptions,
                onReview = { reviewing = true },
                onCancel = { scanner.cancelSession(); onCancel() },
                onError = errorCb,
            )
        }
        if (finishing) {
            Box(Modifier.fillMaxSize().background(Scrim), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color.White) }
        }
    }
}

/** Live camera screen only (use with your own review UI). */
@Composable
public fun A4CameraScreen(
    scanner: A4ContractScanner,
    onReview: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    cameraOptions: A4CameraOptions = A4CameraOptions(),
    onError: (ContractScannerError) -> Unit = {},
) {
    val status by scanner.status.collectAsState()
    val detection by scanner.detection.collectAsState()
    val pages by scanner.pages.collectAsState()
    val retake by scanner.retakeTarget.collectAsState()
    val pending by scanner.pendingPages.collectAsState()
    var controller by remember { mutableStateOf<A4CameraController?>(null) }
    val noTorch = remember { kotlinx.coroutines.flow.MutableStateFlow(false) }
    var cameraError by remember { mutableStateOf<ContractScannerError?>(null) }
    // A rejected capture must be readable: keep its reason on screen for a few seconds.
    var rejection by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(scanner) {
        scanner.events.collect { e ->
            if (e is A4ScannerEvent.CaptureRejected) {
                rejection = e.error.message
                kotlinx.coroutines.delay(3000)
                rejection = null
            }
        }
    }

    DisposableEffect(scanner) {
        scanner.startScanning()
        onDispose { scanner.stopScanning() }
    }

    Box(modifier.fillMaxSize().background(Color.Black)) {
        A4CameraPreview(
            scanner = scanner,
            modifier = Modifier.fillMaxSize(),
            options = cameraOptions,
            onError = { cameraError = it; onError(it) },
            onController = { controller = it },
        )
        DetectionOverlay(detection, status, Modifier.fillMaxSize().pointerInput(controller) {
            detectTapGestures { p -> controller?.focusAt(p.x / size.width, p.y / size.height) }
        })

        // Top bar.
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().background(Scrim).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onCancel) { Text("Cancel", color = Color.White) }
            Spacer(Modifier.weight(1f))
            Text(
                when {
                    retake != null -> "Retaking page ${pages.indexOfFirst { it.id == retake } + 1}"
                    pending > 0 -> "Pages: ${pages.size} (+$pending processing)"
                    else -> "Pages: ${pages.size}"
                },
                color = Color.White, fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.weight(1f))
            val c = controller
            val torchAvailable by (c?.torchAvailable ?: noTorch).collectAsState()
            val torchOn by (c?.torchOn ?: noTorch).collectAsState()
            TextButton(onClick = { c?.setTorch(!torchOn) }, enabled = torchAvailable) {
                Text(if (torchOn) "Flash on" else "Flash off", color = if (torchAvailable) Color.White else Color.Gray)
            }
        }

        // Guidance + bottom controls.
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Scrim).navigationBarsPadding().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val message = cameraError?.message ?: rejection ?: guidance(status)
            Text(message, color = Color.White, fontSize = 16.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { if (status.state == ContractScannerState.CAPTURING || status.state == ContractScannerState.PROCESSING) 1f else status.stabilityProgress },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = if (status.state == ContractScannerState.PAGE_CAPTURED) Ok else Accent,
                trackColor = Color(0x33FFFFFF),
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                LastPageThumb(pages.lastOrNull(), pages.size, Modifier.size(56.dp, 72.dp).clickable(enabled = pages.isNotEmpty(), onClick = onReview))
                val busy = status.state == ContractScannerState.CAPTURING || status.state == ContractScannerState.PROCESSING
                if (scanner.config.allowManualCapture) {
                    Box(
                        Modifier.size(72.dp).clip(CircleShape).border(4.dp, Color.White, CircleShape).padding(6.dp).clip(CircleShape)
                            .background(if (busy) Color.Gray else Color.White).clickable(enabled = !busy) { scanner.captureManually() },
                        contentAlignment = Alignment.Center,
                    ) { if (busy) CircularProgressIndicator(Modifier.size(28.dp), color = Accent, strokeWidth = 3.dp) }
                } else Spacer(Modifier.size(72.dp))
                Button(
                    onClick = onReview, enabled = pages.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent),
                ) { Text("Review") }
            }
        }
    }
}

@Composable
private fun LastPageThumb(page: ScannedPage?, count: Int, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(Color(0x33FFFFFF)), contentAlignment = Alignment.Center) {
        val bmp = remember(page?.id, page?.thumbnail) { page?.let { decodeImageBitmap(it.thumbnail, 256) } }
        if (bmp != null) Image(bmp, contentDescription = "Last page", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        if (count > 0) Text("$count", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.BottomEnd).background(Accent, RoundedCornerShape(4.dp)).padding(horizontal = 5.dp))
    }
}

/**
 * Draws the detected page outline on top of an aspect-fill preview. Optional feedback only: detection
 * never depends on it. Corner mapping assumes the preview shows the same upright frame, centre-cropped.
 */
@Composable
public fun DetectionOverlay(detection: A4DetectionResult?, status: ContractScannerStatus, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val d = detection ?: return@Canvas
        if (status.state == ContractScannerState.PAGE_CAPTURED) return@Canvas
        val fw = d.frameWidth.toFloat(); val fh = d.frameHeight.toFloat()
        val scale = max(size.width / fw, size.height / fh)
        val ox = (size.width - fw * scale) / 2f; val oy = (size.height - fh * scale) / 2f
        val pts = d.corners.map { Offset(ox + it.x * fw * scale, oy + it.y * fh * scale) }
        val color = when {
            !d.isComplete || status.state == ContractScannerState.LOW_QUALITY -> Warn
            status.state == ContractScannerState.READY_TO_CAPTURE || status.state == ContractScannerState.CAPTURING -> Ok
            else -> Accent
        }
        val path = Path().apply { moveTo(pts[0].x, pts[0].y); for (i in 1 until 4) lineTo(pts[i].x, pts[i].y); close() }
        drawPath(path, color.copy(alpha = 0.18f))
        drawPath(path, color, style = Stroke(width = 3.dp.toPx()))
        pts.forEach { drawCircle(color, 6.dp.toPx(), it) }
    }
}

/** User-facing guidance for a status (English). */
public fun guidance(status: ContractScannerStatus): String = when (status.state) {
    ContractScannerState.INITIALIZING -> "Starting camera…"
    ContractScannerState.CAPTURING -> "Capturing…"
    ContractScannerState.PROCESSING -> "Processing page…"
    ContractScannerState.PAGE_CAPTURED -> "Page captured. Place the next page."
    ContractScannerState.READY_TO_CAPTURE -> "Hold still…"
    ContractScannerState.ERROR -> "Scanner error"
    else -> when (status.hint) {
        ScanHint.POINT_AT_PAGE, ScanHint.NONE -> "Point the camera at an A4 page"
        ScanHint.MOVE_CLOSER -> "Move closer to the page"
        ScanHint.SHOW_WHOLE_PAGE -> "Show the whole page, including all four corners"
        ScanHint.HOLD_STILL -> "Hold still"
        ScanHint.IMPROVE_FOCUS -> "Hold steady so the text is sharp"
        ScanHint.MORE_LIGHT -> "More light needed"
        ScanHint.LESS_LIGHT -> "Too bright: reduce the light"
        ScanHint.AVOID_GLARE -> "Glare on the page: tilt the phone slightly"
        ScanHint.AVOID_SHADOW -> "Shadow on the page: change the angle or light"
        ScanHint.NEXT_PAGE -> "Page captured. Turn to the next page."
        ScanHint.MAX_PAGES_REACHED -> "Maximum number of pages reached"
    }
}

/** Review screen: thumbnails, large preview, delete, retake, rotate, reorder, add more, finish. */
@Composable
public fun A4ReviewScreen(
    scanner: A4ContractScanner,
    onAddMore: () -> Unit,
    onRetake: (pageId: String) -> Unit,
    onFinish: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pages by scanner.pages.collectAsState()
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selectedIndex = pages.indexOfFirst { it.id == selectedId }.let { if (it < 0) pages.lastIndex else it }
    val selected = pages.getOrNull(selectedIndex)
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var confirmCancel by remember { mutableStateOf(false) }

    Column(modifier.fillMaxSize().background(Color(0xFF121212)).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (confirmCancel) onCancel() else confirmCancel = true }) {
                Text(if (confirmCancel) "Tap again to discard" else "Discard", color = if (confirmCancel) Warn else Color.White)
            }
            Spacer(Modifier.weight(1f))
            Text("${pages.size} page${if (pages.size == 1) "" else "s"}", color = Color.White, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Button(onClick = onFinish, enabled = pages.isNotEmpty() && !busy, colors = ButtonDefaults.buttonColors(containerColor = Ok)) { Text("Finish") }
        }
        // Large preview of the selected page (decoded downsampled, off the main thread).
        Box(Modifier.weight(1f).fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
            if (selected == null) {
                Text("No pages yet", color = Color.Gray)
            } else {
                BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val maxSide = 1600
                    val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, selected.id, selected.width) {
                        value = selected.thumbnail.let { decodeImageBitmap(it, 512) }
                        value = withContext(Dispatchers.Default) { runCatching { decodeImageBitmap(selected.image, maxSide) }.getOrNull() } ?: value
                    }
                    bmp?.let {
                        Image(it, contentDescription = "Page ${selectedIndex + 1}", contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().aspectRatio(selected.width.toFloat() / selected.height, matchHeightConstraintsFirst = true))
                    }
                    if (selected.isUncropped) Text("Not cropped: no page outline was found", color = Warn, modifier = Modifier.align(Alignment.TopCenter).background(Scrim).padding(6.dp))
                    else if (!selected.quality.isAcceptable) Text("Quality: ${selected.quality.issues.joinToString { it.name.lowercase().replace('_', ' ') }}", color = Warn, modifier = Modifier.align(Alignment.TopCenter).background(Scrim).padding(6.dp))
                }
            }
        }
        if (selected != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                OutlinedButton(onClick = { scanner.movePage(selected.id, selectedIndex - 1) }, enabled = selectedIndex > 0 && !busy) { Text("◀") }
                OutlinedButton(onClick = {
                    busy = true
                    scope.launch { runCatching { scanner.rotatePage(selected.id, 90) }; busy = false }
                }, enabled = !busy) { Text("Rotate") }
                OutlinedButton(onClick = { onRetake(selected.id) }, enabled = !busy) { Text("Retake") }
                OutlinedButton(onClick = { scanner.removePage(selected.id); selectedId = null }, enabled = !busy) { Text("Delete", color = Color(0xFFE57373)) }
                OutlinedButton(onClick = { scanner.movePage(selected.id, selectedIndex + 1) }, enabled = selectedIndex < pages.lastIndex && !busy) { Text("▶") }
            }
        }
        LazyRow(Modifier.fillMaxWidth().height(120.dp).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(pages, key = { _, p -> p.id }) { i, p ->
                val bmp = remember(p.id, p.thumbnail) { decodeImageBitmap(p.thumbnail, 256) }
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(72.dp).clickable { selectedId = p.id }) {
                    Box(Modifier.size(72.dp, 90.dp).clip(RoundedCornerShape(4.dp)).border(if (i == selectedIndex) 3.dp else 1.dp, if (i == selectedIndex) Accent else Color.Gray, RoundedCornerShape(4.dp))) {
                        bmp?.let { Image(it, contentDescription = "Page ${i + 1}", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
                    }
                    Text("${i + 1}", color = Color.White, fontSize = 12.sp)
                }
            }
            item {
                Box(Modifier.size(72.dp, 90.dp).clip(RoundedCornerShape(4.dp)).border(1.dp, Color.Gray, RoundedCornerShape(4.dp)).clickable(onClick = onAddMore), contentAlignment = Alignment.Center) {
                    Text("+ Add", color = Color.White)
                }
            }
        }
    }
}

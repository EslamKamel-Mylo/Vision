package com.mylo.vision.a4.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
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
import com.mylo.vision.i18n.ScannerLanguage
import com.mylo.vision.model.DocumentDetectionResult
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.DocumentType
import com.mylo.vision.model.ScanFeedback
import com.mylo.vision.model.ScannerState
import com.mylo.vision.model.ScannerStatus
import com.mylo.vision.ui.ScannerOverlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

// region Palette (iOS system colours, dark appearance; same as the ID scanner)

private val Bg = Color.Black
private val Cell = Color(0xFF1C1C1E)
private val Elevated = Color(0xFF2C2C2E)
private val Label = Color.White
private val Secondary = Color(0x99EBEBF5)
private val Tertiary = Color(0x4DEBEBF5)
private val Separator = Color(0xA6545458)
private val Blue = Color(0xFF0A84FF)
private val Green = Color(0xFF30D158)
private val Amber = Color(0xFFFFD60A)
private val Red = Color(0xFFFF453A)
private val Frost = Color(0xB31C1C1E)
private val Hairline = Color(0x2EFFFFFF)

// endregion

/**
 * Ready-made contract scanner with the same look and behaviour as the national-ID scanner: the sheet
 * is highlighted where it really lies (AR outline, dimmed surroundings, scan sweep while it steadies,
 * flash on capture, check when saved), descriptive hints in a capsule, and haptics.
 *
 * With a guided sequence (default: KYC form → contract pages 1–2 → contract pages 3–4 → promissory
 * note) the screen asks for one document at a time, shows progress in a step tracker, and when another
 * document is shown it says which one it is and what to scan instead (red highlight, nothing is saved).
 *
 * Requires the camera permission to be granted already (permission UX belongs to the host app).
 *
 * @param onContractCompleted the finished contract. Its page images stay readable until you call
 *   `contract.release()`; export or copy them first.
 * @param onCancel the user closed the scanner; the session was discarded.
 * @param language texts (Arabic or English); follows the app's language by default. Arabic lays the
 *   screens out right to left.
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
    language: ScannerLanguage = ScannerLanguage.system(),
) {
    val scope = rememberCoroutineScope()
    val scanner = remember(config, backend) { A4ContractScanner.create(config, scope, backend) }
    DisposableEffect(scanner) { onDispose { scanner.close() } }
    A4ContractScannerView(scanner, onStateChanged, onPageCaptured, onContractCompleted, onError, onCancel, modifier, cameraOptions, language)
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
    language: ScannerLanguage = ScannerLanguage.system(),
): Unit = WithLanguageDirection(language) {
    LightStatusBarContent()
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

    Box(modifier.fillMaxSize().background(Bg)) {
        if (reviewing) {
            A4ReviewScreen(
                scanner = scanner,
                onAddMore = { reviewing = false },
                onRetake = { id -> scanner.retakePage(id); reviewing = false },
                onFinish = { finish() },
                onCancel = { scanner.cancelSession(); onCancel() },
                language = language,
            )
        } else {
            A4CameraScreen(
                scanner = scanner,
                cameraOptions = cameraOptions,
                onReview = { reviewing = true },
                onCancel = { scanner.cancelSession(); onCancel() },
                onError = errorCb,
                language = language,
            )
        }
        if (finishing) {
            Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Label) }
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
    language: ScannerLanguage = ScannerLanguage.system(),
): Unit = WithLanguageDirection(language) {
    val strings = remember(language) { A4Strings(language) }
    val status by scanner.status.collectAsState()
    val detection by scanner.detection.collectAsState()
    val pages by scanner.pages.collectAsState()
    val retake by scanner.retakeTarget.collectAsState()
    val pending by scanner.pendingPages.collectAsState()
    var controller by remember { mutableStateOf<A4CameraController?>(null) }
    val noTorch = remember { MutableStateFlow(false) }
    var cameraError by remember { mutableStateOf<ContractScannerError?>(null) }
    // A rejected capture (e.g. the wrong document) stays readable for a few seconds; so does "saved".
    var rejection by remember { mutableStateOf<ContractScannerError?>(null) }
    var captured by remember { mutableStateOf<CapturedNotice?>(null) }
    LaunchedEffect(scanner) {
        scanner.events.collect { e ->
            when (e) {
                is A4ScannerEvent.CaptureRejected -> { captured = null; rejection = e.error }
                is A4ScannerEvent.PageCaptured -> { rejection = null; captured = CapturedNotice(e.page.documentType) }
                else -> Unit
            }
        }
    }
    LaunchedEffect(rejection) { if (rejection != null) { delay(3500); rejection = null } }
    LaunchedEffect(captured) { if (captured != null) { delay(2200); captured = null } }

    DisposableEffect(scanner) {
        scanner.startScanning()
        onDispose { scanner.stopScanning() }
    }

    val sequence = scanner.config.documentSequence.orEmpty()
    val guided = sequence.isNotEmpty()
    val problem = rejection ?: cameraError

    Box(modifier.fillMaxSize().background(Bg)) {
        val simulated = cameraOptions.simulatedPhotos?.takeIf { it.isNotEmpty() }
        if (simulated != null) {
            A4SimulatedPreview(scanner, simulated, Modifier.fillMaxSize())
        } else {
            A4CameraPreview(
                scanner = scanner,
                modifier = Modifier.fillMaxSize(),
                options = cameraOptions,
                onError = { cameraError = it; onError(it) },
                onController = { controller = it },
            )
            // Tap to focus (under the overlay, which does not consume touches).
            Box(Modifier.fillMaxSize().pointerInput(controller) {
                detectTapGestures { p -> controller?.focusAt(p.x / size.width, p.y / size.height) }
            })
        }
        ScannerOverlay(
            status = overlayStatus(status, detection, problem, pending),
            hint = { strings.hint(status, problem, captured) },
            statusCapsulePadding = PaddingValues(top = if (guided) 128.dp else 76.dp),
            cornerRounding = 0.012f,
        )

        // Header: close, title + step, torch; step tracker below.
        Column(
            // A solid frosted bar (like the iOS camera's top bar): the labels stay legible over white paper.
            Modifier.fillMaxWidth().background(Color(0xD9000000))
                .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp).padding(top = 6.dp, bottom = 12.dp),
        ) {
            Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassButton(onClick = onCancel) { CloseGlyph() }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    val retakePage = retake?.let { id -> pages.firstOrNull { it.id == id } }
                    val title = when {
                        retakePage != null && retakePage.documentType != null -> strings.retaking(strings.documentName(retakePage.documentType))
                        retakePage != null -> strings.retakingPage(pages.indexOf(retakePage) + 1)
                        guided -> strings.contractTitle
                        else -> strings.pagesCounter(pages.size, pending)
                    }
                    Text(title, color = Label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (guided && retakePage == null) {
                        val step = status.expectedDocument?.let { sequence.indexOf(it) + 1 }
                        Text(if (step != null) strings.stepOf(step, sequence.size) else strings.allDone, color = if (step != null) Secondary else Green, fontSize = 13.sp)
                    }
                }
                val c = controller
                val torchAvailable by (c?.torchAvailable ?: noTorch).collectAsState()
                val torchOn by (c?.torchOn ?: noTorch).collectAsState()
                GlassButton(onClick = { c?.setTorch(!torchOn) }, enabled = torchAvailable, active = torchOn) {
                    BoltGlyph(if (torchOn) Color.Black else if (torchAvailable) Label else Tertiary)
                }
            }
            if (guided) {
                Spacer(Modifier.height(12.dp))
                StepTracker(sequence, pages, status.expectedDocument, strings)
            }
        }

        // Bottom bar: last page, shutter, review.
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xD9000000))
                .navigationBarsPadding().padding(horizontal = 24.dp).padding(top = 16.dp, bottom = 14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    LastPageThumb(pages.lastOrNull(), pages.size, pending, strings, onReview)
                }
                val busy = status.state == ContractScannerState.CAPTURING || status.state == ContractScannerState.PROCESSING
                val blocked = status.hint == ScanHint.ALL_DOCUMENTS_CAPTURED || status.hint == ScanHint.MAX_PAGES_REACHED
                if (scanner.config.allowManualCapture) Shutter(enabled = !busy && !blocked, busy = busy) { scanner.captureManually() }
                else Spacer(Modifier.size(76.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    val complete = guided && sequence.all { t -> pages.any { it.documentType == t } }
                    PillButton(strings.review, onClick = onReview, enabled = pages.isNotEmpty(), prominent = complete)
                }
            }
        }
    }
}

/** The contract scanner status in the ID scanner's overlay model (same colours, animations and haptics). */
internal fun overlayStatus(s: ContractScannerStatus, d: A4DetectionResult?, error: ContractScannerError?, pending: Int): ScannerStatus {
    val state = when (s.state) {
        ContractScannerState.INITIALIZING -> ScannerState.INITIALIZING
        ContractScannerState.SEARCHING -> ScannerState.SEARCHING
        ContractScannerState.DOCUMENT_DETECTED -> ScannerState.DOCUMENT_DETECTED
        ContractScannerState.DOCUMENT_INCOMPLETE -> ScannerState.DOCUMENT_INCOMPLETE
        ContractScannerState.DOCUMENT_UNSTABLE -> ScannerState.DOCUMENT_UNSTABLE
        ContractScannerState.LOW_QUALITY -> ScannerState.LOW_QUALITY
        ContractScannerState.READY_TO_CAPTURE -> ScannerState.READY_TO_CAPTURE
        ContractScannerState.CAPTURING -> ScannerState.CAPTURING
        ContractScannerState.PROCESSING -> ScannerState.PROCESSING
        // The page is verified in the background: show the check only once it was accepted.
        ContractScannerState.PAGE_CAPTURED -> when {
            pending > 0 -> ScannerState.PROCESSING
            error != null -> ScannerState.DOCUMENT_DETECTED
            else -> ScannerState.SUCCESS
        }
        ContractScannerState.ERROR -> ScannerState.ERROR
    }
    val feedback = when {
        error != null || s.hint == ScanHint.WRONG_DOCUMENT -> ScanFeedback.FAILED
        else -> when (s.hint) {
            ScanHint.MOVE_CLOSER -> ScanFeedback.MOVE_CLOSER
            ScanHint.SHOW_WHOLE_PAGE -> ScanFeedback.MOVE_INTO_FRAME
            ScanHint.IMPROVE_FOCUS -> ScanFeedback.TOO_BLURRY
            ScanHint.MORE_LIGHT, ScanHint.AVOID_SHADOW -> ScanFeedback.TOO_DARK
            ScanHint.LESS_LIGHT -> ScanFeedback.TOO_BRIGHT
            ScanHint.AVOID_GLARE -> ScanFeedback.REDUCE_GLARE
            ScanHint.HOLD_STILL -> ScanFeedback.HOLD_STILL
            ScanHint.POINT_AT_PAGE -> ScanFeedback.POINT_AT_ID
            else -> ScanFeedback.NONE
        }
    }
    val detection = d?.let {
        DocumentDetectionResult(
            documentType = DocumentType.UNKNOWN, side = DocumentSide.UNKNOWN, corners = it.corners, boundingBox = it.boundingBox,
            confidence = it.confidence, geometryConfidence = it.confidence, classificationConfidence = 0f, isComplete = it.isComplete,
            quality = null, frameWidth = it.frameWidth, frameHeight = it.frameHeight,
        )
    }
    return ScannerStatus(state, feedback, detection, s.stabilityProgress)
}

// region Camera chrome

/** One segment per document: green when scanned, white while it is the current one. */
@Composable
private fun StepTracker(sequence: List<String>, pages: List<ScannedPage>, expected: String?, strings: A4Strings) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (id in sequence) {
            val done = pages.any { it.documentType == id }
            val current = id == expected
            val bar by animateColorAsState(when { done -> Green; current -> Label; else -> Color(0x40FFFFFF) }, tween(250))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(bar))
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (done) { CheckGlyph(Green, Modifier.size(10.dp)); Spacer(Modifier.width(3.dp)) }
                    Text(
                        strings.documentShort(id), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = when { current -> Label; done -> Secondary; else -> Tertiary },
                        fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

/** Frosted circular button (close, torch). */
@Composable
private fun GlassButton(onClick: () -> Unit, enabled: Boolean = true, active: Boolean = false, content: @Composable () -> Unit) {
    Box(
        Modifier.size(38.dp).clip(CircleShape).background(if (active) Label else Frost).border(0.5.dp, Hairline, CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** iOS camera shutter: white ring and a disc that shrinks while pressed. */
@Composable
private fun Shutter(enabled: Boolean, busy: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val inner by animateFloatAsState(if (pressed) 0.86f else 1f, spring(dampingRatio = 0.6f, stiffness = 600f))
    Box(
        Modifier.size(76.dp).clip(CircleShape).border(4.dp, Label.copy(alpha = if (enabled || busy) 1f else 0.4f), CircleShape)
            .clickable(interactionSource = source, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(62.dp).scale(inner).clip(CircleShape).background(Label.copy(alpha = if (enabled) 1f else 0.35f)))
        if (busy) CircularProgressIndicator(Modifier.size(28.dp), color = Color.Black, strokeWidth = 2.5.dp)
    }
}

@Composable
private fun PillButton(text: String, onClick: () -> Unit, enabled: Boolean, prominent: Boolean) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier.heightIn(min = 38.dp).clip(shape).background(if (prominent) Green else Frost)
            .border(0.5.dp, if (prominent) Color.Transparent else Hairline, shape)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (enabled) (if (prominent) Color.Black else Label) else Tertiary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun LastPageThumb(page: ScannedPage?, count: Int, pending: Int, strings: A4Strings, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.size(58.dp)) {
        Box(
            Modifier.padding(top = 4.dp, end = 4.dp).size(54.dp).clip(shape).background(Frost).border(1.dp, Color(0x66FFFFFF), shape)
                .clickable(enabled = count > 0, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = remember(page?.id, page?.thumbnail) { page?.let { decodeImageBitmap(it.thumbnail, 256) } }
            if (bmp != null) Image(bmp, contentDescription = strings.lastPage, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (pending > 0) CircularProgressIndicator(Modifier.size(20.dp), color = Label, strokeWidth = 2.dp)
        }
        if (count > 0) {
            Text(
                strings.number(count), color = Label, fontSize = 12.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.TopEnd).widthIn(min = 20.dp).clip(CircleShape).background(Blue).padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
    }
}

// endregion

/**
 * Draws the detected page outline on top of an aspect-fill preview (simple variant for custom screens;
 * the ready-made screens use the AR overlay). Corner mapping assumes the preview shows the same upright
 * frame, centre-cropped.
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
            status.hint == ScanHint.WRONG_DOCUMENT -> Red
            !d.isComplete || status.state == ContractScannerState.LOW_QUALITY -> Amber
            status.state == ContractScannerState.READY_TO_CAPTURE || status.state == ContractScannerState.CAPTURING -> Green
            else -> Label
        }
        val path = Path().apply { moveTo(pts[0].x, pts[0].y); for (i in 1 until 4) lineTo(pts[i].x, pts[i].y); close() }
        drawPath(path, color.copy(alpha = 0.12f))
        drawPath(path, color, style = Stroke(width = 3.dp.toPx(), join = StrokeJoin.Round))
    }
}

/** User-facing guidance for a status in [language] (English by default). */
public fun guidance(status: ContractScannerStatus, language: ScannerLanguage = ScannerLanguage.ENGLISH): String =
    A4Strings(language).guidance(status)

/** User-facing text for a scanner error in [language] ([ContractScannerError.message] is English). */
public fun errorText(error: ContractScannerError, language: ScannerLanguage): String = A4Strings(language).error(error)

/** Lays [content] out right to left for an RTL [language], otherwise keeps the host's direction. */
@Composable
private fun WithLanguageDirection(language: ScannerLanguage, content: @Composable () -> Unit) {
    val direction = if (language.isRightToLeft) LayoutDirection.Rtl else LocalLayoutDirection.current
    CompositionLocalProvider(LocalLayoutDirection provides direction, content = content)
}

// region Review

/**
 * Review screen (iOS inset-grouped style): a large preview of the selected page with its recognised
 * document, page actions (rotate, retake, delete), and the document checklist — each expected document
 * with its thumbnail, or "Not scanned yet" with a Scan button. Finish is enabled once every expected
 * document is scanned (any page in free scanning).
 */
@Composable
public fun A4ReviewScreen(
    scanner: A4ContractScanner,
    onAddMore: () -> Unit,
    onRetake: (pageId: String) -> Unit,
    onFinish: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    language: ScannerLanguage = ScannerLanguage.system(),
): Unit = WithLanguageDirection(language) {
    val strings = remember(language) { A4Strings(language) }
    val pages by scanner.pages.collectAsState()
    val sequence = scanner.config.documentSequence.orEmpty()
    val guided = sequence.isNotEmpty()
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selectedIndex = pages.indexOfFirst { it.id == selectedId }.let { if (it < 0) pages.lastIndex else it }
    val selected = pages.getOrNull(selectedIndex)
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var confirmCancel by remember { mutableStateOf(false) }
    val missing = sequence.count { t -> pages.none { it.documentType == t } }
    val canFinish = pages.isNotEmpty() && missing == 0 && !busy
    val recognising = scanner.config.documentTypes != null

    Column(modifier.fillMaxSize().background(Bg).statusBarsPadding().navigationBarsPadding()) {
        // Navigation bar.
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                Text(
                    if (confirmCancel) strings.tapAgainToDiscard else strings.discard, color = Red, fontSize = 17.sp, maxLines = 1,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { if (confirmCancel) onCancel() else confirmCancel = true }.padding(8.dp),
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(strings.review, color = Label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (guided && missing > 0) strings.missing(missing) else strings.pageCount(pages.size),
                    color = if (guided && missing > 0) Amber else Secondary, fontSize = 12.sp,
                )
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                Text(
                    strings.finish, color = if (canFinish) Blue else Tertiary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = canFinish, onClick = onFinish).padding(8.dp),
                )
            }
        }

        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            // Preview.
            Box(Modifier.fillMaxWidth().height(320.dp).clip(RoundedCornerShape(14.dp)).background(Cell), contentAlignment = Alignment.Center) {
                if (selected == null) Text(strings.noPagesYet, color = Secondary)
                else {
                    val bmp by produceState<ImageBitmap?>(null, selected.id, selected.width) {
                        value = decodeImageBitmap(selected.thumbnail, 512)
                        value = withContext(Dispatchers.Default) { runCatching { decodeImageBitmap(selected.image, 1600) }.getOrNull() } ?: value
                    }
                    bmp?.let {
                        Image(
                            it, contentDescription = strings.page(selectedIndex + 1), contentScale = ContentScale.Fit,
                            modifier = Modifier.padding(12.dp).fillMaxSize().aspectRatio(selected.width.toFloat() / selected.height, matchHeightConstraintsFirst = true),
                        )
                    }
                    // The document first; a rotation or quality note after it.
                    val label = when {
                        selected.isUncropped -> strings.notCropped
                        else -> listOfNotNull(
                            if (recognising) strings.documentName(selected.documentType) else null,
                            if (selected.autoRotatedDegrees != 0) strings.autoRotated else null,
                            if (!selected.quality.isAcceptable) strings.quality(selected.quality.issues) else null,
                        ).joinToString(" · ").ifEmpty { null }
                    }
                    if (label != null) {
                        val warn = selected.isUncropped || !selected.quality.isAcceptable || (recognising && selected.documentType == null)
                        Text(
                            label, color = if (warn) Amber else Label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, textAlign = TextAlign.Center,
                            modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp).clip(RoundedCornerShape(50))
                                .background(Color(0xCC000000)).padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
            // Page actions.
            if (selected != null) {
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Cell)) {
                    if (!guided) ActionButton(if (language.isRightToLeft) "→" else "←", null, selectedIndex > 0 && !busy) { scanner.movePage(selected.id, selectedIndex - 1) }
                    ActionButton(strings.rotate, Blue, !busy) {
                        busy = true
                        scope.launch { runCatching { scanner.rotatePage(selected.id, 90) }; busy = false }
                    }
                    ActionButton(strings.retake, Blue, !busy) { onRetake(selected.id) }
                    ActionButton(strings.delete, Red, !busy) { scanner.removePage(selected.id); selectedId = null }
                    if (!guided) ActionButton(if (language.isRightToLeft) "←" else "→", null, selectedIndex < pages.lastIndex && !busy) { scanner.movePage(selected.id, selectedIndex + 1) }
                }
            }

            // Documents checklist (guided) and any other pages.
            if (guided) {
                SectionHeader(strings.documents)
                Group {
                    sequence.forEachIndexed { i, id ->
                        val page = pages.firstOrNull { it.documentType == id }
                        if (i > 0) RowDivider()
                        DocumentRow(
                            title = strings.documentName(id), page = page, selected = page != null && page.id == selected?.id,
                            subtitle = if (page != null) strings.scanned else strings.notScannedYet, done = page != null,
                            action = if (page == null) strings.scan else null,
                            onClick = { if (page != null) selectedId = page.id else onAddMore() },
                        )
                    }
                }
            }
            val listed = if (guided) sequence.mapNotNull { t -> pages.firstOrNull { it.documentType == t }?.id }.toSet() else emptySet()
            val others = pages.filter { it.id !in listed }
            if (others.isNotEmpty()) {
                SectionHeader(if (guided) strings.extraPage else strings.pagesTitle)
                Group {
                    others.forEachIndexed { i, p ->
                        if (i > 0) RowDivider()
                        val index = pages.indexOf(p) + 1
                        DocumentRow(
                            title = if (recognising && p.documentType != null) strings.documentName(p.documentType) else strings.page(index),
                            page = p, selected = p.id == selected?.id, subtitle = strings.page(index), done = false, action = null,
                            onClick = { selectedId = p.id },
                        )
                    }
                }
            }
            if (!guided || missing > 0) {
                Spacer(Modifier.height(16.dp))
                Text(
                    if (guided) strings.scan + " · " + strings.missing(missing) else strings.add, color = Blue, fontSize = 17.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Cell).clickable(onClick = onAddMore).padding(vertical = 13.dp),
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun RowScope.ActionButton(text: String, color: Color?, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.weight(1f).clickable(enabled = enabled, onClick = onClick).padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (enabled) (color ?: Label) else Tertiary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(text.uppercase(), color = Secondary, fontSize = 13.sp, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 22.dp, bottom = 7.dp))
}

@Composable
private fun Group(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Cell)) { content() }
}

@Composable
private fun RowDivider() {
    Box(Modifier.padding(start = 70.dp).fillMaxWidth().height(0.5.dp).background(Separator))
}

@Composable
private fun DocumentRow(title: String, page: ScannedPage?, selected: Boolean, subtitle: String, done: Boolean, action: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(if (selected) Elevated else Color.Transparent).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumb(page, Modifier.size(42.dp, 52.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Label, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (done) { CheckGlyph(Green, Modifier.size(11.dp)); Spacer(Modifier.width(4.dp)) }
                Text(subtitle, color = if (done) Green else Secondary, fontSize = 13.sp)
            }
        }
        if (action != null) {
            Text(
                action, color = Label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Blue).padding(horizontal = 14.dp, vertical = 6.dp),
            )
        } else ChevronGlyph(Tertiary)
    }
}

@Composable
private fun Thumb(page: ScannedPage?, modifier: Modifier) {
    val shape = RoundedCornerShape(6.dp)
    Box(modifier.clip(shape).background(Elevated), contentAlignment = Alignment.Center) {
        if (page == null) {
            Canvas(Modifier.fillMaxSize()) {
                drawRoundRect(
                    Tertiary, style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f))),
                    cornerRadius = CornerRadius(6.dp.toPx()),
                )
            }
        } else {
            val bmp = remember(page.id, page.thumbnail) { decodeImageBitmap(page.thumbnail, 160) }
            bmp?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
    }
}

// endregion

// region Glyphs (drawn: no icon dependency)

@Composable
private fun CloseGlyph(color: Color = Label) {
    Canvas(Modifier.size(13.dp)) {
        val w = 2.dp.toPx()
        drawLine(color, Offset(0f, 0f), Offset(size.width, size.height), w, StrokeCap.Round)
        drawLine(color, Offset(size.width, 0f), Offset(0f, size.height), w, StrokeCap.Round)
    }
}

@Composable
private fun BoltGlyph(color: Color) {
    Canvas(Modifier.size(12.dp, 18.dp)) {
        val w = size.width; val h = size.height
        val p = Path().apply {
            moveTo(w * 0.62f, 0f); lineTo(w * 0.05f, h * 0.58f); lineTo(w * 0.48f, h * 0.58f)
            lineTo(w * 0.36f, h); lineTo(w * 0.95f, h * 0.40f); lineTo(w * 0.52f, h * 0.40f); close()
        }
        drawPath(p, color)
    }
}

@Composable
private fun CheckGlyph(color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val p = Path().apply { moveTo(w * 0.08f, h * 0.55f); lineTo(w * 0.40f, h * 0.85f); lineTo(w * 0.94f, h * 0.18f) }
        drawPath(p, color, style = Stroke(width = w * 0.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun ChevronGlyph(color: Color) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(Modifier.size(8.dp, 14.dp)) {
        val w = size.width; val h = size.height
        val p = if (rtl) Path().apply { moveTo(w, 0f); lineTo(0f, h / 2); lineTo(w, h) } else Path().apply { moveTo(0f, 0f); lineTo(w, h / 2); lineTo(0f, h) }
        drawPath(p, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

// endregion

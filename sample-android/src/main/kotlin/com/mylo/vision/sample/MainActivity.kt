package com.mylo.vision.sample

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.compose.runtime.saveable.rememberSaveable
import android.content.pm.ActivityInfo
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.mylo.vision.api.EgyptianIdScanner
import com.mylo.vision.api.FrameStats
import com.mylo.vision.camera.CameraScanner
import com.mylo.vision.model.DocumentQuality
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.ScanError
import com.mylo.vision.model.ScanResult
import com.mylo.vision.model.ScannerStatus
import com.mylo.vision.opencv.OpenCvVisionBackend
import com.mylo.vision.ui.SimulatedScannerView
import com.mylo.vision.ui.VisionScannerView
import com.mylo.vision.sample.nid.NidCheckScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    /** Scanners are immutable and thread-safe. */
    private fun createScanner() = EgyptianIdScanner.create {
        visionBackend = OpenCvVisionBackend.orFallback()
        output { keepOriginal = false; jpegQuality = 92 }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { AppleTheme { App(::createScanner) } } }
    }

    override fun onDestroy() {
        File(cacheDir, "scans").deleteRecursively()
        // Exported contract PDFs are for sharing during tests only.
        File(cacheDir, "contracts").deleteRecursively()
        super.onDestroy()
    }
}

private val SIDES = listOf<DocumentSide?>(null, DocumentSide.FRONT, DocumentSide.BACK)
private const val MODE_ID = 0
private const val MODE_NID_CHECK = 1
private const val MODE_CONTRACT = 2

@Composable
private fun App(scannerFactory: () -> EgyptianIdScanner) {
    val scanner = remember { scannerFactory() }
    val context = LocalContext.current
    val view = LocalView.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var denied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok; denied = !ok }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }
    var outcome by remember { mutableStateOf<Outcome?>(null) }
    var simulatedPhoto by remember { mutableStateOf<ByteArray?>(null) }
    var side by remember { mutableIntStateOf(0) }
    var showCorners by remember { mutableStateOf(false) }
    // Which scanner is shown (0 ID card, 1 NID check drop-in, 2 contract). Saved: NID check rotates the Activity.
    // `adb shell am start -n com.mylo.vision.sample/.MainActivity --ei mode 2` opens a mode directly (automated tests).
    var mode by rememberSaveable { mutableIntStateOf((context as? android.app.Activity)?.intent?.getIntExtra("mode", 0) ?: 0) }
    val contractMode = mode == MODE_CONTRACT
    // Only the NID check bench (tablet use in mylo-workspace) follows the device orientation.
    val activity = context as? android.app.Activity
    LaunchedEffect(mode) {
        activity?.requestedOrientation =
            if (mode == MODE_NID_CHECK) ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
    var contractBusy by remember { mutableStateOf(false) }

    fun deliver(r: ScanResult) {
        val o = r.toOutcome()
        view.performHapticFeedback(
            if (o.succeeded && Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
            else if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS,
        )
        outcome = o
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when {
            mode == MODE_NID_CHECK -> NidCheckScreen(granted, onRequestPermission = { launcher.launch(Manifest.permission.CAMERA) })
            contractMode -> ContractScannerScreen(
                granted = granted,
                onRequestPermission = { launcher.launch(Manifest.permission.CAMERA) },
                onScanningChange = { contractBusy = it },
            )
            outcome != null -> ResultScreen(outcome!!, onDone = {
                outcome = null
                File(context.cacheDir, "scans").deleteRecursively()
            })
            simulatedPhoto != null -> SimulatedScanScreen(
                scanner, simulatedPhoto!!, SIDES[side], showCorners,
                onResult = { simulatedPhoto = null; deliver(it) },
                onClose = { simulatedPhoto = null },
            )
            granted -> ScanScreen(
                scanner, side, onSideChange = { side = it }, showCorners, onCornersChange = { showCorners = it },
                onResult = ::deliver, onSimulate = { simulatedPhoto = it },
            )
            else -> PermissionScreen(denied) { launcher.launch(Manifest.permission.CAMERA) }
        }
        // Camera-app style mode switch (hidden while a result or the contract camera/review flow is on screen).
        if (outcome == null && simulatedPhoto == null && !contractBusy) {
            ModeTabs(mode, onChange = { mode = it }, Modifier.align(Alignment.BottomCenter))
        }
    }
}

// region Camera

@Composable
private fun ScanScreen(
    scanner: EgyptianIdScanner,
    side: Int,
    onSideChange: (Int) -> Unit,
    showCorners: Boolean,
    onCornersChange: (Boolean) -> Unit,
    onResult: (ScanResult) -> Unit,
    onSimulate: (ByteArray) -> Unit,
) {
    var diagnostics by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<ScannerStatus?>(null) }
    var camera by remember { mutableStateOf<CameraScanner?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    suspend fun read(uri: android.net.Uri) = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }
    // Option B: process an image from any source (here: the photo picker).
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            val bytes = read(uri)
            if (bytes != null) { onResult(scanner.processImage(bytes, SIDES[side])); bytes.fill(0) }
            busy = false
        }
    }
    val simulatePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { read(uri)?.let(onSimulate) }
    }
    val imagesOnly = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)

    Box(Modifier.fillMaxSize()) {
        VisionScannerView(
            scanner = scanner,
            requiredSide = SIDES[side],
            showDebugCorners = showCorners,
            modifier = Modifier.fillMaxSize(),
            onStateChanged = { status = it },
            onScannerReady = { camera = it },
            onResult = { r -> if (r is ScanResult.Success) onResult(r) },
        )

        // Top corners: replay-a-photo (testing on emulators) and diagnostics.
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
            GlassIconButton(Glyph.PLAY, onClick = { simulatePicker.launch(imagesOnly) }, contentDescription = "Replay a photo as a live scan")
            Spacer(Modifier.weight(1f))
            GlassIconButton(Glyph.INFO, onClick = { diagnostics = !diagnostics }, tint = if (diagnostics) Color(0xFFFFD60A) else Color.White, contentDescription = "Diagnostics")
        }
        AnimatedVisibility(diagnostics, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 112.dp, end = 16.dp)) {
            val stats by (camera?.session?.frameStats ?: remember { kotlinx.coroutines.flow.MutableStateFlow<FrameStats?>(null) }).collectAsState()
            Column(Modifier.glass(RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 10.dp)) {
                @Composable fun line(t: String) = Text(t, color = Color.White, fontSize = 12.sp)
                line("State  ${status?.state ?: "-"}")
                stats?.let { line("Frame  %.1f ms · %d×%d · %d cand.".format(it.analysisMs, it.analysisWidth, it.analysisHeight, it.candidates)) }
                status?.detection?.let { line("Side  ${it.side} · conf %.2f · q %.2f".format(it.confidence, it.quality?.overallScore ?: 0f)) }
            }
        }

        // Bottom controls above the mode tabs.
        Row(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 56.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GlassIconButton(Glyph.PHOTO, onClick = { picker.launch(imagesOnly) }, contentDescription = "Check a photo")
            Box(Modifier.glass(RoundedCornerShape(50)).padding(6.dp)) {
                SegmentedControl(listOf("Any", "Front", "Back"), side, onSideChange, Modifier.width(204.dp))
            }
            GlassIconButton(
                if (showCorners) Glyph.SCOPE else Glyph.VIEWFINDER, onClick = { onCornersChange(!showCorners) },
                tint = if (showCorners) Color(0xFFFFD60A) else Color.White, contentDescription = "Debug corners",
            )
        }
        if (busy) ProcessingBadge(Modifier.align(Alignment.Center))
    }
}

@Composable
private fun SimulatedScanScreen(
    scanner: EgyptianIdScanner, photo: ByteArray, side: DocumentSide?, showCorners: Boolean,
    onResult: (ScanResult) -> Unit, onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    Box(Modifier.fillMaxSize()) {
        SimulatedScannerView(scanner, photo, onResult, Modifier.fillMaxSize(), requiredSide = side, showDebugCorners = showCorners)
        GlassIconButton(Glyph.CLOSE, onClick = onClose, contentDescription = "Close", modifier = Modifier.statusBarsPadding().padding(16.dp))
    }
}

/** Camera-app style mode switch: text tabs, the selected one in yellow. */
@Composable
private fun ModeTabs(mode: Int, onChange: (Int) -> Unit, modifier: Modifier) {
    Row(modifier.navigationBarsPadding().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        listOf(MODE_ID to "ID CARD", MODE_NID_CHECK to "NID CHECK", MODE_CONTRACT to "CONTRACT").forEach { (value, label) ->
            Text(
                label,
                color = if (mode == value) Color(0xFFFFD60A) else Color.White.copy(alpha = 0.85f),
                fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp,
                modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onChange(value) }
                    .padding(horizontal = 6.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun ProcessingBadge(modifier: Modifier = Modifier) {
    Column(modifier.glass(RoundedCornerShape(18.dp)).padding(horizontal = 28.dp, vertical = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator(color = Color.White, strokeWidth = 3.dp, modifier = Modifier.size(32.dp))
        Spacer(Modifier.height(12.dp))
        Text("Processing", color = Color.White.copy(alpha = 0.8f), fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun PermissionScreen(denied: Boolean, onRequest: () -> Unit) {
    EmptyState(
        Glyph.CAMERA, "Camera Access",
        if (denied) "Allow camera access in Settings to scan your national ID." else "The scanner needs the camera to find and capture your ID automatically.",
        Modifier.statusBarsPadding(),
    ) { PrimaryButton("Allow Camera", onRequest, Modifier.width(280.dp)) }
}

// endregion

// region Result

/** Plain snapshot of a scan result (the document buffers are wiped right after copying). */
private class Outcome(
    val succeeded: Boolean,
    val card: ImageBitmap?,
    val shareJpeg: ByteArray?,
    val side: String?,
    val message: String,
    val confidence: Float?,
    val output: String?,
    val metrics: List<Pair<String, Float>>,
    val overall: Float?,
    val issues: List<String>,
    val timings: List<Pair<String, Long>>,
)

private fun ScanResult.toOutcome(): Outcome = when (this) {
    is ScanResult.Success -> {
        val doc = document
        val full = BitmapFactory.decodeByteArray(doc.image, 0, doc.image.size)
        val b = doc.cardBounds
        // The output keeps a margin of real surroundings; the preview shows the card only.
        val card = runCatching {
            Bitmap.createBitmap(full, b.left.toInt(), b.top.toInt(), (b.right - b.left).toInt().coerceAtMost(full.width - b.left.toInt()), (b.bottom - b.top).toInt().coerceAtMost(full.height - b.top.toInt()))
        }.getOrDefault(full)
        val t = doc.timings
        Outcome(
            succeeded = true, card = card.asImageBitmap(), shareJpeg = doc.image.copyOf(),
            side = doc.side.label(), message = "Cropped and straightened on device",
            confidence = detection.confidence,
            output = "${doc.width} × ${doc.height} ${doc.format} · ${doc.image.size / 1024} KB",
            metrics = doc.quality.metrics(), overall = doc.quality.overallScore, issues = doc.quality.issueNames(),
            timings = listOf("Total" to t.totalMs, "Detect" to t.detectMs, "Warp" to t.warpMs, "Enhance" to t.enhanceMs, "Encode" to t.encodeMs),
        ).also { doc.wipe() }
    }
    is ScanResult.Failure -> {
        val q = detection?.quality
        val issues = q?.issueNames().orEmpty()
        Outcome(
            succeeded = false, card = null, shareJpeg = null, side = detection?.side?.label(),
            message = error.friendly(issues, detection?.side), confidence = detection?.confidence, output = null,
            metrics = q?.metrics().orEmpty(), overall = q?.overallScore, issues = issues, timings = emptyList(),
        )
    }
}

private fun DocumentSide.label() = name.lowercase().replaceFirstChar { it.uppercase() }
private fun DocumentQuality.metrics() = listOf(
    "Sharpness" to sharpnessScore, "Brightness" to brightnessScore, "Glare" to glareScore,
    "Even lighting" to uniformityScore, "Completeness" to completenessScore, "Resolution" to resolutionScore,
)
private fun DocumentQuality.issueNames() = issues.map { it.name.lowercase().replace('_', ' ').replaceFirstChar { c -> c.uppercase() } }.sorted()

/** Plain-language reason, phrased as what to do next. */
private fun ScanError.friendly(issues: List<String>, side: DocumentSide?) = when (this) {
    is ScanError.LowQuality -> if (issues.isEmpty()) "Image quality is too low. Try again in better light." else "Retake the photo: ${issues.joinToString(", ").lowercase()}."
    ScanError.DocumentIncomplete -> "Part of the card is outside the photo. Keep all four corners in view."
    ScanError.NoDocumentFound -> "No Egyptian national ID was found in this photo."
    ScanError.WrongSide -> when (side) {
        DocumentSide.FRONT -> "You scanned the front of the card. Turn it over and scan the back."
        DocumentSide.BACK -> "You scanned the back of the card. Turn it over and scan the front."
        else -> "This is the other side of the card. Turn it over and try again."
    }
    else -> message
}

@Composable
private fun ResultScreen(o: Outcome, onDone: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    BackHandler(onBack = onDone)
    Box(Modifier.fillMaxSize().background(p.groupedBackground)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding()) {
            // Navigation bar: centred title, share on the right.
            Box(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 16.dp)) {
                Text("Scan Result", style = Type.headline, color = p.label, modifier = Modifier.align(Alignment.Center))
                o.shareJpeg?.let { jpeg ->
                    Box(
                        Modifier.align(Alignment.CenterEnd).size(40.dp).clip(CircleShape).background(p.cell).clickable {
                            // Testing only: share via app-private cache + FileProvider. Deleted on retry/exit.
                            val dir = File(context.cacheDir, "scans").apply { mkdirs() }
                            val file = File(dir, "nid_${o.side?.lowercase() ?: "card"}.jpg").apply { writeBytes(jpeg) }
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                            val send = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            context.startActivity(Intent.createChooser(send, "Share scan (testing only)"))
                        },
                        contentAlignment = Alignment.Center,
                    ) { GlyphIcon(Glyph.SHARE, p.label, 20.dp) }
                }
            }
            Spacer(Modifier.height(16.dp))
            o.card?.let { CardPreview(it, Modifier.padding(horizontal = 24.dp)); Spacer(Modifier.height(24.dp)) }

            // Status header, aligned with the section headers.
            Row(Modifier.padding(horizontal = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(if (o.succeeded) Glyph.CHECK_SEAL else Glyph.WARNING, if (o.succeeded) p.green else p.orange, 30.dp)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(if (o.succeeded) "${o.side ?: "ID"} side captured" else "Not captured", style = Type.headline, color = p.label)
                    Text(o.message, style = Type.subheadline, color = p.secondaryLabel)
                }
            }

            o.overall?.let { overall ->
                SectionHeader("Quality")
                GroupedSection(listOf<@Composable () -> Unit>({ QualitySummaryRow(overall, o.issues, blocking = !o.succeeded) }) + o.metrics.map { (name, v) -> @Composable { MetricRow(name, v) } })
            }
            if (o.side != null || o.output != null) {
                SectionHeader("Document")
                GroupedSection(buildList {
                    o.side?.let { add { LabeledRow("Side", it) } }
                    o.confidence?.let { add { LabeledRow("Confidence", "${(it * 100).toInt()}%") } }
                    o.output?.let { add { LabeledRow("Image", it) } }
                })
            }
            Spacer(Modifier.height(22.dp))
            if (o.timings.isNotEmpty()) {
                var expanded by remember { mutableStateOf(false) }
                GroupedSection(buildList {
                    add { DisclosureRow("Technical details", expanded) { expanded = !expanded } }
                    if (expanded) o.timings.forEach { (name, ms) -> add { LabeledRow(name, "$ms ms") } }
                })
            }
            PrivacyFooter()
            Spacer(Modifier.height(120.dp))
        }

        // Bottom bar with the primary action.
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(p.groupedBackground.copy(alpha = 0f), p.groupedBackground, p.groupedBackground)))
                .navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp),
        ) { PrimaryButton(if (o.succeeded) "Scan Again" else "Try Again", onDone, Modifier.fillMaxWidth()) }
    }
}

// endregion

package com.mylo.vision.sample

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.mylo.vision.a4.api.A4ContractScanner
import com.mylo.vision.a4.api.A4ContractScannerConfig
import com.mylo.vision.a4.api.A4ScannerEvent
import com.mylo.vision.a4.model.DocumentOutputMode
import com.mylo.vision.a4.model.ScannedContract
import com.mylo.vision.a4.pdf.PdfDestination
import com.mylo.vision.a4.pdf.PdfExportConfig
import com.mylo.vision.a4.storage.PageStorage
import com.mylo.vision.a4.storage.cacheDirectory
import com.mylo.vision.a4.ui.A4ContractScannerView
import com.mylo.vision.a4.ui.decodeImageBitmap
import com.mylo.vision.opencv.OpenCvVisionBackend
import kotlinx.coroutines.launch
import java.io.File

/**
 * A4 contract scanner demo, shown by [MainActivity] in "A4 contract" mode. It has its own screens
 * (the ID scanner UI is not reused): choose an output mode, scan any number of pages, review,
 * finish, export a PDF locally and share it (testing only).
 *
 * @param granted camera permission state, owned by [MainActivity].
 * @param onScanningChange true while the full-screen camera/review flow is open (the host hides its mode switch).
 */
@Composable
internal fun ContractScannerScreen(granted: Boolean, onRequestPermission: () -> Unit, onScanningChange: (Boolean) -> Unit) {
    var mode by remember { mutableStateOf(DocumentOutputMode.COLOR) }
    var showStats by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var contract by remember { mutableStateOf<ScannedContract?>(null) }
    LaunchedEffect(scanning, contract) { onScanningChange(scanning || contract != null) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when {
            contract != null -> ContractResult(contract!!, onNew = { contract!!.release(); contract = null })
            scanning && granted -> ScanWithStats(mode, showStats, onDone = { contract = it; scanning = false }, onCancel = { scanning = false })
            // Dark, like the camera it opens (and legible behind the host's camera-style mode switch).
            else -> androidx.compose.runtime.CompositionLocalProvider(LocalPalette provides DarkPalette) { EmptyState(
                Glyph.VIEWFINDER, "Contract documents",
                "Scan the KYC form, the contract (pages 1–2, then 3–4) and the promissory note. Each document is recognised and checked automatically.",
            ) {
                val modes = DocumentOutputMode.entries
                SegmentedControl(listOf("Color", "Grayscale", "Document"), modes.indexOf(mode), { mode = modes[it] }, Modifier.width(300.dp))
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Performance overlay", color = LocalPalette.current.secondaryLabel, fontSize = 15.sp)
                    Spacer(Modifier.width(10.dp))
                    Switch(checked = showStats, onCheckedChange = { showStats = it })
                }
                Spacer(Modifier.height(18.dp))
                if (granted) PrimaryButton("Start Scanning", { scanning = true }, Modifier.width(280.dp), glyph = Glyph.CAMERA)
                else PrimaryButton("Allow Camera", onRequestPermission, Modifier.width(280.dp))
            } }
        }
    }
}

@Composable
private fun ScanWithStats(mode: DocumentOutputMode, showStats: Boolean, onDone: (ScannedContract) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scanner = remember(mode) {
        A4ContractScanner.create(
            A4ContractScannerConfig(outputMode = mode, storage = PageStorage.cacheDirectory(context)),
            scope, OpenCvVisionBackend.orFallback(),
        )
    }
    DisposableEffect(scanner) { onDispose { scanner.close() } }
    var lastPageMs by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(scanner) {
        scanner.events.collect { e -> if (e is A4ScannerEvent.PageCaptured) lastPageMs = e.timings.let { t -> "page: total ${t.totalMs.toInt()} ms (decode ${t.decodeMs.toInt()}, crop ${t.cropMs.toInt()}, enhance ${t.enhanceMs.toInt()}, encode ${t.encodeMs.toInt()})" } }
    }
    Box(Modifier.fillMaxSize()) {
        // Emulator demo: photos in the app's files/contract-demo folder play as the camera (tap to switch photo).
        val demoPhotos = remember {
            context.getExternalFilesDir("contract-demo")?.listFiles()
                ?.filter { it.extension.lowercase() in setOf("png", "jpg", "jpeg") }?.sortedBy { it.name }
                ?.map { it.readBytes() }?.takeIf { it.isNotEmpty() }
        }
        A4ContractScannerView(
            scanner = scanner, onContractCompleted = onDone, onCancel = onCancel, modifier = Modifier.fillMaxSize(),
            cameraOptions = com.mylo.vision.a4.ui.A4CameraOptions(simulatedPhotos = demoPhotos),
        )
        if (showStats) {
            val stats by scanner.frameStats.collectAsState()
            val status by scanner.status.collectAsState()
            Column(Modifier.statusBarsPadding().padding(top = 56.dp, start = 8.dp).background(Color(0x99000000)).padding(6.dp)) {
                Text("${status.state} / ${status.hint}", color = Color.White, fontSize = 11.sp)
                stats?.let { s ->
                    Text("analysis %.1f ms (avg %.1f) @ %dx%d, %.1f fps, dropped %d".format(s.lastFrameMs, s.averageFrameMs, s.analysisWidth, s.analysisHeight, s.analysedFps, s.framesDropped), color = Color.White, fontSize = 11.sp)
                }
                scanner.detection.collectAsState().value?.let { d ->
                    Text("conf %.2f aspect %.3f q %.2f %s".format(d.confidence, d.estimatedAspectRatio, d.quality?.overallScore ?: 0f, d.quality?.issues ?: ""), color = Color.White, fontSize = 11.sp)
                }
                lastPageMs?.let { Text(it, color = Color.White, fontSize = 11.sp) }
                val rt = Runtime.getRuntime()
                Text("heap ${(rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)} MB", color = Color.White, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun ContractResult(contract: ScannedContract, onNew: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Contract: ${contract.pageCount} page(s)", color = Color.White, fontSize = 20.sp)
        Spacer(Modifier.height(12.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().height(200.dp)) {
            itemsIndexed(contract.pages) { i, p ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    decodeImageBitmap(p.thumbnail, 360)?.let { Image(it, "Page ${i + 1}", contentScale = ContentScale.Fit, modifier = Modifier.size(140.dp, 180.dp)) }
                    Text("${i + 1}: ${p.documentType ?: "unrecognised"}", color = Color.White, fontSize = 12.sp)
                    Text("${p.width}x${p.height} ${p.outputMode.name.lowercase()}", color = Color.LightGray, fontSize = 11.sp)
                }
            }
        }
        contract.pages.forEachIndexed { i, p ->
            val q = p.quality
            Text("Page ${i + 1}: q %.2f (sharp %.2f bright %.2f contrast %.2f glare %.2f shadow %.2f) type=${p.documentType ?: "?"} (%.2f${if (p.autoRotatedDegrees != 0) ", turned ${p.autoRotatedDegrees}°" else ""}) text=${p.textLines}%s".format(
                q.overallScore, q.sharpnessScore, q.brightnessScore, q.contrastScore, q.glareScore, q.shadowScore, p.documentTypeScore, if (p.isUncropped) " UNCROPPED" else "",
            ), color = Color.White, fontSize = 12.sp)
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = {
                scope.launch {
                    val dir = File(context.cacheDir, "contracts").apply { mkdirs() }
                    val file = File(dir, "contract.pdf")
                    val t0 = System.nanoTime()
                    val scanner = PdfExportHolder
                    val r = scanner.export(contract, PdfExportConfig(destination = PdfDestination.File(file.absolutePath)))
                    info = "PDF: ${r.pageCount} pages, ${r.byteCount / 1024} KB in ${(System.nanoTime() - t0) / 1_000_000} ms"
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                    val send = Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(send, "Share contract PDF (testing only)"))
                }
            }) { Text("Export PDF") }
            OutlinedButton(onClick = onNew) { Text("New contract") }
        }
        info?.let { Text(it, color = Color(0xFF80CBC4), fontSize = 13.sp) }
    }
}

/** PDF export off the main thread without needing a scanner instance. */
private object PdfExportHolder {
    private val exporter = com.mylo.vision.a4.pdf.PdfExporter()
    suspend fun export(contract: ScannedContract, config: PdfExportConfig) =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { exporter.export(contract.pages, config) }
}

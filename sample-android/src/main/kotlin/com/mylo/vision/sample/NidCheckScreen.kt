package com.mylo.vision.sample

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.mylo.vision.nid.NationalIdCameraView
import com.mylo.vision.nid.NationalIdCapture
import com.mylo.vision.nid.NationalIdCaptureOptions
import com.mylo.vision.nid.NationalIdSide
import com.mylo.vision.nid.rememberNationalIdCaptureController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/*
 * Local test bench for `vision-nid-capture` (the drop-in used by mylo-workspace's NID check screen).
 * Mirrors that screen: front → back → completed, a translucent top header the size of the app's
 * NationalIdPlaceHolder (so the hint pill placement is validated), state kept in a ViewModel like
 * NIDCheckViewModel, and portrait + landscape (rotation is unlocked while this mode is shown).
 */

internal enum class NidStep { FRONT, BACK, COMPLETED }

internal data class NidCheckState(
    val step: NidStep = NidStep.FRONT,
    val isCapturing: Boolean = false,
    val front: NationalIdCapture? = null,
    val back: NationalIdCapture? = null,
    val autoCapture: Boolean = true,
    val lastError: String? = null,
)

/** Stand-in for mylo-workspace's NIDCheckViewModel: survives rotation, same events. */
internal class NidCheckModel : ViewModel() {
    private val _state = MutableStateFlow(NidCheckState())
    val state: StateFlow<NidCheckState> get() = _state.asStateFlow()

    fun startCapture() = _state.update { it.copy(isCapturing = true, lastError = null) }
    fun captured(c: NationalIdCapture) = _state.update {
        if (c.side == NationalIdSide.FRONT) it.copy(isCapturing = false, front = c, step = NidStep.BACK)
        else it.copy(isCapturing = false, back = c, step = NidStep.COMPLETED)
    }
    fun failed(message: String) = _state.update { it.copy(isCapturing = false, lastError = message) }
    fun setAutoCapture(on: Boolean) = _state.update { it.copy(autoCapture = on) }
    fun retake() = _state.update { NidCheckState(autoCapture = it.autoCapture) }
}

@Composable
internal fun NidCheckScreen(granted: Boolean, onRequestPermission: () -> Unit) {
    val activity = LocalContext.current as ComponentActivity
    val model = ViewModelProvider(activity)[NidCheckModel::class.java]
    val state by model.state.collectAsState()
    val verify = rememberVerifyModel()
    if (!granted) {
        EmptyState(Glyph.CAMERA, "Camera access needed", "Allow the camera to test the NID check capture.") {
            PrimaryButton("Allow camera", onRequestPermission)
        }
        return
    }
    BackHandler(enabled = state.step != NidStep.FRONT) { verify.reset(); model.retake() }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val isPortrait = maxHeight > maxWidth // same rule as mylo-workspace's App.kt
        val controller = rememberNationalIdCaptureController()
        val side = if (state.step == NidStep.BACK) NationalIdSide.BACK else NationalIdSide.FRONT

        NationalIdCameraView(
            side = side,
            controller = controller,
            options = NationalIdCaptureOptions(autoCapture = state.autoCapture),
            active = state.step != NidStep.COMPLETED && !state.isCapturing,
            showDetectionOverlay = true,
            showHints = true,
            hintsPadding = PaddingValues(top = HEADER_HEIGHT + 12.dp),
            isPortrait = isPortrait,
            onCaptureStarted = { model.startCapture() },
            onCaptured = { model.captured(it) },
            onCaptureFailed = { model.failed(it.message) },
            onCameraError = { model.failed(it) },
        )

        Crossfade(state.step, animationSpec = tween(200), label = "nidStep") { step ->
            when (step) {
                NidStep.FRONT, NidStep.BACK -> CaptureChrome(
                    title = if (step == NidStep.FRONT) "Scan the front of the ID" else "Now scan the back",
                    state = state,
                    isPortrait = isPortrait,
                    onClose = { verify.reset(); model.retake() },
                    onShutter = { controller.capture() },
                    onAutoCapture = model::setAutoCapture,
                )
                NidStep.COMPLETED -> CompletedReview(state, isPortrait, verify, onRetake = { verify.reset(); model.retake() })
            }
        }
    }
}

/** Matches NationalIdPlaceHolder's header: 2 × 24 dp padding around a 39 dp close icon. */
private val HEADER_HEIGHT = 87.dp

@Composable
private fun CaptureChrome(
    title: String,
    state: NidCheckState,
    isPortrait: Boolean,
    onClose: () -> Unit,
    onShutter: () -> Unit,
    onAutoCapture: (Boolean) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        // Translucent header, like the app's NationalIdPlaceHolder.
        Box(
            Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.5f)).statusBarsPadding()
                .height(HEADER_HEIGHT).padding(horizontal = 16.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            GlassIconButton(Glyph.CLOSE, onClick = onClose, contentDescription = "Start over")
            Text(
                if (isPortrait) "Portrait" else "Landscape",
                color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
        Spacer(Modifier.weight(1f))
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 64.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            state.lastError?.let {
                Text(it, color = Color(0xFFFF453A), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Thumb(state.front?.image, "Front")
                Shutter(enabled = !state.isCapturing, onClick = onShutter)
                Thumb(state.back?.image, "Back")
            }
            Spacer(Modifier.height(14.dp))
            Box(Modifier.glass(RoundedCornerShape(50)).padding(6.dp)) {
                SegmentedControl(listOf("Auto", "Manual"), if (state.autoCapture) 0 else 1, { onAutoCapture(it == 0) }, Modifier.width(180.dp))
            }
        }
    }
}

@Composable
private fun Shutter(enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(72.dp).border(4.dp, Color.White, CircleShape).padding(7.dp).clip(CircleShape)
            .background(if (enabled) Color.White else Color.White.copy(alpha = 0.35f))
            .clickable(enabled = enabled, onClick = onClick),
    )
}

@Composable
private fun Thumb(image: ImageBitmap?, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(width = 64.dp, height = 41.dp).clip(RoundedCornerShape(6.dp)).background(Color.White.copy(alpha = 0.12f))) {
            if (image != null) androidx.compose.foundation.Image(image, contentDescription = label, modifier = Modifier.fillMaxSize())
        }
        Text(label, color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

/** What the app uploads: both cropped sides, what the SDK reported about each, and the server's verdict. */
@Composable
private fun CompletedReview(state: NidCheckState, isPortrait: Boolean, verify: VerifyModel, onRetake: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Color(0xFF1C1C1E)).windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Capture complete", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(16.dp))
        val cards = listOf("Front" to state.front, "Back" to state.back)
        if (isPortrait) {
            cards.forEach { (label, c) -> CaptureCard(label, c, Modifier.widthIn(max = 520.dp)); Spacer(Modifier.height(16.dp)) }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                cards.forEach { (label, c) -> CaptureCard(label, c, Modifier.weight(1f)) }
            }
            Spacer(Modifier.height(16.dp))
        }
        VerifySection(verify, state.front?.bytes, state.back?.bytes, Modifier.widthIn(max = 520.dp))
        Spacer(Modifier.height(24.dp))
        PrimaryButton("Scan again", onRetake, Modifier.widthIn(max = 520.dp))
    }
}

@Composable
private fun CaptureCard(label: String, c: NationalIdCapture?, modifier: Modifier = Modifier) {
    Column(modifier) {
        SectionHeader(label)
        if (c != null) {
            CardPreview(c.image)
            Spacer(Modifier.height(8.dp))
            GroupedSection(listOf(
                { LabeledRow("Detected side", c.detectedSide.name.lowercase() + if (c.isWrongSide) " (wrong side)" else "") },
                { LabeledRow("Size", "${c.width}×${c.height} · ${c.bytes.size / 1024} KB") },
                { LabeledRow("Cropped", if (c.isCropped) "Yes" else "No (full photo)") },
                { LabeledRow("Mode", if (c.isAutomatic) "Auto-capture" else "Shutter") },
                { LabeledRow("Quality", c.quality?.let { "%.0f%%".format(it.overallScore * 100) } ?: "–") },
            ))
        }
    }
}

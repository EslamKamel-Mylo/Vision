package com.mylo.vision.sample.nid

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider
import com.mylo.vision.nid.NationalIdCameraView
import com.mylo.vision.nid.NationalIdCaptureController
import com.mylo.vision.nid.NationalIdCaptureOptions
import com.mylo.vision.nid.NationalIdSide
import com.mylo.vision.nid.rememberNationalIdCaptureController
import com.mylo.vision.sample.EmptyState
import com.mylo.vision.sample.Glyph
import com.mylo.vision.sample.PrimaryButton

/*
 * Local test bench for `vision-nid-capture` (the drop-in used by mylo-workspace's NID check screen),
 * ending in verification: front → back → the ClariVision server checks both sides → result.
 * The capture screen is laid out in zones so nothing overlaps: top bar (progress), instruction, the
 * camera in its own rounded viewport (the SDK's frame, hints and flip badge stay inside it), and a
 * solid control dock. Landscape (tablets) puts the instruction and controls in a side panel.
 *
 *   NidCheckModel   flow state and the server round-trip
 *   NidReport       server result → verdict, identity, checklist, fields
 *   NidVerifyScreen verifying / result / could-not-verify
 *   NidComponents   the flow's design tokens and components
 */

@Composable
internal fun NidCheckScreen(granted: Boolean, onRequestPermission: () -> Unit) {
    val activity = LocalContext.current as ComponentActivity
    val model = ViewModelProvider(activity)[NidCheckModel::class.java]
    val state by model.state.collectAsState()
    if (!granted) {
        EmptyState(Glyph.CAMERA, "Camera access needed", "Allow the camera to scan and verify a national ID.") {
            PrimaryButton("Allow camera", onRequestPermission)
        }
        return
    }
    BackHandler(enabled = state.step != NidStep.FRONT) {
        if (state.isVerifying) model.cancelVerification() else model.restart()
    }

    val controller = rememberNationalIdCaptureController()
    AnimatedContent(
        targetState = state.step == NidStep.VERIFY,
        transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(200)) },
        label = "nidStep",
        modifier = Modifier.fillMaxSize().background(Nid.canvas),
    ) { verifying ->
        if (verifying) NidVerifyScreen(state, model) else CaptureScreen(state, model, controller)
    }
}

@Composable
private fun CaptureScreen(state: NidCheckState, model: NidCheckModel, controller: NationalIdCaptureController) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Nid.canvas).windowInsetsPadding(WindowInsets.safeDrawing)) {
        val isPortrait = maxHeight > maxWidth // camera orientation: same rule as mylo-workspace's App.kt
        // Side panel only when the screen is clearly wide; square-ish screens (foldables) stack.
        val sidePanel = maxWidth > maxHeight * 1.25f
        val camera = @Composable { modifier: Modifier -> CameraViewport(state, model, controller, isPortrait, modifier) }
        if (!sidePanel) {
            Column(Modifier.fillMaxSize()) {
                TopBar(state, model)
                Instruction(state, Modifier.padding(horizontal = 24.dp, vertical = 14.dp))
                camera(Modifier.weight(1f).padding(horizontal = 16.dp))
                ControlDock(
                    state, model, controller,
                    Modifier.align(Alignment.CenterHorizontally).widthIn(max = 520.dp).padding(top = 20.dp, bottom = MODE_TABS_CLEARANCE),
                )
            }
        } else {
            Row(
                Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = MODE_TABS_CLEARANCE),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                camera(Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.width(300.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    TopBar(state, model)
                    Spacer(Modifier.weight(1f))
                    Instruction(state)
                    Spacer(Modifier.height(32.dp))
                    ShutterButton(busy = state.isCapturing, onClick = { controller.capture() })
                    Spacer(Modifier.height(28.dp))
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        CapturedSides(state.front?.image, state.back?.image, state.step)
                        Spacer(Modifier.weight(1f))
                        CaptureModeToggle(state.autoCapture, model::setAutoCapture)
                    }
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun TopBar(state: NidCheckState, model: NidCheckModel) {
    Box(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
        if (state.front != null) CloseButton(model::restart, Modifier.align(Alignment.CenterStart))
        StepTrack(state.step, onGlass = false)
    }
}

@Composable
private fun Instruction(state: NidCheckState, modifier: Modifier = Modifier) {
    val front = state.step == NidStep.FRONT
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(if (front) "Scan the front" else "Now the back", style = Nid.title.copy(fontSize = 24.sp), textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text(
            state.lastError ?: when {
                !front -> "Turn the card over. Keep it flat and inside the frame."
                state.autoCapture -> "Hold the card inside the frame. It captures by itself."
                else -> "Line the card up inside the frame, then tap the shutter."
            },
            style = Nid.caption.copy(fontSize = 14.sp, color = if (state.lastError != null) Nid.red else Nid.secondary),
            textAlign = TextAlign.Center,
        )
    }
}

/** The SDK camera in its own rounded window, so its frame, hints and badges never meet the app's chrome. */
@Composable
private fun CameraViewport(
    state: NidCheckState,
    model: NidCheckModel,
    controller: NationalIdCaptureController,
    isPortrait: Boolean,
    modifier: Modifier,
) {
    val shape = RoundedCornerShape(28.dp)
    Box(modifier.fillMaxWidth().clip(shape).background(Color.Black).border(0.5.dp, Nid.hairline, shape)) {
        NationalIdCameraView(
            side = if (state.step == NidStep.BACK) NationalIdSide.BACK else NationalIdSide.FRONT,
            controller = controller,
            modifier = Modifier.fillMaxSize(),
            options = NationalIdCaptureOptions(autoCapture = state.autoCapture),
            active = !state.isCapturing,
            showDetectionOverlay = true,
            showHints = true,
            hintsPadding = PaddingValues(top = 14.dp),
            isPortrait = isPortrait,
            onCaptureStarted = { model.startCapture() },
            onCaptured = { model.captured(it) },
            onCaptureFailed = { model.failed(it.message) },
            onCameraError = { model.failed(it) },
        )
    }
}

/** Captured sides · shutter · auto/manual, on the solid canvas below the viewport. */
@Composable
private fun ControlDock(state: NidCheckState, model: NidCheckModel, controller: NationalIdCaptureController, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            CapturedSides(state.front?.image, state.back?.image, state.step)
        }
        ShutterButton(busy = state.isCapturing, onClick = { controller.capture() })
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            CaptureModeToggle(state.autoCapture, model::setAutoCapture)
        }
    }
}

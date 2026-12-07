package com.mylo.vision.sample.nid

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.clarivision.verify.VerifySide

/** The VERIFY step: verifying → result, or why it could not verify. */
@Composable
internal fun NidVerifyScreen(state: NidCheckState, model: NidCheckModel) {
    val v = state.verification
    Box(Modifier.fillMaxSize().background(Nid.canvas)) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = MODE_TABS_CLEARANCE),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            TopBar(state, onClose = model::restart)
            AnimatedContent(
                targetState = v.screenKey(),
                transitionSpec = { (fadeIn(tween(320)) + slideInVertically(tween(320)) { it / 12 }) togetherWith fadeOut(tween(160)) },
                label = "verifyPhase",
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
            ) { key ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    when (key) {
                        PhaseKey.RUNNING -> Verifying(state, (v as? Verification.Running)?.stage ?: VerifyStage.CONNECTING, model)
                        PhaseKey.READY -> Ready(state, model)
                        PhaseKey.FAILED -> CouldNotVerify(state, (v as? Verification.Failed)?.message.orEmpty(), model)
                        PhaseKey.RETAKE -> (v as? Verification.Retake)?.let { RetakeNeeded(state, it, model) }
                        PhaseKey.DONE -> (v as? Verification.Done)?.let { Result(state, it.report, model) }
                    }
                }
            }
        }
    }
}

private enum class PhaseKey { READY, RUNNING, RETAKE, FAILED, DONE }

private fun Verification.screenKey() = when (this) {
    Verification.Idle -> PhaseKey.READY
    is Verification.Running -> PhaseKey.RUNNING
    is Verification.Retake -> PhaseKey.RETAKE
    is Verification.Failed -> PhaseKey.FAILED
    is Verification.Done -> PhaseKey.DONE
}

@Composable
private fun TopBar(state: NidCheckState, onClose: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(60.dp), contentAlignment = Alignment.Center) {
        CloseButton(onClose, Modifier.align(Alignment.CenterStart))
        StepTrack(NidStep.VERIFY, onGlass = false)
        (state.verification as? Verification.Done)?.let {
            Text("#${it.report.sessionId.take(6)}", style = Nid.caption.copy(fontFamily = FontFamily.Monospace, color = Nid.tertiary), modifier = Modifier.align(Alignment.CenterEnd))
        }
    }
}

@Composable
private fun ColumnScope.Hero(title: String, message: String? = null) {
    Text(title, style = Nid.title, textAlign = TextAlign.Center)
    if (message.isNullOrBlank()) return
    Spacer(Modifier.height(8.dp))
    Text(message, style = Nid.body.copy(color = Nid.secondary), textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 12.dp))
}

@Composable
private fun Verifying(state: NidCheckState, stage: VerifyStage, model: NidCheckModel) {
    Spacer(Modifier.height(24.dp))
    ScanningCards(state.front?.image, state.back?.image, scanning = true, tint = Nid.blue, modifier = Modifier.padding(horizontal = 8.dp))
    Spacer(Modifier.height(32.dp))
    Column(horizontalAlignment = Alignment.CenterHorizontally) { Hero("Verifying identity") }
    Spacer(Modifier.height(24.dp))
    NidPanel(null) { StageTimeline(stage, Modifier.padding(vertical = 12.dp)) }
    Spacer(Modifier.height(10.dp))
    Text(state.serverUrl.hostLabel(), style = Nid.caption.copy(fontFamily = FontFamily.Monospace, color = Nid.tertiary))
    Spacer(Modifier.height(20.dp))
    NidTextButton("Cancel", model::cancelVerification)
}

/** Back from a cancel: both sides captured, nothing sent yet. */
@Composable
private fun Ready(state: NidCheckState, model: NidCheckModel) {
    Spacer(Modifier.height(24.dp))
    ScanningCards(state.front?.image, state.back?.image, scanning = false, tint = Nid.blue, modifier = Modifier.padding(horizontal = 8.dp))
    Spacer(Modifier.height(32.dp))
    Column(horizontalAlignment = Alignment.CenterHorizontally) { Hero("Ready to verify", "Both sides are sent only to this server.") }
    Spacer(Modifier.height(24.dp))
    NidPanel("Connection") { ServerRow(state.serverUrl, model::setServerUrl, enabled = true) }
    Spacer(Modifier.height(24.dp))
    NidPrimaryButton("Verify identity", model::verify)
    Spacer(Modifier.height(10.dp))
    NidTextButton("Retake the back", model::retakeBack)
}

/** The server could not use a photo (blurred, glare, cropped, wrong side...): take it again, same session. */
@Composable
private fun RetakeNeeded(state: NidCheckState, retake: Verification.Retake, model: NidCheckModel) {
    val which = when (retake.sides.singleOrNull()) {
        VerifySide.FRONT -> "the front"
        VerifySide.BACK -> "the back"
        null -> "both sides"
    }
    Spacer(Modifier.height(24.dp))
    ScanningCards(state.front?.image, state.back?.image, scanning = false, tint = Nid.orange, modifier = Modifier.padding(horizontal = 8.dp))
    Spacer(Modifier.height(32.dp))
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Hero("Retake $which", "${retake.message}. Hold the card flat, fill the frame, and avoid reflections.")
    }
    Spacer(Modifier.height(12.dp))
    val attempts = if (retake.attemptsLeft == 1) "1 attempt left" else "${retake.attemptsLeft} attempts left"
    Text(attempts, style = Nid.caption.copy(color = Nid.tertiary))
    Spacer(Modifier.height(24.dp))
    NidPrimaryButton("Retake $which", model::startRetake)
    Spacer(Modifier.height(10.dp))
    NidTextButton("Start over", model::restart)
}

@Composable
private fun CouldNotVerify(state: NidCheckState, message: String, model: NidCheckModel) {
    Spacer(Modifier.height(24.dp))
    VerdictBadge(null)
    Spacer(Modifier.height(20.dp))
    Column(horizontalAlignment = Alignment.CenterHorizontally) { Hero("Couldn’t verify", message) }
    Spacer(Modifier.height(24.dp))
    NidPanel("Connection") { ServerRow(state.serverUrl, model::setServerUrl, enabled = true) }
    Text(
        "Use the server computer’s Wi-Fi address, with the phone on the same network. The emulator reaches the computer at 10.0.2.2.",
        style = Nid.caption.copy(color = Nid.tertiary), modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp),
    )
    Spacer(Modifier.height(24.dp))
    NidPrimaryButton("Try again", model::verify)
    Spacer(Modifier.height(10.dp))
    NidSecondaryButton("Retake the back", model::retakeBack)
}

@Composable
private fun Result(state: NidCheckState, report: NidReport, model: NidCheckModel) {
    Spacer(Modifier.height(16.dp))
    VerdictBadge(report.verdict)
    Spacer(Modifier.height(16.dp))
    Column(horizontalAlignment = Alignment.CenterHorizontally) { Hero(report.headline, report.message) }
    Spacer(Modifier.height(24.dp))

    if (report.verdict != Verdict.REJECTED) {
        IdentityCard(report)
        Spacer(Modifier.height(24.dp))
    }

    if (report.checks.isNotEmpty()) {
        NidPanel("Checks") {
            report.checks.forEachIndexed { i, check -> if (i > 0) PanelDivider(); CheckRow(check) }
        }
        Spacer(Modifier.height(24.dp))
    }

    VerifySide.entries.forEach { side ->
        val fields = report.fields.filter { it.side == side }
        if (fields.isNotEmpty()) {
            NidPanel(if (side == VerifySide.FRONT) "Read from the front" else "Read from the back") {
                fields.forEachIndexed { i, f -> if (i > 0) PanelDivider(); FieldRow(f) }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (report.verdict != Verdict.REJECTED && report.fields.isEmpty()) {
        Text("This server checks the card but does not read its text yet.", style = Nid.caption.copy(color = Nid.tertiary), textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
    }

    NidPanel("Captured") {
        CapturedPair(state.front?.image, state.front?.quality?.overallScore, state.back?.image, state.back?.quality?.overallScore)
    }
    Spacer(Modifier.height(32.dp))

    NidPrimaryButton(if (report.verdict == Verdict.VERIFIED) "Scan another ID" else "Start over", model::restart)
    Spacer(Modifier.height(10.dp))
    NidTextButton("Verify again", model::verify)
    Spacer(Modifier.height(24.dp))
}

private fun String.hostLabel() = trim().removePrefix("http://").removePrefix("https://").trimEnd('/')

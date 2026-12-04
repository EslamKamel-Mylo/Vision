package com.mylo.vision.sample

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.clarivision.verify.ClariVisionVerifyClient
import com.clarivision.verify.VerificationResult
import com.clarivision.verify.VerificationStatus
import com.clarivision.verify.VerifiedField
import com.clarivision.verify.VerifyException
import com.clarivision.verify.VerifySide
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/*
 * Sends both captured sides to a ClariVision verification server (clarivision-server) and shows what
 * it read. The server URL defaults to BuildConfig.VERIFY_BASE_URL (the host machine as seen from the
 * emulator, http://10.0.2.2:8000; override with -Pclarivision.server.url=...) and can be edited here,
 * e.g. to the Mac's Wi-Fi address when testing on a phone.
 */

internal sealed interface VerifyPhase {
    data object Idle : VerifyPhase
    data class Running(val status: VerificationStatus?) : VerifyPhase
    data class Finished(val result: VerificationResult) : VerifyPhase
    data class Error(val message: String) : VerifyPhase
}

internal data class VerifyState(val baseUrl: String = BuildConfig.VERIFY_BASE_URL, val phase: VerifyPhase = VerifyPhase.Idle)

internal class VerifyModel : ViewModel() {
    private val _state = MutableStateFlow(VerifyState())
    val state: StateFlow<VerifyState> get() = _state.asStateFlow()
    private var job: Job? = null

    fun setBaseUrl(url: String) = _state.update { it.copy(baseUrl = url) }

    fun verify(front: ByteArray, back: ByteArray) {
        job?.cancel()
        val url = state.value.baseUrl.trim()
        _state.update { it.copy(phase = VerifyPhase.Running(null)) }
        job = viewModelScope.launch {
            val phase = try {
                ClariVisionVerifyClient(url).use { client ->
                    VerifyPhase.Finished(client.verify(front, back) { s -> _state.update { it.copy(phase = VerifyPhase.Running(s)) } })
                }
            } catch (e: VerifyException.Timeout) {
                VerifyPhase.Error("The server is still processing. Is its worker running?")
            } catch (e: VerifyException) {
                VerifyPhase.Error(e.message ?: "Verification failed")
            } catch (e: IllegalArgumentException) {
                VerifyPhase.Error("Invalid server address: $url")
            }
            _state.update { it.copy(phase = phase) }
        }
    }

    fun reset() {
        job?.cancel()
        _state.update { it.copy(phase = VerifyPhase.Idle) }
    }
}

@Composable
internal fun rememberVerifyModel(): VerifyModel {
    val activity = LocalContext.current as ComponentActivity
    return ViewModelProvider(activity)[VerifyModel::class.java]
}

/** "Server Verification" block of the completed NID check: server address, action, status, fields. */
@Composable
internal fun VerifySection(model: VerifyModel, front: ByteArray?, back: ByteArray?, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val state by model.state.collectAsState()
    val phase = state.phase
    val running = phase is VerifyPhase.Running

    Column(modifier) {
        SectionHeader("Server Verification")
        GroupedSection(listOf {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Server", style = Type.body, color = p.label)
                Spacer(Modifier.width(16.dp))
                BasicTextField(
                    value = state.baseUrl,
                    onValueChange = model::setBaseUrl,
                    enabled = !running,
                    singleLine = true,
                    textStyle = Type.body.copy(color = p.secondaryLabel, textAlign = TextAlign.End),
                    cursorBrush = SolidColor(p.blue),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done, autoCorrectEnabled = false),
                    modifier = Modifier.weight(1f),
                )
            }
        })
        SectionFooter("Both sides are uploaded to this server only. Use your own ClariVision server; the emulator reaches the host at 10.0.2.2.")
        Spacer(Modifier.height(16.dp))

        when (phase) {
            VerifyPhase.Idle -> PrimaryButton(
                "Verify with Server", { if (front != null && back != null) model.verify(front, back) },
                Modifier.padding(horizontal = 16.dp).fillMaxWidth(), enabled = front != null && back != null,
            )
            is VerifyPhase.Running -> GroupedSection(listOf {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = p.secondaryLabel, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(phase.status.progressText(), style = Type.body, color = p.label)
                }
            })
            is VerifyPhase.Error -> {
                GroupedSection(listOf { StatusRow(Glyph.WARNING, p.orange, "Could not verify", phase.message) })
                Spacer(Modifier.height(16.dp))
                PrimaryButton("Try Again", { if (front != null && back != null) model.verify(front, back) }, Modifier.padding(horizontal = 16.dp).fillMaxWidth())
            }
            is VerifyPhase.Finished -> VerificationDetails(phase.result, onAgain = model::reset)
        }
    }
}

@Composable
private fun VerificationDetails(r: VerificationResult, onAgain: () -> Unit) {
    val p = LocalPalette.current
    val done = r.status == VerificationStatus.DONE
    GroupedSection(buildList {
        add {
            when {
                !done -> StatusRow(Glyph.WARNING, p.red, "Not verified", r.error?.let { e -> e.message + (e.side?.let { " (${it.wire})" } ?: "") } ?: "The server could not process the card.")
                r.needsReview -> StatusRow(Glyph.WARNING, p.orange, "Needs review", "Some fields need a person to check them.")
                else -> StatusRow(Glyph.CHECK_SEAL, p.green, "Verified", "All fields read with high confidence.")
            }
        }
        add { LabeledRow("Session", r.id.take(8)) }
    })

    if (done) {
        VerifySide.entries.forEach { side ->
            val s = r.side(side) ?: return@forEach
            SectionHeader(if (side == VerifySide.FRONT) "Front" else "Back")
            GroupedSection(buildList {
                add { LabeledRow("Recognised as", s.detectedSide ?: "–") }
                s.confidence?.let { c -> add { LabeledRow("Card confidence", "${(c * 100).toInt()}%") } }
                if (s.flipped) add { LabeledRow("Orientation", "Turned upright") }
                s.fields.values.forEach { f -> add { FieldRow(f) } }
            })
            if (s.fields.isEmpty()) SectionFooter("This server does not read text fields yet.")
        }
        r.crossChecks?.takeIf { it.isNotEmpty() }?.let { checks ->
            SectionHeader("Cross Checks")
            GroupedSection(checks.entries.map { (name, value) -> @Composable { LabeledRow(name.fieldLabel(), value.toString().take(40)) } })
        }
    }
    Spacer(Modifier.height(16.dp))
    PrimaryButton("Verify Again", onAgain, Modifier.padding(horizontal = 16.dp).fillMaxWidth())
}

@Composable
private fun StatusRow(glyph: Glyph, tint: Color, title: String, message: String) {
    val p = LocalPalette.current
    Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        GlyphIcon(glyph, tint, 26.dp)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, style = Type.headline, color = p.label)
            Text(message, style = Type.subheadline, color = p.secondaryLabel)
        }
    }
}

/** Name and value on the left, a confidence / review badge on the right. */
@Composable
private fun FieldRow(f: VerifiedField) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(f.name.fieldLabel(), style = Type.subheadline, color = p.secondaryLabel)
            Text(f.value ?: "Unreadable", style = Type.body, color = if (f.value == null) p.secondaryLabel else p.label)
        }
        Spacer(Modifier.width(12.dp))
        val (text, tint) = when {
            f.valid == false -> "Invalid" to p.red
            f.needsReview -> "Review" to p.orange
            else -> "${(f.confidence * 100).toInt()}%" to p.green
        }
        Text(
            text, style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = tint,
            modifier = Modifier.clip(RoundedCornerShape(50)).background(tint.copy(alpha = 0.15f)).padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

private fun VerificationStatus?.progressText() = when (this) {
    null -> "Creating session…"
    VerificationStatus.AWAITING_IMAGES -> "Uploading front and back…"
    VerificationStatus.PROCESSING -> "Reading the card…"
    else -> "Finishing…"
}

private val FIELD_LABELS = mapOf(
    "national_id" to "National ID", "name" to "Name", "address" to "Address", "issue_date" to "Issue date",
    "expiry_date" to "Expiry date", "job" to "Job", "gender" to "Gender", "religion" to "Religion",
    "marital_status" to "Marital status",
)

private fun String.fieldLabel() = FIELD_LABELS[this] ?: replace('_', ' ').replaceFirstChar { it.uppercase() }

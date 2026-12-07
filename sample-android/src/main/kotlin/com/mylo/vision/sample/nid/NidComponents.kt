package com.mylo.vision.sample.nid

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clarivision.verify.EgyptianNationalId
import com.mylo.vision.sample.glass

// region Tokens

/** The NID check's own dark look: near-black canvas, raised surfaces, hairlines, one tint per verdict. */
internal object Nid {
    val canvas = Color(0xFF0A0A0C)
    val surface = Color(0xFF16161A)
    val surfaceRaised = Color(0xFF222227)
    val hairline = Color(0x17FFFFFF)
    val label = Color.White
    val secondary = Color(0x99EBEBF5)
    val tertiary = Color(0x4DEBEBF5)
    val green = Color(0xFF30D158)
    val orange = Color(0xFFFF9F0A)
    val red = Color(0xFFFF453A)
    val blue = Color(0xFF0A84FF)

    val title = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp, color = label)
    val headline = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp, color = label)
    val body = TextStyle(fontSize = 16.sp, letterSpacing = (-0.3).sp, color = label)
    val caption = TextStyle(fontSize = 13.sp, letterSpacing = (-0.1).sp, color = secondary)
    val sectionTitle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = secondary)
    val mono = TextStyle(fontSize = 19.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium, letterSpacing = 1.2.sp, color = label)
}

internal val Verdict?.tint: Color
    get() = when (this) {
        Verdict.VERIFIED -> Nid.green
        Verdict.REVIEW -> Nid.orange
        Verdict.REJECTED -> Nid.red
        null -> Nid.orange // could not verify (network, server)
    }

// endregion

// region Marks (check / cross / alert / dash, drawn so they scale cleanly)

internal enum class Mark { CHECK, CROSS, ALERT, DASH }

private fun DrawScope.drawMark(mark: Mark, color: Color) {
    val w = size.width
    val stroke = Stroke(w * 0.13f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun path(vararg pts: Pair<Float, Float>) = Path().apply { pts.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * w, y * w) else lineTo(x * w, y * w) } }
    when (mark) {
        Mark.CHECK -> drawPath(path(0.2f to 0.53f, 0.42f to 0.74f, 0.8f to 0.3f), color, style = stroke)
        Mark.CROSS -> {
            drawPath(path(0.26f to 0.26f, 0.74f to 0.74f), color, style = stroke)
            drawPath(path(0.74f to 0.26f, 0.26f to 0.74f), color, style = stroke)
        }
        Mark.ALERT -> {
            drawPath(path(0.5f to 0.2f, 0.5f to 0.58f), color, style = stroke)
            drawCircle(color, w * 0.085f, Offset(0.5f * w, 0.8f * w))
        }
        Mark.DASH -> drawPath(path(0.28f to 0.5f, 0.72f to 0.5f), color, style = stroke)
    }
}

@Composable
internal fun MarkIcon(mark: Mark, tint: Color, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { drawMark(mark, tint) }
}

/** Tinted disc with a mark: the checklist's status dot. */
@Composable
internal fun MarkDot(passed: Boolean?, size: Dp = 26.dp) {
    val (mark, tint) = when (passed) { true -> Mark.CHECK to Nid.green; false -> Mark.ALERT to Nid.orange; null -> Mark.DASH to Nid.tertiary }
    Box(Modifier.size(size).clip(CircleShape).background(tint.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
        MarkIcon(mark, tint, size * 0.58f)
    }
}

// endregion

// region Capture chrome

/** The sample's mode tabs float over the bottom of the screen; content keeps clear of them. */
internal val MODE_TABS_CLEARANCE = 64.dp

/** Front · Back · Verify; the current step is a white capsule, done steps are ticked. */
@Composable
internal fun StepTrack(current: NidStep, modifier: Modifier = Modifier, onGlass: Boolean = true) {
    val shape = RoundedCornerShape(50)
    val container = if (onGlass) modifier.glass(shape) else modifier.clip(shape).background(Nid.surface).border(0.5.dp, Nid.hairline, shape)
    Row(container.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        NidStep.entries.forEach { step ->
            val active = step == current
            val done = step.ordinal < current.ordinal
            val bg by animateColorAsState(if (active) Color.White else Color.Transparent, label = "stepBg")
            val fg by animateColorAsState(if (active) Color.Black else if (done) Color.White else Color.White.copy(alpha = 0.5f), label = "stepFg")
            Row(Modifier.clip(shape).background(bg).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (done) { MarkIcon(Mark.CHECK, Nid.green, 12.dp); Spacer(Modifier.width(5.dp)) }
                Text(step.label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
internal fun CloseButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.size(38.dp).clip(CircleShape).background(Nid.surfaceRaised).clickable(onClickLabel = "Start over", onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { MarkIcon(Mark.CROSS, Nid.label, 18.dp) }
}

/** Both sides as small cards: captured ones show the crop with a tick, the current one is outlined. */
@Composable
internal fun CapturedSides(front: ImageBitmap?, back: ImageBitmap?, step: NidStep) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MiniSide(front, "Front", current = step == NidStep.FRONT)
        MiniSide(back, "Back", current = step == NidStep.BACK)
    }
}

@Composable
private fun MiniSide(image: ImageBitmap?, label: String, current: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        val shape = RoundedCornerShape(7.dp)
        Box(
            Modifier.size(width = 46.dp, height = 30.dp).clip(shape).background(Nid.surfaceRaised)
                .border(if (current) 1.5.dp else 0.5.dp, if (current) Color.White else Nid.hairline, shape),
            contentAlignment = Alignment.Center,
        ) {
            if (image != null) {
                Image(image, contentDescription = "$label captured", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
                Box(Modifier.size(16.dp).clip(CircleShape).background(Nid.green), contentAlignment = Alignment.Center) { MarkIcon(Mark.CHECK, Color.White, 10.dp) }
            }
        }
        Text(label, color = if (current) Nid.label else Nid.secondary, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 5.dp))
    }
}

/** Auto / manual capture as one tappable capsule; the dot is green while auto-capture is on. */
@Composable
internal fun CaptureModeToggle(auto: Boolean, onChange: (Boolean) -> Unit) {
    val dot by animateColorAsState(if (auto) Nid.green else Nid.tertiary, label = "modeDot")
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(Nid.surfaceRaised).border(0.5.dp, Nid.hairline, RoundedCornerShape(50))
                .clickable(onClickLabel = if (auto) "Switch to manual capture" else "Switch to auto capture") { onChange(!auto) }
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(7.dp))
            Text(if (auto) "Auto" else "Manual", color = Nid.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        Text("Capture", color = Nid.secondary, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 5.dp))
    }
}

private val NidStep.label get() = when (this) { NidStep.FRONT -> "Front"; NidStep.BACK -> "Back"; NidStep.VERIFY -> "Verify" }

/** Ring shutter; the inner disc shrinks while a capture is in flight. */
@Composable
internal fun ShutterButton(busy: Boolean, onClick: () -> Unit) {
    val inner by animateFloatAsState(if (busy) 0.62f else 1f, spring(dampingRatio = 0.6f), label = "shutter")
    Box(
        Modifier.size(76.dp).border(3.5.dp, Color.White, CircleShape).padding(7.dp)
            .clip(CircleShape).clickable(enabled = !busy, onClickLabel = "Capture", onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxSize().graphicsLayer { scaleX = inner; scaleY = inner }.clip(CircleShape).background(Color.White.copy(alpha = if (busy) 0.5f else 1f)))
    }
}

// endregion

// region Verifying

/** Both sides laid like real cards; a thin line sweeps the front while the server reads it. */
@Composable
internal fun ScanningCards(front: ImageBitmap?, back: ImageBitmap?, scanning: Boolean, tint: Color, modifier: Modifier = Modifier) {
    val beam by rememberInfiniteTransition(label = "beam").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Reverse), label = "beamY",
    )
    val shape = RoundedCornerShape(16.dp)
    Box(modifier.fillMaxWidth().aspectRatio(1.75f), contentAlignment = Alignment.Center) {
        if (back != null) {
            Image(
                back, contentDescription = "Back of the ID", contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth(0.68f).aspectRatio(1.585f)
                    .graphicsLayer { rotationZ = -6f; translationX = -24.dp.toPx(); translationY = -12.dp.toPx(); alpha = 0.6f }
                    .clip(shape),
            )
        }
        if (front != null) {
            Image(
                front, contentDescription = "Front of the ID", contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth(0.74f).aspectRatio(1.585f)
                    .graphicsLayer { rotationZ = 3f; translationX = 16.dp.toPx(); translationY = 8.dp.toPx() }
                    .clip(shape)
                    .drawWithContent {
                        drawContent()
                        if (scanning) {
                            val y = size.height * beam
                            drawLine(tint, Offset(0f, y), Offset(size.width, y), 2.dp.toPx())
                        }
                    }
                    .border(0.5.dp, Color.White.copy(alpha = 0.2f), shape),
            )
        }
    }
}

/** The three server stages: done ones ticked, the current one spinning, the rest waiting. */
@Composable
internal fun StageTimeline(current: VerifyStage, modifier: Modifier = Modifier) {
    Column(modifier) {
        VerifyStage.entries.forEachIndexed { i, stage ->
            val done = i < current.ordinal
            val active = i == current.ordinal
            Row(Modifier.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    when {
                        done -> Box(Modifier.fillMaxSize().clip(CircleShape).background(Nid.green), contentAlignment = Alignment.Center) { MarkIcon(Mark.CHECK, Color.White, 14.dp) }
                        active -> CircularProgressIndicator(color = Nid.label, strokeWidth = 2.dp, trackColor = Nid.hairline, modifier = Modifier.size(20.dp))
                        else -> Box(Modifier.size(10.dp).clip(CircleShape).background(Nid.tertiary))
                    }
                }
                Spacer(Modifier.width(12.dp))
                Text(stage.title, style = Nid.body.copy(color = if (done || active) Nid.label else Nid.tertiary, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal))
            }
            if (i < VerifyStage.entries.lastIndex) {
                Box(Modifier.padding(start = 11.5.dp).width(1.dp).height(10.dp).background(if (done) Nid.green.copy(alpha = 0.6f) else Nid.hairline))
            }
        }
    }
}

// endregion

// region Result

/** The verdict mark on a soft disc in the verdict colour. */
@Composable
internal fun VerdictBadge(verdict: Verdict?, modifier: Modifier = Modifier, size: Dp = 72.dp) {
    val tint = verdict.tint
    val mark = when (verdict) { Verdict.VERIFIED -> Mark.CHECK; Verdict.REJECTED -> Mark.CROSS; else -> Mark.ALERT }
    Box(modifier.size(size).clip(CircleShape).background(tint.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
        MarkIcon(mark, tint, size * 0.4f)
    }
}

/** Small capsule label in a tint (verdict chip, field flags). */
@Composable
internal fun TintChip(text: String, tint: Color, modifier: Modifier = Modifier) {
    Text(
        text, color = tint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        modifier = modifier.clip(RoundedCornerShape(50)).background(tint.copy(alpha = 0.16f)).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** The holder at a glance: name, the ID number in its groups, and what the number encodes. */
@Composable
internal fun IdentityCard(report: NidReport, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(24.dp)
    Column(modifier.fillMaxWidth().clip(shape).background(Nid.surface).border(0.5.dp, Nid.hairline, shape).padding(20.dp)) {
        Text(report.holderName ?: "Name not read", style = Nid.headline.copy(fontSize = 22.sp, color = if (report.holderName == null) Nid.secondary else Nid.label))
        Spacer(Modifier.height(4.dp))
        val id = report.nationalId
        Text(id?.formatted ?: report.rawNationalId ?: "ID number not read", style = if (id != null || report.rawNationalId != null) Nid.mono else Nid.body.copy(color = Nid.secondary))
        if (id != null) {
            Spacer(Modifier.height(16.dp))
            PanelDivider()
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth()) {
                Fact("Born", id.birthDateText(), Modifier.weight(1.3f))
                Fact("Age", report.age?.toString() ?: "–", Modifier.weight(0.7f))
                Fact("Sex", if (id.isMale) "Male" else "Female", Modifier.weight(0.9f))
                Fact("Region", id.governorate ?: "Code ${id.governorateCode}", Modifier.weight(1.2f))
            }
        }
    }
}

@Composable
private fun Fact(label: String, value: String, modifier: Modifier) {
    Column(modifier.padding(end = 8.dp)) {
        Text(label, style = Nid.caption)
        Spacer(Modifier.height(4.dp))
        Text(value, style = Nid.body.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), maxLines = 2)
    }
}

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
private fun EgyptianNationalId.birthDateText() = "$birthDay ${MONTHS[birthMonth - 1]} $birthYear"

/** Titled surface: a quiet title outside, rounded panel inside. */
@Composable
internal fun NidPanel(title: String?, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth()) {
        if (title != null) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = Nid.sectionTitle)
                Spacer(Modifier.weight(1f))
                trailing?.invoke()
            }
        }
        val shape = RoundedCornerShape(22.dp)
        Column(Modifier.fillMaxWidth().clip(shape).background(Nid.surface).border(0.5.dp, Nid.hairline, shape).padding(horizontal = 16.dp, vertical = 4.dp), content = content)
    }
}

@Composable
internal fun PanelDivider() = Box(Modifier.fillMaxWidth().height(0.5.dp).background(Nid.hairline))

@Composable
internal fun CheckRow(check: NidCheck) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        MarkDot(check.passed)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(check.title, style = Nid.headline.copy(fontSize = 16.sp))
            Text(check.detail, style = Nid.caption)
        }
    }
}

/** Label with its confidence (or a flag), then the value. */
@Composable
internal fun FieldRow(field: NidField) {
    val tint = when (field.flag) { FieldFlag.OK -> Nid.green; FieldFlag.REVIEW -> Nid.orange; else -> Nid.red }
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(field.label, style = Nid.caption)
            Spacer(Modifier.weight(1f))
            when (field.flag) {
                FieldFlag.OK -> Text("${(field.confidence * 100).toInt()}%", style = Nid.caption.copy(color = Nid.secondary, fontFamily = FontFamily.Monospace))
                FieldFlag.REVIEW -> TintChip("Review", tint)
                FieldFlag.INVALID -> TintChip("Invalid", tint)
                FieldFlag.UNREADABLE -> TintChip("Unreadable", tint)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(field.value ?: "—", style = Nid.body.copy(fontSize = 17.sp, color = if (field.value == null) Nid.tertiary else Nid.label))
    }
}

/** Two captured sides side by side, each with its capture quality. */
@Composable
internal fun CapturedPair(front: ImageBitmap?, frontQuality: Float?, back: ImageBitmap?, backQuality: Float?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(Triple("Front", front, frontQuality), Triple("Back", back, backQuality)).forEach { (label, image, q) ->
            Column(Modifier.weight(1f)) {
                val shape = RoundedCornerShape(12.dp)
                Box(Modifier.fillMaxWidth().aspectRatio(1.585f).clip(shape).background(Nid.surfaceRaised).border(0.5.dp, Nid.hairline, shape)) {
                    if (image != null) Image(image, contentDescription = "$label of the ID", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                Row(Modifier.padding(top = 8.dp, start = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, style = Nid.body.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium))
                    Spacer(Modifier.weight(1f))
                    if (q != null) Text("${(q * 100).toInt()}% quality", style = Nid.caption.copy(fontSize = 12.sp))
                }
            }
        }
    }
}

/** Editable server address row. */
@Composable
internal fun ServerRow(url: String, onChange: (String) -> Unit, enabled: Boolean) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Server", style = Nid.body)
        Spacer(Modifier.width(16.dp))
        BasicTextField(
            value = url, onValueChange = onChange, enabled = enabled, singleLine = true,
            textStyle = Nid.body.copy(color = Nid.secondary, textAlign = TextAlign.End, fontFamily = FontFamily.Monospace, fontSize = 14.sp),
            cursorBrush = SolidColor(Nid.blue),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done, autoCorrectEnabled = false),
            modifier = Modifier.weight(1f),
        )
    }
}

// endregion

// region Buttons

/** White capsule with black text: the one main action on a dark screen. */
@Composable
internal fun NidPrimaryButton(title: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier.fillMaxWidth().heightIn(min = 54.dp).clip(RoundedCornerShape(50)).background(if (enabled) Color.White else Nid.surfaceRaised)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(title, style = Nid.headline.copy(color = if (enabled) Color.Black else Nid.tertiary)) }
}

@Composable
internal fun NidSecondaryButton(title: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth().heightIn(min = 54.dp).clip(RoundedCornerShape(50)).background(Nid.surfaceRaised).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(title, style = Nid.headline) }
}

@Composable
internal fun NidTextButton(title: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Nid.secondary) {
    Text(
        title, style = Nid.body.copy(color = tint, fontWeight = FontWeight.Medium),
        modifier = modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

// endregion

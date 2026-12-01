package com.mylo.vision.sample

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

// region Palette (iOS system colours)

@Immutable
class ApplePalette(
    val groupedBackground: Color,
    val cell: Color,
    val label: Color,
    val secondaryLabel: Color,
    val separator: Color,
    val fill: Color,
    val blue: Color,
    val green: Color,
    val orange: Color,
    val red: Color,
)

private val Light = ApplePalette(
    groupedBackground = Color(0xFFF2F2F7), cell = Color.White, label = Color.Black,
    secondaryLabel = Color(0x993C3C43), separator = Color(0x4A3C3C43), fill = Color(0x1F787880),
    blue = Color(0xFF007AFF), green = Color(0xFF34C759), orange = Color(0xFFFF9500), red = Color(0xFFFF3B30),
)
/** Dark appearance (camera screens and their entry points). */
val DarkPalette: ApplePalette get() = Dark

private val Dark = ApplePalette(
    groupedBackground = Color.Black, cell = Color(0xFF1C1C1E), label = Color.White,
    secondaryLabel = Color(0x99EBEBF5), separator = Color(0xA6545458), fill = Color(0x3D787880),
    blue = Color(0xFF0A84FF), green = Color(0xFF30D158), orange = Color(0xFFFF9F0A), red = Color(0xFFFF453A),
)

val LocalPalette = staticCompositionLocalOf { Light }

@Composable
fun AppleTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPalette provides if (isSystemInDarkTheme()) Dark else Light, content = content)
}

object Type {
    val largeTitle = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.2.sp)
    val title2 = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold)
    val headline = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp)
    val body = TextStyle(fontSize = 17.sp, letterSpacing = (-0.4).sp)
    val subheadline = TextStyle(fontSize = 15.sp, letterSpacing = (-0.2).sp)
    val footnote = TextStyle(fontSize = 13.sp, letterSpacing = (-0.1).sp)
}

// endregion

// region Controls

/** Frosted glass look used over the camera (dark material). */
fun Modifier.glass(shape: androidx.compose.ui.graphics.Shape = CircleShape) =
    this.clip(shape).background(Color(0x991C1C1E)).border(0.5.dp, Color(0x33FFFFFF), shape)

@Composable
fun GlassIconButton(glyph: Glyph, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Color.White, contentDescription: String) {
    Box(
        modifier.size(40.dp).glass().clickable(onClickLabel = contentDescription, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { GlyphIcon(glyph, tint, 20.dp) }
}

/** iOS-style segmented control with a sliding thumb. */
@Composable
fun SegmentedControl(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, dark: Boolean = true) {
    val track = if (dark) Color(0x3D767680) else LocalPalette.current.fill
    val thumb = if (dark) Color(0xFF636366) else Color.White
    val text = if (dark) Color.White else LocalPalette.current.label
    BoxWithConstraints(modifier.height(32.dp).clip(RoundedCornerShape(50)).background(track).padding(2.dp)) {
        val segment = maxWidth / options.size
        val x by animateDpAsState(segment * selected, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow), label = "thumb")
        Box(Modifier.offset(x = x).width(segment).fillMaxSize().shadow(2.dp, RoundedCornerShape(50)).clip(RoundedCornerShape(50)).background(thumb))
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, label ->
                Box(
                    Modifier.weight(1f).fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onSelect(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, color = text, fontSize = 13.sp, fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Medium)
                }
            }
        }
    }
}

/** Large filled capsule button (iOS `.borderedProminent` + `.controlSize(.large)`). */
@Composable
fun PrimaryButton(title: String, onClick: () -> Unit, modifier: Modifier = Modifier, glyph: Glyph? = null, enabled: Boolean = true) {
    val p = LocalPalette.current
    Row(
        modifier.heightIn(min = 52.dp).clip(RoundedCornerShape(50)).background(if (enabled) p.blue else p.fill)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 24.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (glyph != null) { GlyphIcon(glyph, Color.White, 20.dp); Spacer(Modifier.width(10.dp)) }
        Text(title, style = Type.headline, color = Color.White)
    }
}

/** Apple-style empty state (ContentUnavailableView look). */
@Composable
fun EmptyState(glyph: Glyph, title: String, message: String, modifier: Modifier = Modifier, actions: @Composable () -> Unit) {
    val p = LocalPalette.current
    Column(modifier.fillMaxSize().background(p.groupedBackground).padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(
            Modifier.size(112.dp).clip(CircleShape).background(Brush.verticalGradient(listOf(p.blue.copy(alpha = 0.22f), p.blue.copy(alpha = 0.08f)))),
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(glyph, p.blue, 50.dp) }
        Spacer(Modifier.height(24.dp))
        Text(title, style = Type.title2, color = p.label, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(message, style = Type.body, color = p.secondaryLabel, textAlign = TextAlign.Center, modifier = Modifier.width(340.dp))
        Spacer(Modifier.height(28.dp))
        actions()
        Spacer(Modifier.height(80.dp))
    }
}

// endregion

// region Grouped list

@Composable
fun SectionHeader(title: String) {
    val p = LocalPalette.current
    Text(title, style = Type.subheadline.copy(fontWeight = FontWeight.SemiBold), color = p.secondaryLabel, modifier = Modifier.padding(start = 36.dp, top = 22.dp, bottom = 8.dp))
}

@Composable
fun SectionFooter(text: String) {
    Text(text, style = Type.footnote, color = LocalPalette.current.secondaryLabel, modifier = Modifier.padding(start = 36.dp, end = 36.dp, top = 8.dp))
}

/** Inset-grouped section: rounded cell container with inset separators. */
@Composable
fun GroupedSection(rows: List<@Composable () -> Unit>) {
    val p = LocalPalette.current
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(p.cell)) {
        rows.forEachIndexed { i, row ->
            Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 20.dp), contentAlignment = Alignment.CenterStart) { row() }
            if (i < rows.lastIndex) Box(Modifier.padding(start = 20.dp).fillMaxWidth().height(0.5.dp).background(p.separator))
        }
    }
}

@Composable
fun LabeledRow(label: String, value: String) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = Type.body, color = p.label)
        Spacer(Modifier.weight(1f))
        Text(value, style = Type.body, color = p.secondaryLabel, textAlign = TextAlign.End)
    }
}

@Composable
fun MetricRow(label: String, value: Float) {
    val p = LocalPalette.current
    val tint = when { value >= 0.75f -> p.green; value >= 0.45f -> p.orange; else -> p.red }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = Type.body, color = p.label)
        Spacer(Modifier.weight(1f))
        LinearProgressIndicator(
            progress = { value.coerceIn(0f, 1f) }, color = tint, trackColor = p.fill,
            strokeCap = StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {},
            modifier = Modifier.width(96.dp).height(4.dp),
        )
        Text("${(value * 100).toInt()}%", style = Type.subheadline, color = p.secondaryLabel, textAlign = TextAlign.End, modifier = Modifier.width(50.dp))
    }
}

/** Verdict first: a ring gauge with a rating and what (if anything) needs attention. */
@Composable
fun QualitySummaryRow(overall: Float, issues: List<String>, blocking: Boolean) {
    val p = LocalPalette.current
    val (rating, color) = when {
        overall >= 0.9f -> "Excellent" to p.green
        overall >= 0.75f -> "Good" to p.green
        overall >= 0.5f -> "Fair" to p.orange
        else -> "Poor" to p.red
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val sw = 5.dp.toPx()
                val tl = Offset(sw / 2, sw / 2); val sz = Size(size.width - sw, size.height - sw)
                drawArc(p.fill, 0f, 360f, false, tl, sz, style = Stroke(sw))
                drawArc(color, -90f, 360f * overall.coerceIn(0f, 1f), false, tl, sz, style = Stroke(sw, cap = StrokeCap.Round))
            }
            Text("${(overall * 100).toInt()}%", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = p.label)
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text("$rating quality", style = Type.headline, color = p.label)
            val list = issues.joinToString(", ").lowercase()
            val verdict = when {
                issues.isEmpty() -> "All checks passed"
                blocking -> "Needs attention: $list"
                else -> "Minor: $list"
            }
            Text(verdict, style = Type.subheadline, color = p.secondaryLabel)
        }
    }
}

/** Row that expands a section (iOS DisclosureGroup look): label + rotating chevron. */
@Composable
fun DisclosureRow(title: String, expanded: Boolean, onToggle: () -> Unit) {
    val p = LocalPalette.current
    val rotation by androidx.compose.animation.core.animateFloatAsState(if (expanded) 90f else 0f, label = "chevron")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = Type.body, color = p.label)
        Spacer(Modifier.weight(1f))
        Canvas(Modifier.size(14.dp).graphicsLayer { rotationZ = rotation }) {
            val w = size.width
            drawPath(Path().apply { moveTo(w * 0.35f, w * 0.15f); lineTo(w * 0.7f, w * 0.5f); lineTo(w * 0.35f, w * 0.85f) }, p.blue, style = Stroke(w * 0.14f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** Trust cue under the result: everything happens on the device. */
@Composable
fun PrivacyFooter() {
    val p = LocalPalette.current
    Row(Modifier.padding(start = 36.dp, end = 36.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(12.dp)) {
            val w = size.width
            drawArc(p.secondaryLabel, 180f, 180f, false, Offset(w * 0.22f, w * 0.05f), Size(w * 0.56f, w * 0.62f), style = Stroke(w * 0.12f))
            drawRoundRect(p.secondaryLabel, Offset(w * 0.1f, w * 0.42f), Size(w * 0.8f, w * 0.56f), androidx.compose.ui.geometry.CornerRadius(w * 0.12f))
        }
        Spacer(Modifier.width(6.dp))
        Text("Processed entirely on this device. Nothing is uploaded.", style = Type.footnote, color = p.secondaryLabel)
    }
}

// endregion

// region Card preview

/**
 * The cropped ID shown like a physical card: springs in with a 3D tilt, then follows the finger with
 * a moving light sheen (Wallet-style).
 */
@Composable
fun CardPreview(image: ImageBitmap, modifier: Modifier = Modifier) {
    val appear = remember { Animatable(0f) }
    val tiltX = remember { Animatable(0f) }
    val tiltY = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { appear.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 120f)) }
    val shape = RoundedCornerShape(16.dp)
    Image(
        image, contentDescription = "Cropped ID card", contentScale = ContentScale.FillBounds,
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(image.width.toFloat() / image.height)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragEnd = {
                        scope.launch { tiltX.animateTo(0f, spring(dampingRatio = 0.55f, stiffness = 200f)) }
                        scope.launch { tiltY.animateTo(0f, spring(dampingRatio = 0.55f, stiffness = 200f)) }
                    },
                ) { change, drag ->
                    change.consume()
                    scope.launch { tiltY.snapTo((tiltY.value + drag.x / 9f).coerceIn(-12f, 12f)) }
                    scope.launch { tiltX.snapTo((tiltX.value - drag.y / 9f).coerceIn(-12f, 12f)) }
                }
            }
            .graphicsLayer {
                val a = appear.value
                rotationX = 28f * (1f - a) + tiltX.value
                rotationY = tiltY.value
                scaleX = 0.82f + 0.18f * a; scaleY = scaleX
                alpha = a.coerceIn(0f, 1f)
                cameraDistance = 14f * density
            }
            .shadow(18.dp, shape, ambientColor = Color(0x47000000), spotColor = Color(0x47000000))
            .clip(shape)
            .drawWithContent {
                drawContent()
                // Specular sheen that slides with the tilt.
                val shift = tiltY.value / 12f * size.width * 0.5f
                drawRect(
                    Brush.linearGradient(
                        listOf(Color.White.copy(alpha = 0f), Color.White.copy(alpha = 0.26f), Color.White.copy(alpha = 0f)),
                        start = Offset(-shift, 0f), end = Offset(size.width - shift, size.height),
                    ),
                    alpha = appear.value.coerceIn(0f, 1f),
                )
            }
            .border(0.5.dp, Color(0x40FFFFFF), shape),
    )
}

// endregion

// region Glyphs (small SF-Symbol-like icons drawn with Canvas; avoids an icon dependency)

enum class Glyph { SHARE, PHOTO, VIEWFINDER, SCOPE, INFO, CHECK_SEAL, WARNING, PLAY, CAMERA, CLOSE }

@Composable
fun GlyphIcon(glyph: Glyph, tint: Color, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { drawGlyph(glyph, tint) }
}

private fun DrawScope.drawGlyph(g: Glyph, c: Color) {
    val w = size.width; val h = size.height
    val s = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun p(x: Float, y: Float) = Offset(x * w, y * h)
    fun path(vararg pts: Pair<Float, Float>, close: Boolean = false) = Path().apply {
        pts.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * w, y * h) else lineTo(x * w, y * h) }
        if (close) close()
    }
    when (g) {
        Glyph.SHARE -> {
            drawPath(path(0.32f to 0.42f, 0.2f to 0.42f, 0.2f to 0.92f, 0.8f to 0.92f, 0.8f to 0.42f, 0.68f to 0.42f), c, style = s)
            drawLine(c, p(0.5f, 0.08f), p(0.5f, 0.62f), s.width, StrokeCap.Round)
            drawPath(path(0.33f to 0.24f, 0.5f to 0.08f, 0.67f to 0.24f), c, style = s)
        }
        Glyph.PHOTO -> {
            drawRoundRect(c, p(0.08f, 0.18f), Size(0.84f * w, 0.64f * h), androidx.compose.ui.geometry.CornerRadius(0.12f * w), style = s)
            drawPath(path(0.16f to 0.74f, 0.4f to 0.48f, 0.58f to 0.66f, 0.68f to 0.56f, 0.84f to 0.74f), c, style = s)
            drawCircle(c, 0.07f * w, p(0.68f, 0.36f))
        }
        Glyph.VIEWFINDER, Glyph.SCOPE -> {
            val l = 0.26f
            listOf(0.1f to 0.1f, 0.9f to 0.1f, 0.9f to 0.9f, 0.1f to 0.9f).forEach { (x, y) ->
                val dx = if (x < 0.5f) l else -l; val dy = if (y < 0.5f) l else -l
                drawPath(path(x to y + dy, x to y, x + dx to y), c, style = s)
            }
            if (g == Glyph.SCOPE) drawCircle(c, 0.1f * w, p(0.5f, 0.5f))
        }
        Glyph.INFO -> {
            drawCircle(c, 0.42f * w, p(0.5f, 0.5f), style = s)
            drawLine(c, p(0.5f, 0.45f), p(0.5f, 0.72f), s.width, StrokeCap.Round)
            drawCircle(c, 0.06f * w, p(0.5f, 0.3f))
        }
        Glyph.CHECK_SEAL -> {
            drawCircle(c.copy(alpha = 0.25f), 0.48f * w, p(0.5f, 0.5f))
            drawCircle(c, 0.36f * w, p(0.5f, 0.5f))
            drawPath(path(0.33f to 0.52f, 0.45f to 0.64f, 0.68f to 0.38f), Color.White, style = s)
        }
        Glyph.WARNING -> {
            drawPath(path(0.5f to 0.08f, 0.94f to 0.88f, 0.06f to 0.88f, close = true), c.copy(alpha = 0.25f))
            drawPath(path(0.5f to 0.2f, 0.84f to 0.82f, 0.16f to 0.82f, close = true), c)
            drawLine(Color.White, p(0.5f, 0.42f), p(0.5f, 0.6f), s.width, StrokeCap.Round)
            drawCircle(Color.White, 0.05f * w, p(0.5f, 0.71f))
        }
        Glyph.PLAY -> drawPath(path(0.3f to 0.18f, 0.84f to 0.5f, 0.3f to 0.82f, close = true), c, style = s)
        Glyph.CAMERA -> {
            drawRoundRect(c, p(0.08f, 0.28f), Size(0.84f * w, 0.58f * h), androidx.compose.ui.geometry.CornerRadius(0.12f * w), style = s)
            drawPath(path(0.34f to 0.28f, 0.4f to 0.16f, 0.6f to 0.16f, 0.66f to 0.28f), c, style = s)
            drawCircle(c, 0.16f * w, p(0.5f, 0.57f), style = s)
        }
        Glyph.CLOSE -> {
            drawLine(c, p(0.22f, 0.22f), p(0.78f, 0.78f), s.width, StrokeCap.Round)
            drawLine(c, p(0.78f, 0.22f), p(0.22f, 0.78f), s.width, StrokeCap.Round)
        }
    }
}

// endregion

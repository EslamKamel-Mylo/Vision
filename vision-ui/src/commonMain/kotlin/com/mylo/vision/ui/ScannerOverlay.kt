package com.mylo.vision.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mylo.vision.model.DocumentDetectionResult
import com.mylo.vision.i18n.ScannerLanguage
import com.mylo.vision.model.DocumentSide
import com.mylo.vision.model.QualityIssue
import com.mylo.vision.model.ScanError
import com.mylo.vision.model.ScanFeedback
import com.mylo.vision.model.ScannerState
import com.mylo.vision.model.ScannerStatus
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** How a hint is presented: neutral guidance, a fixable quality problem, or a blocking error. */
public enum class HintSeverity { INFO, WARNING, ERROR }

/** A hint for the user: a short [title] and an optional [detail] explaining what to do. */
public data class ScanHint(val title: String, val detail: String? = null, val severity: HintSeverity = HintSeverity.INFO)

/** Severity of a [ScanFeedback]; drives the colour of the AR highlight and the hint. */
public fun severityOf(feedback: ScanFeedback): HintSeverity = when (feedback) {
    ScanFeedback.WRONG_SIDE, ScanFeedback.FAILED, ScanFeedback.SCREEN_DETECTED -> HintSeverity.ERROR
    ScanFeedback.MOVE_INTO_FRAME, ScanFeedback.MOVE_CLOSER, ScanFeedback.TOO_BLURRY, ScanFeedback.TOO_DARK,
    ScanFeedback.TOO_BRIGHT, ScanFeedback.REDUCE_GLARE, ScanFeedback.TOO_SHAKY -> HintSeverity.WARNING
    else -> HintSeverity.INFO
}

/**
 * Default English hints: what is wrong and what to do about it. For the wrong side the message names
 * the side that is in view and the one needed. See [localizedScanHint] for the app's language (Arabic or
 * English), or pass your own mapping to [ScannerOverlay].
 */
public fun defaultScanHint(status: ScannerStatus): ScanHint = scanHint(status, ScannerLanguage.ENGLISH)

/** Short English hint titles (see [defaultScanHint] for the descriptive version). */
public fun defaultFeedbackText(feedback: ScanFeedback): String = feedbackText(feedback, ScannerLanguage.ENGLISH)

/**
 * Hints in the app's current language ([ScannerLanguage.system]) or the given [language]. The default
 * hint mapping of [ScannerOverlay] and `NationalIdCameraView`; pass `localizedScanHint(ScannerLanguage.ARABIC)`
 * to force Arabic.
 */
@Composable
public fun localizedScanHint(language: ScannerLanguage = ScannerLanguage.system()): (ScannerStatus) -> ScanHint =
    remember(language) { { status: ScannerStatus -> scanHint(status, language) } }

/** The descriptive hint for [status] in [language]. */
public fun scanHint(status: ScannerStatus, language: ScannerLanguage): ScanHint {
    val severity = severityOf(status.feedback)
    val ar = language == ScannerLanguage.ARABIC
    fun hint(en: String, enDetail: String?, arTitle: String, arDetail: String?) =
        if (ar) ScanHint(arTitle, arDetail, severity) else ScanHint(en, enDetail, severity)
    return when (status.feedback) {
        ScanFeedback.WRONG_SIDE -> when (status.detection?.side) {
            DocumentSide.FRONT -> hint("This is the front of your ID", "Turn the card over to scan the back.",
                "هذا وجه البطاقة", "اقلب البطاقة لتصوير ظهرها.")
            DocumentSide.BACK -> hint("This is the back of your ID", "Turn the card over to scan the front.",
                "هذا ظهر البطاقة", "اقلب البطاقة لتصوير وجهها.")
            else -> hint("Wrong side of the card", "Turn the card over to scan the other side.",
                "هذه ليست الجهة المطلوبة", "اقلب البطاقة لتصوير الجهة الأخرى.")
        }
        ScanFeedback.MOVE_INTO_FRAME -> hint("Part of the card is cut off", "Keep all four corners inside the screen.",
            "جزء من البطاقة خارج الشاشة", "اجعل الأركان الأربعة داخل الشاشة.")
        ScanFeedback.MOVE_CLOSER -> hint("Move closer", "The card should fill more of the screen.",
            "اقترب أكثر", "يجب أن تملأ البطاقة مساحة أكبر من الشاشة.")
        ScanFeedback.TOO_BLURRY -> hint("The card is blurry", "Hold steady, or move back a little so the camera can focus.",
            "البطاقة غير واضحة", "ثبّت الهاتف، أو ابتعد قليلًا حتى تتمكن الكاميرا من التركيز.")
        ScanFeedback.TOO_DARK -> hint("Too dark", "Move somewhere brighter, or turn on the flash.",
            "الإضاءة ضعيفة", "انتقل إلى مكان أكثر إضاءة، أو شغّل الفلاش.")
        ScanFeedback.TOO_SHAKY -> hint("Hold the phone steady", "The camera is moving too much for a sharp picture.",
            "ثبّت الهاتف", "الكاميرا تتحرك كثيرًا ولا يمكن التقاط صورة واضحة.")
        ScanFeedback.SCREEN_DETECTED -> hint("Use the physical card", "Photos of a card on a screen can't be accepted.",
            "استخدم البطاقة الأصلية", "لا يمكن قبول صورة البطاقة من شاشة.")
        ScanFeedback.TOO_BRIGHT -> hint("Too bright", "Keep direct light off the card.",
            "الإضاءة قوية جدًا", "أبعد الضوء المباشر عن البطاقة.")
        ScanFeedback.REDUCE_GLARE -> hint("Glare on the card", "Tilt the card slightly away from the light.",
            "انعكاس ضوء على البطاقة", "أمِل البطاقة قليلًا بعيدًا عن الضوء.")
        ScanFeedback.FAILED -> hint("Couldn't scan the card", status.error?.message,
            "تعذّر تصوير البطاقة", status.error?.let { scanErrorText(it, language) })
        else -> ScanHint(feedbackText(status.feedback, language), null, severity)
    }
}

/** Short hint title for [feedback] in [language]. */
public fun feedbackText(feedback: ScanFeedback, language: ScannerLanguage): String =
    if (language == ScannerLanguage.ARABIC) when (feedback) {
        ScanFeedback.NONE -> ""
        ScanFeedback.POINT_AT_ID -> "وجّه الكاميرا نحو البطاقة الشخصية"
        ScanFeedback.MOVE_CLOSER -> "اقترب أكثر"
        ScanFeedback.MOVE_INTO_FRAME -> "اجعل البطاقة كاملة داخل الشاشة"
        ScanFeedback.HOLD_STILL -> "ثبّت الهاتف"
        ScanFeedback.TOO_BLURRY -> "ثبّت الهاتف"
        ScanFeedback.TOO_DARK -> "يلزم ضوء أكثر"
        ScanFeedback.TOO_BRIGHT -> "الإضاءة قوية جدًا"
        ScanFeedback.REDUCE_GLARE -> "أمِل البطاقة لتقليل الانعكاس"
        ScanFeedback.WRONG_SIDE -> "هذه ليست الجهة المطلوبة"
        ScanFeedback.TOO_SHAKY -> "ثبّت الهاتف"
        ScanFeedback.SCREEN_DETECTED -> "استخدم البطاقة الأصلية"
        ScanFeedback.CAPTURING -> "جارٍ التصوير"
        ScanFeedback.PROCESSING -> "جارٍ المعالجة"
        ScanFeedback.DONE -> "تم"
        ScanFeedback.FAILED -> "حدث خطأ ما"
    } else when (feedback) {
        ScanFeedback.NONE -> ""
        ScanFeedback.POINT_AT_ID -> "Point the camera at your ID"
        ScanFeedback.MOVE_CLOSER -> "Move closer"
        ScanFeedback.MOVE_INTO_FRAME -> "Fit the whole card in view"
        ScanFeedback.HOLD_STILL -> "Hold still"
        ScanFeedback.TOO_BLURRY -> "Hold steady"
        ScanFeedback.TOO_DARK -> "More light needed"
        ScanFeedback.TOO_BRIGHT -> "Too bright"
        ScanFeedback.REDUCE_GLARE -> "Tilt to reduce glare"
        ScanFeedback.WRONG_SIDE -> "Wrong side of the card"
        ScanFeedback.TOO_SHAKY -> "Hold the phone steady"
        ScanFeedback.SCREEN_DETECTED -> "Use the physical card"
        ScanFeedback.CAPTURING -> "Capturing"
        ScanFeedback.PROCESSING -> "Processing"
        ScanFeedback.DONE -> "Done"
        ScanFeedback.FAILED -> "Something went wrong"
    }

/** A user-facing message for [error] ([ScanError.message] stays English, for logs). */
public fun scanErrorText(error: ScanError, language: ScannerLanguage): String =
    if (language != ScannerLanguage.ARABIC) error.message else when (error) {
        ScanError.NoDocumentFound -> "لم يتم العثور على بطاقة رقم قومي في الصورة."
        ScanError.DocumentIncomplete -> "البطاقة ليست ظاهرة بالكامل."
        is ScanError.LowQuality -> if (QualityIssue.SCREEN in error.quality.issues) "لا يمكن قبول صورة البطاقة من شاشة." else "جودة الصورة منخفضة."
        ScanError.WrongSide -> "الجهة الظاهرة لا تطابق الجهة المطلوبة."
        is ScanError.DecodeFailed -> "تعذّرت قراءة الصورة."
        is ScanError.CaptureFailed -> "تعذّر التقاط الصورة."
        is ScanError.CameraUnavailable -> "الكاميرا غير متاحة."
        ScanError.PermissionDenied -> "لم يتم السماح باستخدام الكاميرا."
        is ScanError.Internal -> "حدث خطأ غير متوقع."
    }

/**
 * Scanner overlay:
 * - an AR-style **document highlight** that tracks the detected card (smoothed corners, dimmed
 *   surroundings, corner brackets, scan sweep while stabilising, flash on capture, check on success).
 *   It follows the card itself; there is still no fixed guide rectangle.
 * - a status capsule with the current hint and a stability ring; problems expand it into a
 *   descriptive message (what is wrong + what to do), amber for fixable quality problems and red for
 *   errors. The wrong side shows a red highlight that shakes once and a ghost card flipping over.
 * - optional raw **debug** corners (development aid).
 *
 * Corner mapping assumes the preview fills the view with centre-crop (CameraX FILL_CENTER /
 * AVLayerVideoGravityResizeAspectFill) and shares the analysis field of view.
 */
@Composable
public fun ScannerOverlay(
    status: ScannerStatus,
    modifier: Modifier = Modifier,
    showDebugCorners: Boolean = false,
    showDocumentHighlight: Boolean = true,
    /** Show the hint capsule at the top (hide it when the host screen shows its own title/hints). */
    showStatusCapsule: Boolean = true,
    /** Extra space around the hint capsule inside the safe area, e.g. to clear a host screen's header. */
    statusCapsulePadding: PaddingValues = PaddingValues(top = 12.dp),
    /** Short custom hint titles (no detail line). Ignored when null; [hint] is used instead. */
    feedbackText: ((ScanFeedback) -> String)? = null,
    /** Hint texts; follows the app's language (Arabic or English) by default. */
    hint: (ScannerStatus) -> ScanHint = localizedScanHint(),
    /**
     * Cheaper drawing for low-end devices: the highlight animates at half the display rate, the scan
     * sweep is a single line and the corner glow is dropped. Tracking and colours are unchanged.
     */
    reducedEffects: Boolean = false,
    /** Haptic ticks: a light tick when the card locks, a confirmation on success, a rejection on errors. */
    hapticFeedback: Boolean = true,
    /** Corner radius of the highlight as a fraction of the document's shortest edge (ID card 0.055; paper ≈ 0.012). */
    cornerRounding: Float = 0.055f,
) {
    Box(modifier.fillMaxSize()) {
        if (showDocumentHighlight) DocumentHighlight(status, reducedEffects, hapticFeedback, cornerRounding)
        val detection = status.detection
        if (showDebugCorners && detection != null) DebugOutline(detection)
        if (!showStatusCapsule) return@Box
        val resolved = if (feedbackText != null) ScanHint(feedbackText(status.feedback), null, severityOf(status.feedback)) else hint(status)
        StatusCapsule(
            status, resolved,
            Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(statusCapsulePadding),
        )
    }
}

// region Palette (iOS system colours, dark appearance)

private val White = Color(0xFFFFFFFF)
private val Green = Color(0xFF30D158)
private val Amber = Color(0xFFFFD60A)
private val Red = Color(0xFFFF453A)

private fun statusColor(status: ScannerStatus): Color = when (severityOf(status.feedback)) {
    HintSeverity.ERROR -> Red
    HintSeverity.WARNING -> if (status.state in setOf(ScannerState.CAPTURING, ScannerState.PROCESSING, ScannerState.SUCCESS)) stateColor(status.state) else Amber
    HintSeverity.INFO -> stateColor(status.state)
}

private fun stateColor(state: ScannerState): Color = when (state) {
    ScannerState.READY_TO_CAPTURE, ScannerState.CAPTURING, ScannerState.PROCESSING, ScannerState.SUCCESS -> Green
    ScannerState.LOW_QUALITY, ScannerState.DOCUMENT_INCOMPLETE -> Amber
    else -> White
}

// endregion

// region Document highlight

/**
 * Per-frame animation state, advanced on every display frame (not every camera frame) so motion is
 * smooth even though detections arrive at 10-30 Hz.
 */
private class QuadTracker {
    val corners = FloatArray(8) // normalized frame coordinates, document order TL, TR, BR, BL
    val target = FloatArray(8)
    val velocity = FloatArray(8) // corner spring velocities (normalized units / s)
    var frameW = 1f; var frameH = 1f
    var hasTarget = false
    var lostAtNs = 0L
    var alpha = 0f
    var r = 1f; var g = 1f; var b = 1f
    var sweep = 0f        // visibility of the scan sweep
    var lock = 0f         // 0 = tracking, 1 = locked (ready / capturing)
    var flash = 0f        // capture flash, decays
    var success = 0f      // success check progress
    var error = 0f        // red error presentation (wrong side)
    var flipHint = 0f     // visibility of the flipping ghost card
    var shakeAtNs = 0L    // start of the one-off error shake
    var progress = 0f     // smoothed stability progress traced around the card
    var lockAtNs = 0L     // moment the card locked (bracket "snap")
    var successAtNs = 0L  // moment of success (ripple)
    var lastFeedback = ScanFeedback.NONE
    var lastState = ScannerState.INITIALIZING
    var lastNs = 0L

    /** Nothing drawn and nothing pending: the frame clock can stop until the status changes. */
    val isIdle: Boolean get() = !hasTarget && alpha < 0.01f && flash < 0.01f && success < 0.02f

    fun update(status: ScannerStatus, nowNs: Long) {
        val d = status.detection
        if (d != null) {
            if (!hasTarget && alpha < 0.05f) {
                // Appearing: start at the card (no fly-in from a stale position).
                for (i in 0 until 4) { corners[2 * i] = d.corners[i].x; corners[2 * i + 1] = d.corners[i].y }
                velocity.fill(0f)
            }
            for (i in 0 until 4) { target[2 * i] = d.corners[i].x; target[2 * i + 1] = d.corners[i].y }
            frameW = d.frameWidth.toFloat(); frameH = d.frameHeight.toFloat()
            hasTarget = true; lostAtNs = 0L
        } else if (hasTarget && status.state !in HOLD_STATES) {
            if (lostAtNs == 0L) lostAtNs = nowNs
        }
        if (status.state == ScannerState.CAPTURING && lastState != ScannerState.CAPTURING) flash = 1f
        if (status.state == ScannerState.READY_TO_CAPTURE && lastState != ScannerState.READY_TO_CAPTURE) lockAtNs = nowNs
        if (status.state == ScannerState.SUCCESS && lastState != ScannerState.SUCCESS) successAtNs = nowNs
        val isError = severityOf(status.feedback) == HintSeverity.ERROR
        if (isError && severityOf(lastFeedback) != HintSeverity.ERROR) shakeAtNs = nowNs
        lastFeedback = status.feedback
        lastState = status.state
    }

    fun step(status: ScannerStatus, nowNs: Long) {
        val dt = if (lastNs == 0L) 0.016f else ((nowNs - lastNs) / 1e9f).coerceIn(0f, 0.1f)
        lastNs = nowNs
        fun approach(cur: Float, to: Float, tau: Float) = cur + (to - cur) * (1f - exp(-dt / tau))
        // A short grace period hides single dropped detections.
        val lost = lostAtNs != 0L && nowNs - lostAtNs > 280_000_000L
        if (lost) hasTarget = false
        val visible = hasTarget && status.state != ScannerState.SEARCHING && status.state != ScannerState.INITIALIZING
        // Critically damped spring: glides to each new detection without the velocity jumps of a
        // plain exponential, so the outline moves like a physical object.
        // Sub-stepped (≤ 16 ms) so long frames (a paused clock, a slow device) stay stable.
        val omega = 24f
        val steps = ceil(dt / 0.016f).toInt().coerceAtLeast(1)
        val h = dt / steps
        repeat(steps) {
            for (i in 0 until 8) {
                val acc = omega * omega * (target[i] - corners[i]) - 2f * omega * velocity[i]
                velocity[i] += acc * h
                corners[i] += velocity[i] * h
            }
        }
        alpha = approach(alpha, if (visible) 1f else 0f, if (visible) 0.12f else 0.22f)
        val c = statusColor(status)
        r = approach(r, c.red, 0.15f); g = approach(g, c.green, 0.15f); b = approach(b, c.blue, 0.15f)
        val severity = severityOf(status.feedback)
        val sweeping = severity == HintSeverity.INFO &&
            (status.state == ScannerState.DOCUMENT_DETECTED || status.state == ScannerState.DOCUMENT_UNSTABLE)
        error = approach(error, if (severity == HintSeverity.ERROR) 1f else 0f, 0.14f)
        flipHint = approach(flipHint, if (status.feedback == ScanFeedback.WRONG_SIDE) 1f else 0f, 0.2f)
        sweep = approach(sweep, if (sweeping) 1f else 0f, 0.2f)
        val locked = status.state == ScannerState.READY_TO_CAPTURE || status.state in HOLD_STATES
        lock = approach(lock, if (locked) 1f else 0f, 0.12f)
        flash = approach(flash, 0f, 0.18f)
        success = approach(success, if (status.state == ScannerState.SUCCESS) 1f else 0f, 0.09f)
        val tracing = status.state == ScannerState.DOCUMENT_UNSTABLE || locked
        val targetProgress = when {
            locked -> 1f
            tracing && severity == HintSeverity.INFO -> status.stabilityProgress
            else -> 0f
        }
        progress = approach(progress, targetProgress, if (targetProgress < progress) 0.12f else 0.09f)
    }

    companion object {
        /** States in which the card is not re-detected but the highlight should stay. */
        val HOLD_STATES = setOf(ScannerState.CAPTURING, ScannerState.PROCESSING, ScannerState.SUCCESS)
    }
}

@Composable
private fun DocumentHighlight(status: ScannerStatus, reducedEffects: Boolean, haptics: Boolean, cornerRounding: Float) {
    val tracker = remember { QuadTracker() }
    if (haptics) ScanHaptics(status)
    val latest = rememberUpdatedState(status)
    // Read only inside the Canvas (draw phase): a display frame redraws, it never recomposes.
    val frameTime = remember { mutableLongStateOf(0L) }
    LaunchedEffect(tracker, reducedEffects) {
        var tick = 0L
        while (true) {
            withFrameNanos { now -> if (!reducedEffects || tick++ % 2 == 0L) frameTime.longValue = now }
            if (tracker.isIdle) {
                // No card and nothing fading: stop the frame clock (no redraws, no CPU) until the
                // status changes; the new status redraws the Canvas, which resumes the animation.
                val idleStatus = latest.value
                snapshotFlow { latest.value }.first { it != idleStatus }
            }
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val now = frameTime.longValue
        val status = latest.value
        tracker.update(status, now)
        tracker.step(status, now)
        if (tracker.alpha < 0.01f) return@Canvas
        val scale = max(size.width / tracker.frameW, size.height / tracker.frameH)
        val dx = (size.width - tracker.frameW * scale) / 2f
        val dy = (size.height - tracker.frameH * scale) / 2f
        val raw = List(4) { i -> Offset(tracker.corners[2 * i] * tracker.frameW * scale + dx, tracker.corners[2 * i + 1] * tracker.frameH * scale + dy) }
        // One-off "no" shake along the card's width when an error appears (≈0.45 s, decaying).
        val shakeT = (now - tracker.shakeAtNs) / 1e9f
        val shake = if (tracker.shakeAtNs != 0L && shakeT in 0f..0.45f) {
            val along = raw[1] - raw[0]
            val unit = along * (1f / max(1f, along.length()))
            unit * (sin(shakeT * 2f * PI.toFloat() * 7f) * along.length() * 0.025f * (1f - shakeT / 0.45f))
        } else Offset.Zero
        val p = raw.map { it + shake }
        drawHighlight(p, tracker, now, reducedEffects, cornerRounding)
    }
}

/** Haptics on the moments that matter: lock (tick), success (confirm), a new error (reject). */
@Composable
private fun ScanHaptics(status: ScannerStatus) {
    val haptic = LocalHapticFeedback.current
    val error = severityOf(status.feedback) == HintSeverity.ERROR
    val last = remember { arrayOf(status.state, false) }
    LaunchedEffect(status.state, error) {
        val previousState = last[0] as ScannerState
        val previousError = last[1] as Boolean
        when {
            status.state == ScannerState.SUCCESS && previousState != ScannerState.SUCCESS -> haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            error && !previousError -> haptic.performHapticFeedback(HapticFeedbackType.Reject)
            status.state == ScannerState.READY_TO_CAPTURE && previousState != ScannerState.READY_TO_CAPTURE ->
                haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
        }
        last[0] = status.state
        last[1] = error
    }
}

private fun DrawScope.drawHighlight(p: List<Offset>, t: QuadTracker, nowNs: Long, reduced: Boolean, rounding: Float) {
    val a = t.alpha
    val tint = Color(t.r, t.g, t.b)
    val minEdge = (0 until 4).minOf { (p[(it + 1) % 4] - p[it]).length() }
    val radius = minEdge * rounding
    val card = roundedQuad(p, radius)

    // 1. Dim everything except the card (camera-app style focus).
    val scrim = Path().apply {
        fillType = PathFillType.EvenOdd
        addRect(Rect(0f, 0f, size.width, size.height))
        addPath(card)
    }
    drawPath(scrim, Color.Black.copy(alpha = 0.42f * a))

    // 2. Card tint + capture flash + success wash.
    drawPath(card, tint.copy(alpha = (0.05f + 0.07f * t.lock + 0.16f * t.success + 0.04f * t.error) * a))
    if (t.flash > 0.01f) drawPath(card, White.copy(alpha = 0.75f * t.flash * a))

    // 3. Scan sweep while the card is stabilising: a soft light band in perspective, clipped to the card.
    if (t.sweep > 0.01f) clipPath(card) {
        val period = 1_900_000_000L
        val phase = (nowNs % period).toFloat() / period
        val u = easeInOut(phase) * 1.3f - 0.15f
        val band = 0.24f
        val lineAlpha = 0.85f * t.sweep * a
        if (!reduced) {
            drawPath(
                card,
                Brush.linearGradient(
                    0f to Color.Transparent,
                    0.75f to White.copy(alpha = 0.10f * t.sweep * a),
                    1f to White.copy(alpha = 0.26f * t.sweep * a),
                    start = bilinear(p, u - band, 0.5f),
                    end = bilinear(p, u, 0.5f),
                ),
            )
            drawLine(White.copy(alpha = 0.22f * t.sweep * a), bilinear(p, u, 0f), bilinear(p, u, 1f), strokeWidth = 6.dp.toPx(), cap = StrokeCap.Round)
        }
        drawLine(White.copy(alpha = lineAlpha), bilinear(p, u, 0f), bilinear(p, u, 1f), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
    }

    // 4. Thin card outline + the stability progress traced along it (clockwise from the top-left).
    drawPath(card, White.copy(alpha = 0.28f * a), style = Stroke(width = 1.dp.toPx()))
    val traced = t.progress * (1f - t.success)
    if (traced > 0.01f) {
        val measure = PathMeasure().apply { setPath(card, false) }
        val trace = Path()
        measure.getSegment(0f, measure.length * traced.coerceAtMost(1f), trace, true)
        if (!reduced) drawPath(trace, tint.copy(alpha = 0.25f * a), style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round))
        drawPath(trace, tint.copy(alpha = 0.95f * a), style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
    }

    // 5. Corner brackets with glow: they breathe gently while tracking, tighten and "snap" (a short
    //    brighter, thicker pulse) when the card locks.
    val breath = if (reduced) 0f else (0.5f + 0.5f * sin(nowNs / 1e9f * 2f * PI.toFloat() / 1.6f)) * (1f - t.lock) * (1f - t.error)
    val snapT = (nowNs - t.lockAtNs) / 1e9f
    val snap = if (t.lockAtNs != 0L && snapT in 0f..0.35f) 1f - snapT / 0.35f else 0f
    val brackets = cornerBrackets(p, radius, lengthFraction = 0.17f - 0.03f * t.lock + 0.012f * breath)
    if (!reduced) drawPath(brackets, tint.copy(alpha = (0.16f + 0.10f * breath + 0.25f * snap) * a), style = Stroke(width = (9f + 5f * snap).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(brackets, tint.copy(alpha = a), style = Stroke(width = (3.5f + 1.5f * snap).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))

    // 5b. Success: the outline ripples outwards once.
    val rippleT = (nowNs - t.successAtNs) / 1e9f / 0.7f
    if (!reduced && t.successAtNs != 0L && rippleT in 0f..1f) {
        val c = bilinear(p, 0.5f, 0.5f)
        val grow = 1f + 0.12f * easeOut(rippleT)
        val ring = roundedQuad(p.map { c + (it - c) * grow }, radius * grow)
        drawPath(ring, Green.copy(alpha = 0.8f * (1f - rippleT) * a), style = Stroke(width = (2.5f * (1f - rippleT) + 1f).dp.toPx()))
    }

    // 6. Wrong side: a ghost card flipping over in place (AR "turn it over" demonstration) + badge.
    if (t.flipHint > 0.02f) drawFlipHint(p, minEdge, t.flipHint * a, nowNs)

    // 7. Success check mark in the card centre.
    if (t.success > 0.02f) {
        val c = bilinear(p, 0.5f, 0.5f)
        val r = minEdge * 0.16f * (0.6f + 0.4f * t.success)
        drawCircle(Green.copy(alpha = 0.95f * t.success * a), r, c)
        val s = r / 22f
        val p1 = c + Offset(-9f * s, 0.5f * s); val p2 = c + Offset(-2.5f * s, 7f * s); val p3 = c + Offset(10f * s, -6.5f * s)
        val prog = t.success
        val check = Path().apply {
            moveTo(p1.x, p1.y)
            val first = (prog / 0.4f).coerceIn(0f, 1f)
            val mid = lerp(p1, p2, first); lineTo(mid.x, mid.y)
            if (prog > 0.4f) { val end = lerp(p2, p3, ((prog - 0.4f) / 0.6f).coerceIn(0f, 1f)); lineTo(end.x, end.y) }
        }
        drawPath(check, White.copy(alpha = a), style = Stroke(width = 3.5f * s, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/**
 * A translucent copy of the card that rotates about its vertical axis (perspective approximated by
 * narrowing towards the centre line and lifting the receding edge), looping, with a red badge
 * showing the flip arrows in the middle.
 */
private fun DrawScope.drawFlipHint(p: List<Offset>, minEdge: Float, alpha: Float, nowNs: Long) {
    val period = 1_800_000_000L
    val phase = (nowNs % period).toFloat() / period          // 0..1
    val angle = phase * PI.toFloat()                           // 0..180°
    val f = cos(angle)                                         // signed width factor
    val topMid = bilinear(p, 0.5f, 0f); val botMid = bilinear(p, 0.5f, 1f)
    val lift = sin(angle) * minEdge * 0.06f
    fun squeeze(c: Offset, mid: Offset, side: Float) = Offset(mid.x + (c.x - mid.x) * f, mid.y + (c.y - mid.y) * f - lift * side)
    // The edge moving towards the viewer appears taller; approximate with a small vertical spread.
    val ghost = listOf(
        squeeze(p[0], topMid, -1f), squeeze(p[1], topMid, 1f),
        squeeze(p[2], botMid, -1f), squeeze(p[3], botMid, 1f),
    )
    val fade = (0.35f + 0.65f * kotlin.math.abs(f)) * alpha
    val shape = Path().apply { moveTo(ghost[0].x, ghost[0].y); for (i in 1..3) lineTo(ghost[i].x, ghost[i].y); close() }
    drawPath(shape, White.copy(alpha = 0.16f * fade))
    drawPath(shape, White.copy(alpha = 0.75f * fade), style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))

    // Badge: red disc with two curved arrows (flip).
    val c = bilinear(p, 0.5f, 0.5f)
    val r = minEdge * 0.12f
    drawCircle(Color.Black.copy(alpha = 0.18f * alpha), r * 1.12f, c)
    drawCircle(Red.copy(alpha = 0.95f * alpha), r, c)
    drawCircle(White.copy(alpha = 0.35f * alpha), r, c, style = Stroke(width = 1.dp.toPx()))
    val ar = r * 0.52f
    val sw = r * 0.13f
    val box = androidx.compose.ui.geometry.Rect(c.x - ar, c.y - ar, c.x + ar, c.y + ar)
    drawArc(White.copy(alpha = alpha), -160f, 130f, false, box.topLeft, box.size, style = Stroke(sw, cap = StrokeCap.Round))
    drawArc(White.copy(alpha = alpha), 20f, 130f, false, box.topLeft, box.size, style = Stroke(sw, cap = StrokeCap.Round))
    fun arrowHead(deg: Float, dir: Float) {
        val rad = deg * PI.toFloat() / 180f
        val tip = Offset(c.x + ar * cos(rad), c.y + ar * sin(rad))
        val tangent = Offset(-sin(rad), cos(rad)) * dir
        val normal = Offset(cos(rad), sin(rad))
        val back = tip - tangent * (sw * 2.2f)
        val head = Path().apply {
            moveTo(tip.x + tangent.x * sw * 0.6f, tip.y + tangent.y * sw * 0.6f)
            lineTo(back.x + normal.x * sw * 1.4f, back.y + normal.y * sw * 1.4f)
            lineTo(back.x - normal.x * sw * 1.4f, back.y - normal.y * sw * 1.4f)
            close()
        }
        drawPath(head, White.copy(alpha = alpha))
    }
    arrowHead(-30f, 1f)
    arrowHead(150f, 1f)
}

private fun Offset.length() = sqrt(x * x + y * y)
private fun easeOut(t: Float): Float { val u = 1f - t.coerceIn(0f, 1f); return 1f - u * u * u }
private fun easeInOut(t: Float): Float { val x = t.coerceIn(0f, 1f); return x * x * (3f - 2f * x) }
private fun lerp(a: Offset, b: Offset, t: Float) = Offset(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
private fun toward(from: Offset, to: Offset, dist: Float): Offset {
    val d = to - from; val l = max(1e-3f, d.length()); return from + d * (dist / l)
}

/** Point at (u, v) inside the quad TL, TR, BR, BL (u along the width, v along the height). */
private fun bilinear(p: List<Offset>, u: Float, v: Float): Offset = lerp(lerp(p[0], p[1], u), lerp(p[3], p[2], u), v)

/** The quad with rounded corners (cards have rounded corners; perspective keeps them close to arcs). */
private fun roundedQuad(p: List<Offset>, radius: Float) = Path().apply {
    for (i in 0 until 4) {
        val prev = p[(i + 3) % 4]; val cur = p[i]; val next = p[(i + 1) % 4]
        val a = toward(cur, prev, radius); val b = toward(cur, next, radius)
        if (i == 0) moveTo(a.x, a.y) else lineTo(a.x, a.y)
        quadraticTo(cur.x, cur.y, b.x, b.y)
    }
    close()
}

/** L-shaped brackets that follow the rounded corners and run a fraction of each edge. */
private fun cornerBrackets(p: List<Offset>, radius: Float, lengthFraction: Float) = Path().apply {
    for (i in 0 until 4) {
        val prev = p[(i + 3) % 4]; val cur = p[i]; val next = p[(i + 1) % 4]
        val inLen = min((prev - cur).length(), (next - cur).length()) * lengthFraction + radius
        val start = toward(cur, prev, inLen); val a = toward(cur, prev, radius)
        val b = toward(cur, next, radius); val end = toward(cur, next, inLen)
        moveTo(start.x, start.y); lineTo(a.x, a.y); quadraticTo(cur.x, cur.y, b.x, b.y); lineTo(end.x, end.y)
    }
}

// endregion

// region Status capsule

@Composable
private fun StatusCapsule(status: ScannerStatus, hint: ScanHint, modifier: Modifier) {
    val last = remember { arrayOf(hint) }
    if (hint.title.isNotEmpty()) last[0] = hint
    // Arabic (or any RTL) hint: mirror the capsule (glyph on the right, text right-aligned) even when the
    // host app itself is laid out left to right.
    val rtl = isRtlText(last[0].title)
    val direction = if (rtl) LayoutDirection.Rtl else LocalLayoutDirection.current
    CompositionLocalProvider(LocalLayoutDirection provides direction) {
        StatusCapsuleContent(status, hint, last, rtl, modifier)
    }
}

@Composable
private fun StatusCapsuleContent(status: ScannerStatus, hint: ScanHint, last: Array<ScanHint>, rtl: Boolean, modifier: Modifier) {
    // Letter spacing breaks the joins of Arabic script.
    val titleSpacing = if (rtl) 0.sp else (-0.2).sp
    val detailSpacing = if (rtl) 0.sp else (-0.1).sp
    AnimatedVisibility(
        visible = hint.title.isNotEmpty(),
        modifier = modifier,
        enter = fadeIn(tween(220)) + scaleIn(spring(dampingRatio = 0.75f, stiffness = 500f), initialScale = 0.9f),
        exit = fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 0.94f),
    ) {
        val shown = last[0]
        val descriptive = shown.detail != null
        // A capsule for short hints; a rounded card when there is an explanation to read.
        val shape = RoundedCornerShape(if (descriptive) 22.dp else 50.dp)
        val accent = when (shown.severity) { HintSeverity.ERROR -> Red; HintSeverity.WARNING -> Amber; HintSeverity.INFO -> null }
        Row(
            Modifier.padding(horizontal = 20.dp).widthIn(max = 360.dp).animateContentSize(spring(dampingRatio = 0.85f, stiffness = 400f))
                .clip(shape).background(Color(0xCC141416))
                .border(if (accent != null) 1.dp else 0.5.dp, accent?.copy(alpha = 0.55f) ?: Color(0x2EFFFFFF), shape)
                .padding(start = 14.dp, end = 18.dp, top = if (descriptive) 12.dp else 10.dp, bottom = if (descriptive) 12.dp else 10.dp),
            verticalAlignment = if (descriptive) Alignment.Top else Alignment.CenterVertically,
        ) {
            if (accent != null) SeverityGlyph(shown.severity, accent, Modifier.padding(top = if (descriptive) 1.dp else 0.dp))
            else StatusGlyph(status)
            Spacer(Modifier.width(10.dp))
            AnimatedContent(
                targetState = shown,
                transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(120)) },
            ) { h ->
                Column {
                    Text(h.title, color = White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = titleSpacing)
                    if (h.detail != null) {
                        Text(h.detail, color = White.copy(alpha = 0.72f), fontSize = 13.sp, lineHeight = if (rtl) 20.sp else 17.sp, letterSpacing = detailSpacing, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
        }
    }
}

/** Warning triangle (amber) or error disc with an exclamation mark (red). */
@Composable
private fun SeverityGlyph(severity: HintSeverity, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(18.dp)) {
        val w = size.width
        if (severity == HintSeverity.ERROR) {
            drawCircle(color, w / 2f)
        } else {
            val tri = Path().apply { moveTo(w / 2f, w * 0.06f); lineTo(w * 0.97f, w * 0.9f); lineTo(w * 0.03f, w * 0.9f); close() }
            drawPath(tri, color, style = Stroke(width = w * 0.06f, join = StrokeJoin.Round))
            drawPath(tri, color)
        }
        val ink = if (severity == HintSeverity.ERROR) White else Color(0xFF1C1C1E)
        val top = if (severity == HintSeverity.ERROR) w * 0.24f else w * 0.36f
        val bottom = if (severity == HintSeverity.ERROR) w * 0.58f else w * 0.66f
        drawLine(ink, Offset(w / 2f, top), Offset(w / 2f, bottom), strokeWidth = w * 0.13f, cap = StrokeCap.Round)
        drawCircle(ink, w * 0.075f, Offset(w / 2f, if (severity == HintSeverity.ERROR) w * 0.76f else w * 0.79f))
    }
}

/** Small indicator left of the hint: stability ring, activity spinner or state dot. */
@Composable
private fun StatusGlyph(status: ScannerStatus) {
    val color = stateColor(status.state)
    val busy = status.state == ScannerState.CAPTURING || status.state == ScannerState.PROCESSING
    val stabilising = status.state == ScannerState.DOCUMENT_UNSTABLE || status.state == ScannerState.READY_TO_CAPTURE
    if (busy) return Spinner()
    val progress by animateFloatAsState(if (status.state == ScannerState.READY_TO_CAPTURE) 1f else status.stabilityProgress, tween(160))
    Canvas(Modifier.size(16.dp)) {
        val stroke = 2.2.dp.toPx()
        val inset = stroke / 2
        val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
        val topLeft = Offset(inset, inset)
        when {
            stabilising -> {
                drawArc(White.copy(alpha = 0.25f), 0f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
                drawArc(color, -90f, 360f * progress, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            }
            else -> drawCircle(color, size.minDimension * 0.28f)
        }
    }
}

/** Activity spinner; its infinite animation exists only while it is shown. */
@Composable
private fun Spinner() {
    val spin by rememberInfiniteTransition().animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart))
    Canvas(Modifier.size(16.dp)) {
        val stroke = 2.2.dp.toPx()
        val inset = stroke / 2
        val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
        val topLeft = Offset(inset, inset)
        drawArc(White.copy(alpha = 0.25f), 0f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
        drawArc(White, spin - 90f, 100f, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
    }
}

/** True when the first strong character of [text] is right-to-left (Arabic, Hebrew...). */
internal fun isRtlText(text: String): Boolean {
    for (c in text) {
        val code = c.code
        if (code in 0x0590..0x08FF || code in 0xFB1D..0xFDFF || code in 0xFE70..0xFEFF) return true
        if (c.isLetter()) return false
    }
    return false
}

// endregion

// region Debug outline

@Composable
private fun DebugOutline(d: DocumentDetectionResult) {
    Canvas(Modifier.fillMaxSize()) {
        val fw = d.frameWidth.toFloat(); val fh = d.frameHeight.toFloat()
        val scale = max(size.width / fw, size.height / fh)
        val dx = (size.width - fw * scale) / 2f; val dy = (size.height - fh * scale) / 2f
        fun map(i: Int) = Offset(d.corners[i].x * fw * scale + dx, d.corners[i].y * fh * scale + dy)
        val path = Path().apply {
            moveTo(map(0).x, map(0).y)
            for (i in 1..3) lineTo(map(i).x, map(i).y)
            close()
        }
        drawPath(path, Color(0xFF0A84FF), style = Stroke(width = 1.5.dp.toPx()))
        drawCircle(Color(0xFFFF453A), radius = 4.dp.toPx(), center = map(0)) // document top-left
    }
}

// endregion

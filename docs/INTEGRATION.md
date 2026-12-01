# Integration guide

## Dependencies

Modules are Gradle projects in this repository (publishing to a Maven repository is not set up yet).

| Need | Depend on |
|---|---|
| Core only (your own camera / gallery images) | `vision-core` |
| + OpenCV acceleration on Android | `vision-opencv` |
| + ready-made camera drivers | `vision-camera` |
| + Compose scanner screen | `vision-ui` |

Android: `minSdk 24`, camera permission declared by the host app. iOS: `NSCameraUsageDescription`.

## Configuration

```kotlin
val scanner = EgyptianIdScanner.create {
    documentProfile = EgyptianNidProfile
    visionBackend = OpenCvVisionBackend.orFallback()  // Android only; omit for the Kotlin backend
    detection {
        minimumConfidence = 0.55f
        detectFront = true
        detectBack = true
    }
    autoCapture {
        enabled = true
        requireStableFrames = 6
        stabilityThreshold = 0.012f       // fraction of frame diagonal per frame
    }
    imageProcessing {
        autoCrop = true
        perspectiveCorrection = true
        enhancement = true                // white balance + contrast + mild sharpen
    }
    quality {
        minimumSharpness = 0.45f
        detectBlur = true
        detectGlare = true
        requireCompleteDocument = true
    }
    output {
        format = OutputFormat.JPEG        // or PNG
        jpegQuality = 92
        maxOutputWidth = 1280
        keepOriginal = false
        padding = 0.04f                   // margin around the card (fraction of card width per side); 0 = tight crop
        paddingColor = 0xFFFFFFFF.toInt() // fill where the margin falls outside the photo
    }
}
```

Every field is also available on the immutable `ScannerConfig` data classes (`EgyptianIdScanner.create(config)`).

### Output image and padding

`ProcessedDocument.image` is the perspective-corrected card plus a margin of `padding` × card width on
every side (default 4%), so the card's edges and rounded corners are never clipped. The margin shows
the real surroundings from the photo; parts outside the photo are filled with `paddingColor`.
`ProcessedDocument.cardBounds` gives the card's rectangle inside the image (pixels) if you need a tight
crop.

## Option A — ready-made camera (Android)

```kotlin
val camera = AndroidCameraScanner(context, lifecycleOwner, scanner, previewView, requiredSide = DocumentSide.FRONT)
camera.startScanning(
    onStateChanged = { status -> hint.text = myStrings(status.feedback) },
    onDocumentDetected = { d -> /* optional */ },
    onResult = { result ->
        when (result) {
            is ScanResult.Success -> upload(result.document.image).also { result.document.wipe() }
            is ScanResult.Failure -> showError(result.error)
        }
    },
)
// later: camera.restart() to scan the back side, camera.stop() when leaving the screen
```

The camera is bound to the lifecycle: it pauses in the background and resumes automatically.
Missing permission is reported as `ScanError.PermissionDenied`; a missing/busy camera as
`ScanError.CameraUnavailable`.

## Option A — Compose (Android & iOS)

```kotlin
VisionScannerView(
    scanner = scanner,
    requiredSide = null,
    showDebugCorners = BuildConfig.DEBUG,   // development aid only
    onResult = { result -> ... },
)
```

The built-in `ScannerOverlay` is AR-style: it tracks the detected card itself (no guide rectangle),
with corners smoothed per display frame, the surroundings dimmed, corner brackets that turn amber on a
quality problem and green when locked, a scan sweep while the card stabilises, a flash on capture and
a check mark on success, plus a status capsule with a stability ring. Problems expand the capsule into
a descriptive message (what is wrong + what to do): amber for fixable quality issues, red for errors.
The wrong side shows a red highlight that shakes once, a ghost card flipping over and a flip badge
("This is the front of your ID · Turn the card over to scan the back.").

**Arabic and English are built in.** The hint capsule (`ScannerOverlay`, `NationalIdCameraView`) and the
contract scanner screens (`A4ContractScannerView`, `A4CameraScreen`, `A4ReviewScreen`) follow the app's
language: `ScannerLanguage.system()` reads the app locale on Android (per-app language included) and
`Bundle.main.preferredLocalizations` on iOS (so Arabic appears when the app ships an Arabic
localization). Arabic text is laid out right to left (capsule glyph on the right, mirrored contract screens,
Arabic-Indic digits, Arabic plurals), even inside an app laid out left to right. Force a language with
`hint = localizedScanHint(ScannerLanguage.ARABIC)` or `A4ContractScannerView(..., language = ScannerLanguage.ARABIC)`.
`ScanError.message` / `ContractScannerError.message` stay English for logs; show `scanErrorText(error, language)` /
`errorText(error, language)` to users.

Other languages: `hint = { status -> ScanHint(title, detail, severityOf(status.feedback)) }`
(`defaultScanHint` is the English text), or `showDocumentHighlight = false` to keep only the capsule.

Testing without a camera (emulator / iOS Simulator): `SimulatedScannerView(scanner, photoBytes, onResult)`
replays a still photo as a hand-held live feed through a real scan session and the same overlay
(iOS: `SimulatedScannerViewControllerKt.SimulatedScannerViewController`). Not for production.

## Option A — iOS (Swift)

```swift
let vc = VisionScannerViewControllerKt.VisionScannerViewController(
    scanner: VisionScannerViewControllerKt.createDefaultScanner(),
    requiredSide: nil, showDebugCorners: false) { result in ... }
```

or without Compose: `IosCameraScanner(scanner:...)` + its `previewLayer`. See `sample-ios/`.

## Scene checks: darkness, camera shake, photos of a screen

The live ID scan explains *why* nothing is happening, in English or Arabic:

| Situation | Hint (`ScanFeedback`) | Config (`QualityConfig`) |
|---|---|---|
| Camera picture too dark, even without a card in view | `TOO_DARK` | `darkFrameLuma` (40; 0 = off) |
| Camera shaking (whole picture moving between frames; exposure changes ignored) | `TOO_SHAKY` "Hold the phone steady" | `shakeThreshold` (9; 0 = off) |
| Card shown on a laptop / phone / tablet screen (moiré / pixel grid) | `SCREEN_DETECTED` "Use the physical card" (red) | `detectScreen`, `screenPatternThreshold` (0.5) |

A screen needs two consecutive measurements before the hint shows, and auto-capture never fires on
it. A shutter capture of a screen fails with `NationalIdCaptureFailure.SCREEN_DETECTED`
(`NationalIdCaptureOptions.rejectScreen = false` to allow it). Each capture's `quality.screenScore`
(0–1) and `QualityIssue.SCREEN` are reported too.

The screen check is a **heuristic** tested on synthetic cards and patterns only: printed cards scored
≤ 0.23, screen patterns ≥ 0.56 (fine pixel grids at 4 % contrast, broad moiré bands from 8 %).
Measure `screenScore` on real captures (your cards and your users' screens) before relying on it to
block; a screen too far away, or a very high-density display, may leave no measurable pattern.

## Low-end and old devices (national ID capture)

`rememberNationalIdCaptureController(performanceMode = NationalIdPerformanceMode.AUTO)` (the default)
uses the **lightweight** live check on low-end devices and in battery saver / Low Power Mode (Android:
low-RAM device, ≤ 3 GB RAM, ≤ 4 cores or Android 7, never on media performance class R+; iOS: ≤ 2.5 GB
RAM). On other phones it starts in standard mode and **switches to lightweight by itself** when frames
turn out slow (smoothed analysis time ≥ 70 ms after a short warm-up): budget phones with plenty of RAM
but a slow CPU. Force a mode with `STANDARD` / `LIGHTWEIGHT`; `controller.isLightweight` (observable
from Compose) tells which one is active.

Lightweight mode: 640×480 analysis stream and a ≤ 1280×960 preview on Android (chosen when the camera
starts, so a runtime switch keeps the stream), analysis paced to ≤ 15 fps leaving a third of the CPU to
the preview / UI, 3 outline candidates per frame, the quality check on every 4th frame, 3 steady frames
to auto-capture, and lighter overlay drawing. The captured still and its processing are unchanged.

All devices: the "steady" allowance is per 33 ms, so frames that arrive further apart may move
proportionally more (up to 3×) and a steady hand counts as steady at any frame rate; frames are skipped
*before* they are copied when the pacing, a capture or `active = false` says so; the AR overlay stops
redrawing while no card is in view.

Output: `NationalIdCaptureOptions.jpegQuality` defaults to 95. With `maxBytes` (500 KB by default, so quality 95 normally fits as is) a
capture that would be larger is re-encoded straight from the in-memory pixels at the highest of
92/85/78/70/60 that fits (then 15 % smaller steps), without an encode → decode round trip.

## Option B — images from your own camera or gallery

```kotlin
val result: ScanResult = scanner.processImage(jpegBytes)          // suspend, Dispatchers.Default
val result2 = scanner.processImage(rgbImage)                      // decoded upright pixels
```

## Live frames from your own camera

```kotlin
val session = scanner.createSession(scope)
session.start()
// on your analysis thread, for every frame (keep-only-latest):
session.analyzeFrame(LumaFrame(width, height, yPlane, rowStride, rotationDegrees))
// when session.captureRequests emits: take a still and call
session.onCaptured(jpegBytes)            // or session.onCaptureFailed(reason)
session.results.collect { ... }
```

## Low-level APIs

- `scanner.newDetector().detect(source)` → `DetectionOutcome` (corners in pixels, classification, stage timings)
- `QuadDetector`, `CornerRefiner`, `KotlinPerspectiveWarper`, `EgyptianNidClassifier`, `QualityMetrics`,
  `ImageEnhancer` are public and independently usable.

## Handling the output securely

See [SECURITY.md](SECURITY.md): keep images in memory, call `ProcessedDocument.wipe()` when done,
use `FLAG_SECURE` on screens that display IDs, and never log or persist images unencrypted.

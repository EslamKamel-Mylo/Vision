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

Localise with `hint = { status -> ScanHint(title, detail, severityOf(status.feedback)) }`
(`defaultScanHint` is the English default), or `showDocumentHighlight = false` to keep only the capsule.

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

## Low-end and old devices (national ID capture)

`rememberNationalIdCaptureController(performanceMode = NationalIdPerformanceMode.AUTO)` (the default)
switches the live card check to **lightweight** mode on low-end devices and in battery saver / Low Power
Mode. Android: low-RAM device, ≤ 3 GB RAM, ≤ 4 cores or Android 7 (never on media performance class R+);
iOS: ≤ 2.5 GB RAM (iPhone 8 and older). Force it with `STANDARD` / `LIGHTWEIGHT`;
`controller.isLightweight` tells which one is active.

Lightweight mode: 640×480 analysis stream (analysed at the same 640 px as the default 1280×960 one) and a
≤ 1280×960 preview on Android, analysis paced to ≈ 10 fps with the CPU idle at least half the time,
3 outline candidates per frame, the quality check on every 4th frame, 4 steady frames to auto-capture,
and lighter overlay drawing. The captured still and its processing are unchanged.

All devices: frames are skipped *before* they are copied when the pacing, a capture or `active = false`
says so, and the AR overlay stops redrawing while no card is in view.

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

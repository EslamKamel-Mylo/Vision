# Vision — Egyptian National ID Scanner SDK (Kotlin Multiplatform)

**Vision** is an on-device SDK that finds an Egyptian National ID **anywhere** in the camera frame, identifies the
four corners and the side (front/back), checks completeness and image quality, waits until the
card is steady, **captures automatically**, and returns a perspective-corrected, cropped,
orientation-normalised image with metadata. No guide rectangle, no shutter button, no network.

| Module | Platforms | Contents |
|---|---|---|
| `vision-core` | Android, iOS, JVM | Public API, models, config DSL, detection engine (pure Kotlin), classification, quality, auto-capture state machine, live `ScanSession`, cropping/enhancement, codecs |
| `vision-opencv` | Android | OpenCV backend (Canny/Sobel/warp) plugged into the same engine |
| `vision-camera` | Android (CameraX), iOS (AVFoundation) | Ready-made camera drivers (`AndroidCameraScanner`, `IosCameraScanner`) |
| `vision-ui` | Android, iOS (Compose Multiplatform) | Optional `VisionScannerView` + overlay; iOS framework `MyloVision` |
| `vision-a4` | Android, iOS, JVM | **A4 contract scanner** (separate product, no ID code): A4 page detection — Phase 1 of [docs/A4_SCANNER_PLAN.md](docs/A4_SCANNER_PLAN.md) |
| `vision-documents` | Android, iOS, JVM | **Integration facade** for apps with their own camera/UI: one API for national IDs and A4 pages (live analyzer, crop, size-budgeted encoding). Published to Maven; see [docs/MYLO_WORKSPACE_INTEGRATION.md](docs/MYLO_WORKSPACE_INTEGRATION.md) |
| `vision-nid-capture` | Android (CameraX), iOS (AVFoundation) (Compose Multiplatform) | **Drop-in NID capture** for screens with their own chrome: `NationalIdCameraView` (preview + the sample's AR overlay, same `ScanSession` engine) + `rememberNationalIdCaptureController().capture()` → cropped `ImageBitmap`. Published to Maven; made for mylo-workspace's `CaptureNationalID` ([guide](docs/MYLO_WORKSPACE_INTEGRATION.md)) |
| `sample-android` | Android | Demo app: permission, live scan, debug corners, result + quality, retry, share, gallery |
| `sample-ios` | iOS | Xcode project `VisionSample.xcodeproj`: live scan (device) + photo test (Simulator); builds the Kotlin framework automatically |

**Naming:** Gradle modules are `vision-*` and packages `com.mylo.vision.*`. On iOS the framework is
called **`MyloVision`** because Apple already ships a system framework named `Vision`; using the same
name would clash in any app that imports both.

## Quick start (Android)

```kotlin
val scanner = EgyptianIdScanner.create {
    visionBackend = OpenCvVisionBackend.orFallback()   // optional, Kotlin backend otherwise
    detection { minimumConfidence = 0.6f }
    autoCapture { requireStableFrames = 6 }
}

// Option A — ready-made camera + auto-capture
AndroidCameraScanner(context, lifecycleOwner, scanner, previewView).startScanning(
    onStateChanged = { status -> /* status.state, status.feedback */ },
    onDocumentDetected = { detection -> /* corners, side, quality */ },
    onResult = { result -> /* ScanResult.Success(document) / Failure(error) */ },
)

// Option B — your own camera / gallery
val result = scanner.processImage(jpegBytes)
```

Compose: `VisionScannerView(scanner, onResult = { ... })`. Full guide: [docs/INTEGRATION.md](docs/INTEGRATION.md).

## Status (measured, not estimated)

- Real hand-held photos (14 cards × front/back, phones held over floors/tables, fingers on edges):
  **28/28 detected, 28/28 sides correct**; `processImage` succeeds on 26/28, the other two are
  rejected for genuine blur and a reflection streak.
- 16 newer samples (dim rooms, white-on-white, wood grain, gallery screenshots, pre-cropped scans):
  **16/16 detected, 16/16 sides correct** (previously 10/16); `processImage` succeeds on 9/16 (previously 4/16),
  the rest are rejected for genuine blur (4), a card cut by the frame edge (2) or a card touching the edge (1).
- 6 more samples (light clothing, washed-out print, white card close-up on a white table, a shadow
  across the ID row): 5/6 detected, 4/6 captured with the whole card outlined; one badly faded front is
  missed and one overexposed back is rejected for glare.
- Outlines cutting through a card back (barcode only, barcode + a strip of text) are no longer accepted:
  the synthetic cut test passes on all 50 distinct photos (it failed on 7 before).
- Reference scans composited on synthetic backgrounds with perspective and rotations (0–170°):
  10/10 detected, corner error ≤ 0.6 px.
- Emulator (arm64, not a phone): live detection ≈ 38 ms/frame with OpenCV, ≈ 44 ms with Kotlin.
  See [docs/BENCHMARKS.md](docs/BENCHMARKS.md); real-device numbers are still to be collected.
- Unit + image tests: `./gradlew :vision-core:jvmTest` (dataset tests need
  `-Pnid.dataset.dir=<folder>`; real ID images are never stored in the repo).

Docs: [Architecture](docs/ARCHITECTURE.md) · [Integration](docs/INTEGRATION.md) ·
[Calibration](docs/CALIBRATION.md) · [Benchmarks](docs/BENCHMARKS.md) · [Security & privacy](docs/SECURITY.md) ·
[Known limitations](docs/LIMITATIONS.md)

## SDK levels & toolchain

| Item | Value | Why |
|---|---|---|
| `compileSdk` / `targetSdk` | 36 (Android 16) | Highest level supported by AGP 8.10; keeps up with Google Play's yearly target-API rule. API 37 is installed locally but needs a newer AGP. |
| `minSdk` | 24 (Android 7.0) | Every dependency allows it (merged manifests: core/camera/ui/opencv = 24; OpenCV AAR 21; CameraX 1.5 and Compose fit). Covers practically all active devices. |
| AGP / Gradle | 8.10.0 / 8.11.1 | |
| Kotlin / Compose Multiplatform | 2.2.21 / 1.9.0 | |
| JDK toolchain | 17 | |
| CameraX / OpenCV / coroutines | 1.5.2 / 4.12.0 (Maven Central AAR) / 1.10.2 | |
| Xcode | 26.6 (Kotlin/Native compiles and links the `MyloVision` framework) | |

**APK size.** The OpenCV AAR bundles native libraries for 4 ABIs (~135 MB). The sample keeps
`arm64-v8a` + `armeabi-v7a` only (release APK 41.6 MB, minified); ship an App Bundle so each device
downloads one ABI (~24 MB of OpenCV on arm64). To go further, build OpenCV with only `core` +
`imgproc`, or drop `vision-opencv` and use the portable Kotlin backend (no native code, ~15 % slower
live detection on the emulator). `vision-opencv` ships consumer R8 rules for OpenCV's JNI classes.

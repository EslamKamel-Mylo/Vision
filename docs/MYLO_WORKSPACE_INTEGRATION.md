# Using the Vision SDK in mylo-workspace

This guide maps mylo-workspace's document captures to the SDK. The SDK side is ready; **nothing in
mylo-workspace has been changed**. Everything below is what the app would do to adopt it.

## NID check screen: `vision-nid-capture` (drop-in)

`nationalidcheck/.../type/CaptureNationalID.kt` can use the SDK with **no change to its signature, events,
state or ViewModel**. Since 0.2.0 it runs the same engine (`ScanSession`) and the same AR overlay as the
SDK's sample scanner: the card is highlighted where it really is, the surroundings dim, a scan sweep runs
while it steadies, a flash on capture, a check on success, and a flipping ghost card on the wrong side. The module `vision-nid-capture` replaces exactly the screen's `CameraView` +
`controller.capturePhoto` pair; the app keeps its own chrome (`NationalIdPlaceHolder`, title, close,
shutter button, flip animation, `CompletedNationalIdPlaceHolder`, shutter sound, test override).
A ready-to-copy version of the file is in [mylo-workspace/CaptureNationalID.kt](mylo-workspace/CaptureNationalID.kt).

| Screen today | SDK |
|---|---|
| input `state.type` (front / back / completed) | `side = NationalIdSide.FRONT/BACK`, `active = type !is CaptureNationalIDCompleted && !isCaptureImages` |
| input `state.showDetectionOverlay`, `isPortrait` | `showDetectionOverlay`, `isPortrait` (only a fallback: both platforms follow the real screen orientation) |
| `detectionOverlayPainter` + `detectionOverlayTint` (bounding box) | AR highlight on the card's **real corners** (system green / amber / red) |
| — | hint pill (e.g. "This is the back of your ID"): `showHints = true`, `hintsPadding = PaddingValues(top = <header height + 12>.dp)` to sit below the screen's header, localise with `hint = { status -> ScanHint(...) }` |
| `onDocumentDetected(Boolean)` | `onDocumentDetected(Boolean)` |
| shutter → `StartCapture` → `controller.capturePhoto` | shutter → `controller.capture()` → `onCaptureStarted` (play sound, send `StartCapture`) |
| `CameraResult.Success(previewImage)` → `CaptureFrontID/CaptureBackID(imagePreview)` | `onCaptured(capture)` → same events with `capture.image` (`ImageBitmap`), **cropped + perspective-corrected** |
| `CameraResult.Error` → `printStackTrace()` | `onCaptureFailed(failure)` (camera error / not ready) |

Behaviour:
- A shutter press always yields an image (lenient processing): if no card outline is found the full
  photo is returned (`capture.isCropped = false`). Quality problems are reported in
  `capture.qualityIssues`, never blocking. Capture = one decode (≤ 2560 px) + one JPEG encode (card
  1280 px wide, quality 95), re-encoded only if it exceeds `maxBytes` (500 KB by default).
- The side is checked: `capture.isWrongSide` tells you if the officer shot the other side. Set
  `NationalIdCaptureOptions(rejectWrongSide = true)` to fail such captures instead (then the ViewModel
  needs a "capture failed" event to re-enable the button — today `isCaptureImages` stays `true` after an error).
- `NationalIdCaptureOptions(autoCapture = true)` adds hands-free capture once the card is steady and
  sharp. Auto-captures are strict (a blurry still is dropped and scanning continues) and call
  `onCaptureStarted` + `onCaptured` only on success, so the ViewModel is unchanged.
- Share one scanner app-wide: `rememberNationalIdCaptureController(scanner = koinInject())` with a Koin
  `single { EgyptianIdScanner.create() }`.
- `capture.bytes` is the same image already encoded within 500 KB (`NationalIdCaptureOptions.maxBytes`); the ViewModel's
  `toJpegBase64(MAX_IMAGE_SIZE_KB)` keeps working on `capture.image` as before.
- **Portrait and landscape (tablets):** analysis, overlay and the captured still follow the screen
  orientation live on both platforms — Android tracks the display rotation (including 180° flips that do
  not recreate the Activity); iOS reads the window scene's interface orientation (all four on iPad).
- Android needs the CAMERA permission granted before the screen shows (the app already does this);
  iOS asks on first use.

Dependency (presentation module `features/nationalidcheck/presentation/build.gradle.kts`, `commonMain`):

```kotlin
implementation("com.mylo.vision:vision-nid-capture:0.6.0")   // brings vision-ui, vision-camera, vision-core
```

plus the GitHub Packages repository in `settings.gradle.kts` (see [Getting the dependency](#getting-the-dependency)).

Verified: a throwaway consumer with the workspace toolchain (Gradle 9.3.1, AGP 9.1.1, Kotlin 2.3.21,
Compose Multiplatform 1.9.0, `android.builtInKotlin=false`, `android.newDsl=false`, JVM 11) compiled the
rewritten screen against `vision-nid-capture:0.2.1`: Android release AAR built and an
`iosSimulatorArm64` static framework linked. Not yet run on a device.

## Upload docs screen (KYC, C1, C2, PN): `vision-a4-ui` `ContractPageCameraView` (drop-in)

`uploaddocs/.../type/CaptureDocs.kt` uses the contract scanner with **no change to its signature, events,
state or ViewModel**, the same way the NID screen uses `vision-nid-capture`. `ContractPageCameraView`
replaces the screen's `CameraView` + `controller.capturePhoto` pair only; the app keeps its chrome
(`DocumentCaptureContent`: header, attempts, rounded camera box, shutter, preview with send / recapture,
shutter sound).

Changes in mylo-workspace (3 files; verified: `:features:uploaddocs:presentation` compiles for Android and iosSimulatorArm64 against the SDK):
1. `type/CaptureDocs.kt` → replace with [mylo-workspace/CaptureDocs.kt](mylo-workspace/CaptureDocs.kt).
2. `component/DocumentCaptureContent.kt` → [mylo-workspace/DocumentCaptureContent.diff](mylo-workspace/DocumentCaptureContent.diff):
   its `controller: CameraController` + `showDetectionOverlay` parameters become a `camera` slot
   (`@Composable (Modifier, onDocumentDetected) -> Unit`); one `CameraView(...)` call becomes `camera(...)`.
3. `features/uploaddocs/presentation/build.gradle.kts` (`commonMain`):
   `implementation("com.mylo.vision:vision-a4-ui:0.6.0")` (brings vision-a4, vision-ui, vision-core),
   plus the GitHub Packages repository (see [Getting the dependency](#getting-the-dependency)).

| Screen today | SDK |
|---|---|
| `state.currentContractPage` (KYC / Page1 / Page2 / PN / NationalId) | `document = KYC / C1 / C2 / PN` (`ContractDocumentTypes`); NationalId → `null` (any sheet, not checked) |
| `state.isTestCardDetectionMode` | `showDetectionOverlay` (AR highlight on the sheet's real corners) |
| `DocumentDetectionAspect.A4` bounding box | four real corners, completeness, quality, steadiness |
| `onDocumentDetected(Boolean)` → "document not in frame" text | same callback, same text |
| shutter → `StartCapture` → `capturePhoto` | shutter → `controller.capture()` → `onCaptureStarted` (sound + `StartCapture`) |
| — | hands-free capture once the sheet is steady (also → `onCaptureStarted`) |
| `CameraResult.Success(previewImage)` → preview → `CaptureContractPage(image)` | `onCaptured(capture)` → same preview with `capture.image`: **cropped to the sheet, perspective-corrected, enhanced** |
| — | `onCaptureRejected(error)` → `CancelContractPageCapture` (re-enables the shutter; scanning goes on) |

Behaviour:
- **Right document per step:** the page in view is recognised live. The KYC step does not auto-capture
  the contract or the PN (the hint names the document in view: "This is the promissory note"); a shutter
  photo of the wrong document is refused (`ContractScannerError.WrongDocument`).
- **Blur:** an auto-capture whose photo is blurry, even in one part of the sheet (hand shake, a corner out
  of focus), is dropped and taken again. A shutter capture is always kept (quality issues in `capture.quality`).
- A shutter capture with no sheet outline keeps the whole photo (`capture.isCropped = false`).
- Pages come out at 2048 px on the long side (`A4ContractScannerConfig(maxOutputLongSide = 2048)` in the
  drop-in), the size `toPngByteArray()` caps uploads to, so the upload path is unchanged. `capture.bytes`
  is the same page as JPEG (≤ 1 MB) if the upload ever moves to bytes.
- Hints follow the app language (Arabic / English) and sit at the top of the camera box (`hintsPadding`).
- Android needs the CAMERA permission before the screen shows (the app already does this); iOS asks on first use.

## What the app needs and what the SDK provides

| mylo-workspace today | SDK |
|---|---|
| `core:camera` `DocumentDetectionAspect { A4, CARD }` | `DocumentKind.A4_PAGE` / `DocumentKind.NATIONAL_ID` |
| Android: `ContractDocumentAnalyzer` (bright-blob bounding box, every 3rd frame) | `LiveDocumentAnalyzer.analyze(LumaFrame)`: four corners, completeness, quality, stability, ID side, auto-capture signal |
| iOS: detection/overlay/crop parameters ignored | Same analyzer on the NV12 Y plane, same behaviour as Android |
| `cropBitmapToBounds`: axis-aligned crop, no perspective correction | `DocumentScanner.process(bytes, kind, options)`: re-detects on the full-resolution photo, refines corners, perspective-corrects to exact card / A4 proportions |
| Manual shutter only | Manual shutter + optional auto-capture (`shouldCapture`), duplicate-page guard for A4 |
| `toJpegByteArray(250 KB)`, `toPngByteArray()` (≤ 1.9 MB), rescan JPEG ≤ 1800 KB | `OutputSpec(format, maxBytes, maxLongSide)`: quality stepped down, then downscaled, until under `maxBytes` |
| `List<ImageBitmap>.toPdfByteArray()` (card KYC) | `PdfExporter().exportImages(List<ByteArray>)`: one A4 page per image, JPEG embedded without re-encoding, streams to file if needed |
| Server-side OCR of the NID | The SDK has no OCR; it only detects, checks the side and crops |
| CameraX `ImageAnalysis` with no resolution set (CameraX default 640×480) | Supported: live "big enough" checks are relative to the frame (A4: page ≥ 50 % of the frame's long side; ID: ≥ 45 % of the short side on small streams) |

## Build compatibility (verified)

A throwaway consumer project with the workspace toolchain — Gradle 9.3.1, AGP 9.1.1,
Kotlin 2.3.21, `com.android.library` + `androidTarget`, `android.builtInKotlin=false`,
`android.newDsl=false`, JVM 11, minSdk 24, static iOS frameworks — compiled against the published
`vision-documents:0.1.0`: Android release AAR built (including a CameraX `ImageAnalysis.Analyzer`
using the SDK), `iosArm64` compiled and an `iosSimulatorArm64` framework linked.

- The SDK emits **JVM 11 bytecode** (so the app, which targets JVM 11, can inline SDK code).
- The SDK is built with Kotlin 2.2.21 / coroutines 1.10.2; Kotlin 2.3 reads those libraries and
  Gradle resolves coroutines to the app's 1.11.0.
- On iOS the SDK is compiled into the app's existing `ComposeApp` static framework: no second
  framework, no CocoaPods/SPM.
- Not used by the app and not needed: `vision-opencv` (+≈ 24 MB native code per ABI), `vision-ui`,
  `vision-camera`, `vision-a4-ui` — except that `vision-nid-capture` (the drop-in NID screen above) brings `vision-ui` and `vision-camera` for the AR overlay.

## Getting the dependency

The SDK is published to GitHub Packages: `https://maven.pkg.github.com/EslamKamel-Mylo/Vision`
(group `com.mylo.vision`). Add the repository next to the workspace's other GitHub Packages in
`settings.gradle.kts` → `dependencyResolutionManagement.repositories`, with the same credentials:

```kotlin
maven("https://maven.pkg.github.com/EslamKamel-Mylo/Vision") {
    credentials {
        username = localProperties.getProperty("GIT_USERNAME") ?: System.getenv("GITHUB_USERNAME")
        password = localProperties.getProperty("GIT_TOKEN") ?: System.getenv("GITHUB_TOKEN")
    }
    content { includeGroup("com.mylo.vision") }
}
```

The token needs `read:packages` and access to the `EslamKamel-Mylo/Vision` repository (GitHub Packages
requires a token even for public packages). Then depend on what you need:

```kotlin
implementation("com.mylo.vision:vision-nid-capture:0.6.0")  // drop-in NID screen with AR (brings vision-ui, vision-camera, vision-core)
implementation("com.mylo.vision:vision-documents:0.6.0")    // facade for the other flows (brings vision-core, vision-a4)
implementation("com.mylo.vision:vision-a4-ui:0.6.0")       // drop-in contract page camera (brings vision-a4, vision-ui, vision-core)
```

**Releasing a new version** (SDK repo): push a tag `vX.Y.Z` — the *Publish SDK to GitHub Packages*
workflow builds on macOS (needed for the iOS artifacts) and publishes `vision-core`, `vision-camera`,
`vision-ui`, `vision-a4`, `vision-a4-ui`, `vision-documents` and `vision-nid-capture` as `X.Y.Z`. Running the workflow manually publishes the
`vision.version` in `gradle.properties`. A version can be published only once.

Local testing without publishing: `./gradlew publishToMavenLocal` and `mavenLocal()` in the app.

## API

```kotlin
val scanner = DocumentScanner()        // thread-safe; one per app (e.g. Koin single)

// Live frames (one analyzer per capture step, used from the analysis thread)
val analyzer = scanner.newLiveAnalyzer(DocumentKind.NATIONAL_ID, expectedSide = DocumentSide.FRONT, autoCapture = true)
val state = analyzer.analyze(LumaFrame(width, height, yPlane, rowStride, rotationDegrees))
// state.isDetected, isComplete, corners (normalized upright), boundingBox, side, hint,
// qualityProblems, stabilityProgress, isReadyToCapture, shouldCapture (true once)

// After the still was taken / handled
analyzer.onCaptureHandled(accepted = true)

// Full-resolution still -> cropped, size-bounded bytes
val result = scanner.process(photoBytes, DocumentKind.NATIONAL_ID, CaptureOptions(
    output = OutputSpec(EncodedFormat.JPEG, maxBytes = 250 * 1024),
    expectedSide = DocumentSide.FRONT,
    manual = true,                     // the officer pressed the shutter
))
when (result) {
    is DocumentCaptureResult.Success -> result.image   // JPEG bytes; result.isCropped, side, qualityProblems
    is DocumentCaptureResult.Failure -> result.reason  // NO_DOCUMENT, WRONG_SIDE, LOW_QUALITY, INCOMPLETE, ...
}
```

### Padding (like the ID output)

Both document kinds return the document with a margin of real surroundings, perspective-corrected
with it (ID: `ScannerConfig.output.padding`, default 4 % of the card width; A4: `A4CropConfig.padding`,
default 4 % of the page's short side; outside the photo the margin is white).
`DocumentCaptureResult.Success.documentBounds` gives the document's rectangle inside `image` (in output
pixels) for a tight crop or an outline. Set the padding to 0 for a tight crop.

### Manual vs automatic captures

- **Automatic** (`manual = false`): strict. Low quality, incomplete or no document → `Failure`.
- **Manual** (`manual = true`): never blocks the officer. Quality problems are reported in
  `qualityProblems` instead of failing; if no outline is found the whole photo is returned with
  `isCropped = false`. `WRONG_SIDE` still fails when the side is clearly the other one (an
  undeterminable side is accepted).

## Mapping each capture flow

The app's boundary everywhere is `ImageBitmap` (`CameraResult.Success(previewImage)`,
`onCaptured: (ImageBitmap) -> Unit`). `core:camera` can keep it: take the still as bytes, run
`scanner.process`, then `bytes.toImageBitmap()` (already in `core:camera`). ViewModels, events and
upload use cases do not need to change.

| Flow (workspace file) | Kind | Suggested options | Then |
|---|---|---|---|
| NID check front/back (`nationalidcheck/.../CaptureNationalID.kt`) | `NATIONAL_ID` | use `vision-nid-capture` (section above) | the existing base64 upload + server OCR |
| Card linking/replacement NID (`cards/.../CaptureCardNidDocument.kt`) | `NATIONAL_ID` | same | `RunCardNidOcrUseCase` |
| Upload docs: KYC, contract p1/p2, PN (`uploaddocs/.../CaptureDocs.kt`) | A4 contract page | use `vision-a4-ui` `ContractPageCameraView` (section above) | `UploadDocsUseCase` / rescan upload, unchanged |
| Card KYC pages incl. NID photocopy (`cards/.../CaptureCardKycPage.kt`) | `A4_PAGE` | `OutputSpec(JPEG, maxLongSide = 1754)` (150 dpi, like today) | `PdfExporter().exportImages(pages).bytes` → `UploadCardKycDocUseCase` |
| Shipment receipt (`cards/.../CaptureShipmentReceipt.kt`) | `A4_PAGE` if the receipt is A4 | `manual = true` (a non-A4 receipt falls back to the full photo) | existing upload |

Byte budgets above are the app's current limits; adjust if the backend limits change.

### Camera wiring

- **Android** (`core:camera` `CameraView.android.kt`): replace `ContractDocumentAnalyzer` with an
  `ImageAnalysis.Analyzer` that wraps the Y plane in `LumaFrame(width, height, bytes, rowStride,
  imageInfo.rotationDegrees)` and calls `analyzer.analyze(...)`. Keep `STRATEGY_KEEP_ONLY_LATEST`.
  For capture, write the still to memory as JPEG (EXIF orientation is applied by the SDK) instead
  of the current decode-to-1080×1920 + crop. If `state.shouldCapture`, call the existing
  `capturePhoto`.
- **iOS** (`CameraView.ios.kt`): add an `AVCaptureVideoDataOutput` (NV12,
  `alwaysDiscardsLateVideoFrames = true`, serial queue) and feed `LumaFrame(width, height, yPlane,
  bytesPerRow, rotationDegrees = 90)`. Pass `AVCapturePhoto.fileDataRepresentation()` bytes to
  `scanner.process`. A complete reference driver is in `vision-a4-ui/src/iosMain/.../A4Camera.ios.kt`.
- **Overlay**: draw `state.corners` (a real quadrilateral) instead of the bounding box. Corners are
  normalized to the upright analysis frame; for an aspect-fill preview,
  `scale = max(viewW / frameWidth, viewH / frameHeight)`, offset to centre.
- **Hints**: `DocumentHint` values map to the app's localized strings (EN/AR).

## Privacy

All processing is on-device; the SDK has no network code and does not log image content.
Intermediate pixel buffers are wiped after use. Nothing is written to disk by `DocumentScanner`
(the A4 contract session with file storage is a separate, opt-in API).

## Known limitations

- Detection and quality thresholds were calibrated on real **ID card** photos; the A4 pipeline is
  validated on synthetic images only. Collect real captures from the app's flows (both platforms,
  office lighting, officers' typical devices) before relying on auto-capture in production.
- A4 detection rejects non-A4 sheets (US Letter, receipts): use manual capture for those.
- Text direction (a page photographed upside down) is not corrected automatically.

# A4 Contract Scanner — technical assessment and plan

Status: **Phases 1–4 implemented** (A4 detection, four corners, perspective correction and cropping, page quality), validated on synthetic images only.
Everything below Phase 1 is a plan, not a feature. This document is updated as phases land.

## 1. What already exists (inspected, not assumed)

| Item | Value |
|---|---|
| Build | AGP 8.10.0, Gradle 8.11.1, Kotlin 2.2.21, Compose Multiplatform 1.9.0, JDK 17 |
| Targets | `androidTarget`, `jvm` (desktop tests on real images), `iosArm64`, `iosSimulatorArm64` |
| Camera | CameraX 1.5.2 (`vision-camera` androidMain), AVFoundation (`vision-camera` iosMain) |
| CV | Pure-Kotlin engine in `vision-core` + optional OpenCV 4.12.0 backend on Android (`vision-opencv`) |
| Conventions | `explicitApi()`, packages `com.mylo.vision.*`, clock-injected reducers, coordinates normalized to the *upright* image |

The existing SDK is an Egyptian National ID scanner. Its **document-agnostic** parts are reused by
the A4 scanner; its ID-specific parts (classifier, NID profile, `VisionScannerView`, `ScanSession`)
are **not** used.

Reused from `vision-core` (all public, all generic):

- `EdgeDetector` (Gaussian blur + Sobel + Canny with auto threshold) and the `VisionBackend` seam
  (OpenCV on Android).
- `QuadDetector`: segment extraction → near-parallel line pairs → quads → convexity, area, corner
  angle, perspective-aware aspect ratio, edge support with polarity. It takes the target aspect as
  a parameter, so it is used with √2.
- `AspectRatioEstimator` (Zhang–He true aspect ratio under perspective).
- `CornerRefiner` (sub-pixel corner refinement on the full-resolution source).
- `PerspectiveWarper`, `Homography`, `ImageOps`, `ImageCodec`, `LumaSource`/`LumaFrame`/`RgbImage`.

## 2. Technical assessment

### OpenCV integration
The repo already decided (docs/ARCHITECTURE.md) on a pure-Kotlin engine with OpenCV as an optional
Android accelerator, because OpenCV on iOS means a ~100 MB xcframework + ObjC++ cinterop and two
code paths. The A4 scanner follows the same decision: one algorithm on Android, iOS and JVM tests;
`OpenCvVisionBackend` plugs into the edge and warp stages on Android. Trade-off: pixel stages are
slower in Kotlin (measured 8.8 ms vs 1.3 ms for edges on the emulator for 640 px frames), which is
why analysis is done at ≤ 640 px.

### A4 detection algorithm
Options evaluated:

| Approach | Verdict |
|---|---|
| Largest contour after threshold + `approxPolyDP` | Simple, but merges the page with hands, shadows and desk edges; fails when one edge has low contrast (white on white). Kept as a candidate *fallback* for Phase 11, not the primary path. |
| Hough lines | Rejected in this repo for ID cards: text and desk texture push real edges out of the top-N peaks. Contracts are full of text lines, so worse here. |
| **Line segments → quad assembly (chosen)** | Already measured at 28/28 on hand-held ID photos; tolerates fingers over an edge, a page corner slightly off-frame, and background clutter. Text produces short segments that are filtered out. |
| ML (e.g. a small segmentation model) | Better on very low contrast, but needs a labelled A4 dataset, a TFLite + Core ML dependency and its own validation. Not justified before the classical pipeline is measured on real A4 photos. |

A4-specific additions on top of the shared quad detector:

1. **Aspect discrimination.** A4 = 297/210 = 1.414. Nearby shapes: US Letter 1.294 (−8.5 %),
   ID-1 card 1.586 (+12 %). The default tolerance is ±7 % on the perspective-corrected ratio,
   tighter than the ID scanner's ±15 %, so cards and Letter are rejected while perspective error
   stays inside the band. Configurable.
2. **Two-pass edges.** White paper on a light desk gives weak gradients. If the default pass finds
   nothing, a low-contrast pass (lower Canny floor) is run. Stills always run it; live frames make it
   configurable (cost: one extra edge pass).
3. **Paper evidence.** A soft score from the rectified interior (bright, mostly uniform at coarse
   scale) and the contrast against a ring outside each edge. It only re-ranks candidates
   (e.g. the page vs. a table drawn on it); it never hard-rejects, so shadows and coloured paper
   still pass.
4. **Edge continuation (found during Phase 1 testing).** A contract's text lines produce long
   horizontal edges. The first test run showed the detector building an A4-ratio quad from a
   Letter sheet's two side edges plus two text lines (half an A4 page is A5, also √2, so the
   same trap exists on real A4). A real page's sides *end* at its corners; a sub-quad's sides keep
   going. The detector measures collinear, gradient-aligned edge pixels on each side's extension
   past each corner and penalises the confidence (configurable `edgeContinuationPenalty`).
5. **Orientation.** Portrait/landscape from the rectified side lengths. Upside-down pages
   (180°) cannot be resolved from geometry; that needs text-direction analysis (planned, Phase 9).

### Camera frame processing
Same pattern as the ID scanner: CameraX `ImageAnalysis` with `STRATEGY_KEEP_ONLY_LATEST`, Y plane
wrapped as `LumaFrame` (no copy, rotation applied while sampling), analysis at ≤ 640 px, a separate
`ImageCapture` at full resolution for the page. iOS: `AVCaptureVideoDataOutput` with
`alwaysDiscardsLateVideoFrames` + `AVCapturePhotoOutput`. No frame queue, CV never on the main thread.

### Multi-page memory management
A 12 MP page decoded to ARGB is 48 MB. The session will keep **encoded** pages only, written to an
app-private temp directory (`cacheDir/a4-scanner/<sessionId>/`), with small in-memory thumbnails.
`ScannedPage.image` is loaded on demand. Files are deleted on `completeContract()` hand-over
(configurable), `cancelSession()`, and on session start for stale sessions.

### KMP compatibility
`commonMain` exposes only Kotlin types (`ByteArray`, `StateFlow`, data classes). Platform types
(`PreviewView`, `AVCaptureSession`, `UIImage`) stay in `androidMain`/`iosMain`. PDF export is
`expect`/`actual`: `android.graphics.pdf.PdfDocument` on Android, `UIGraphicsPDFRenderer` on iOS,
both local.

## 3. Architecture

```
vision-core        (existing) generic CV primitives, codecs, warper, OpenCV seam
   ▲
vision-a4          NEW. KMP android/jvm/ios. A4 detection, page quality, auto-capture,
   ▲               processing/enhancement, contract session, PDF export, headless API
vision-a4-ui       NEW (Phase 8). Compose Multiplatform scanner + review screens,
                   CameraX/AVFoundation drivers. Separate from vision-ui (no shared screens).
```

Packages in `vision-a4` (`com.mylo.vision.a4`):

| Package | Contents | Phase |
|---|---|---|
| `model` | `A4DetectionResult`, `PageOrientation`, `PageQuality`, `ScannedPage`, `ScannedContract`, `ContractScannerState` | 1, 4, 7 |
| `detection` | `A4PageDetector`, `A4DetectionConfig`, `PageCorners` (ordering/orientation) | 1–2 |
| `processing` | perspective crop to √2, enhancement modes COLOR / GRAYSCALE / DOCUMENT | 3, 9 |
| `quality` | sharpness, brightness, contrast, glare, shadow, completeness validators | 4 |
| `capture` | `PageStabilityTracker`, `A4AutoCaptureEngine` (pure reducer, injected clock) | 6 |
| `session` | `ContractSession` (ordering, stable ids, temp-file storage) | 7 |
| `api` | `A4ContractScanner` (StateFlow-based headless API), `A4ContractScannerConfig` | 5–7 |
| `pdf` | `exportPdf` expect/actual | 10 |

### Headless API (target shape, Phase 5–7)

```kotlin
interface A4ContractScanner {
    val state: StateFlow<ContractScannerState>
    val detection: StateFlow<A4DetectionResult?>
    val pages: StateFlow<List<ScannedPage>>
    fun startScanning(); fun stopScanning(); fun captureManually()
    fun retakePage(pageId: String); fun removePage(pageId: String); fun reorderPages(pageIds: List<String>)
    suspend fun completeContract(): ScannedContract
    fun cancelSession()
}
```

## 4. Phases

| # | Phase | State |
|---|---|---|
| 1 | Static A4 image detection | **Done** — see below |
| 2 | Four-corner detection (sub-pixel refinement, ordering, orientation) | **Done with Phase 1** (refinement reused) |
| 3 | Perspective correction and cropping | **Done** — see below |
| 4 | Image quality validation (`PageQuality`) | **Done** — see below |
| 5 | Live camera detection | Planned |
| 6 | Stability + auto-capture state machine | Planned |
| 7 | Multi-page contract session | Planned |
| 8 | Compose Multiplatform UI (scanner + review) | Planned |
| 9 | Enhancement modes + 180° text orientation | Planned |
| 10 | Local PDF export | Planned |
| 11 | Real-image dataset, device benchmarks, tuning | Planned |

### Phase 1 deliverable

- `vision-a4` module (`:vision-a4`), Android/JVM/iOS targets.
- `A4PageDetector.detect(source: LumaSource)` for still images and frames.
- Tests: synthetic scenes (portrait, landscape, rotation, perspective, dark/light/wood-like
  backgrounds, white on light), negatives (ID-card ratio, US Letter, square, blank), partial page,
  corner ordering. Run with `./gradlew :vision-a4:jvmTest`.
- Measured on the synthetic suite (JVM, Kotlin backend, 960×1280 frames): 13/13 positive scenes
  detected with max corner error 1.2 px (0.07 % of the diagonal), estimated aspect 1.412–1.417;
  ID-card, Letter, square and receipt-shaped sheets and blank frames rejected; ~7–13 ms per still
  after JIT warm-up (first call ~47 ms), 28 ms when the low-contrast pass runs. Desktop JVM numbers,
  not phone numbers.
- Real-photo test hook: `./gradlew :vision-a4:jvmTest -Pa4.dataset.dir=<folder>` (files containing
  `neg` in the name are expected to be rejected). **No real A4 photos are in the repo yet, so the
  detector has only been validated on synthetic images.** Thresholds must be re-checked on real
  photos (Phase 11) before any accuracy claim.

### Phase 3 deliverable

- `A4PageCropper.crop(encoded: ByteArray, hint)` / `crop(image: RgbImage, hint)` →
  `A4CropResult.Success(CroppedPage)` or `Failure(DecodeFailed | NoPageFound | PageIncomplete |
  LowResolution | InvalidOutput)`.
- Steps: decode with EXIF orientation (platform codec, ≤ `maxDecodeSide` 4096 px) → **re-detect on
  the capture** (the still is a different frame from the live analysis) → if that fails, map the
  live-frame corners with `CoordinateMapper` and refine them locally (`CornerSource.REFINED_HINT`) →
  output with exact A4 proportions, long side = the page's longest edge in source pixels, capped at
  3508 px (300 dpi), never upscaled → area-averaged pre-shrink when the warp would downsample > 1.6×
  (prevents aliased text) → warp (OpenCV on Android via `VisionBackend`) → blank-output check →
  intermediate buffers wiped.
- `CoordinateMapper`: preview/analysis ↔ capture mapping for different resolutions **and** aspect
  ratios (both treated as centred crops of the sensor). Rotation/mirroring must already be applied
  (camera rotation for frames, EXIF for stills).
- Readability floor: pages whose long side is < 1200 px in the capture (≈ 100 dpi) are rejected
  as `LowResolution`. This is a reasoned default, **not yet validated on real contracts**.
- Output orientation follows the page as it lies in the upright capture. Sideways/upside-down
  text is Phase 9.
- Measured (synthetic, JVM): marker dots placed 15 mm from each sheet corner land within 0.6 % of the
  page width of their true A4 position after rectification, for frontal, rotated, landscape,
  25° tilted and 4×-downsampled-hint cases. 1500×2000 capture: detect 7 ms, warp 12 ms, total ≈ 19 ms
  on a desktop JVM (not a phone).
- Tests: `A4CropTest`, `CoordinateMapperTest` (34 tests in the module, all passing).

### Phase 4 deliverable

- `PageQualityMetrics` (independent validators, raw measurements) + `PageQualityEvaluator`
  (scores + issues) + `PageQualityConfig` (every threshold configurable; a `minimum*` of 0 disables
  that validator). Measured on the page rectified to ≤ 800 px long side — never upsampled, since
  upsampling would read as blur.
- `PageQuality` gained `resolutionScore` and `issues: Set<PageQualityIssue>` (BLURRY, TOO_DARK,
  TOO_BRIGHT, LOW_CONTRAST, GLARE, SHADOW, INCOMPLETE, LOW_RESOLUTION) on top of the requested fields.

| Validator | Measurement | Score 1 → 0 | Issue below |
|---|---|---|---|
| Sharpness | re-blur blur level (Crété-Roffet; chosen over Laplacian variance because the ID calibration showed Laplacian varies 50× with content) | ≤ 0.30 → ≥ 0.50 | 0.5 |
| Brightness | paper level = median over 8×11 blocks of each block's 90th percentile | 100–250 is 1; quadratic fall below 100, linear above 250 | 0.5 |
| Contrast | paper level − 2nd-percentile luminance (ink) | ≥ 90 → ≤ 30 | 0.4 |
| Glare | fraction of small blocks ≥ 50 % saturated (≥ 250) **and** ≥ 12 brighter than the paper | 0 → 4 % of the page | 0.5 |
| Shadow | fraction of blocks whose paper level is < 70 % of the bright paper level (90th pct of blocks) | 0 → 20 % of the page | 0.5 |
| Completeness | corners inside the frame margin | inside → 10 % of frame outside | 1.0 |
| Resolution | page long side (source px) / required (480 live, 1200 capture) | — | 1.0 |

- Wiring: `A4PageDetector` fills `A4DetectionResult.quality` (live frames judged against 480 px,
  stills against 1200 px). `A4PageCropper` attaches `CroppedPage.quality` and rejects blocking issues
  with `A4CropError.LowQuality(quality)` (`rejectLowQuality`, on by default).
- Synthetic calibration of the blur metric (page 1838 px tall in the source, measured at 800 px;
  box blur of radius r applied twice, ≈ Gaussian σ 0.8 r):

  | r (source px) | 0 | 1 | 2 | 3 | 4 | 6 | 8 |
  |---|---|---|---|---|---|---|---|
  | re-blur level | 0.109 | 0.187 | 0.320 | 0.436 | 0.492 | 0.573 | 0.642 |
  | sharpness score | 1.00 | 1.00 | 0.90 | 0.32 (BLURRY) | 0.04 | 0 | 0 |

  Synthetic print has perfect step edges, so real sharp captures will measure higher than 0.109.
  The 0.30/0.50 levels come from 28 real ID photos (sharp 0.18–0.33); whether they hold for A4 text
  must be checked on real contract photos.
- Each validator was tested against its own defect and checked not to fire on the others: 3×
  underexposure → TOO_DARK only; washed-out print → LOW_CONTRAST (not TOO_DARK); 7.5 % specular
  hotspot → GLARE (not SHADOW); near-white (253) paper → no GLARE; shadow over 35 % of the page →
  SHADOW (not GLARE); 20 % corner vignette → no SHADOW. Thresholds other than sharpness are
  **reasoned, not calibrated on real photos.**
- Cost: detection on a 1500×2000 still went from ≈ 7 to ≈ 10 ms with quality on (desktop JVM).
- Known gap: a genuinely blank page is reported as LOW_CONTRAST (no ink to measure). Set
  `minimumContrast = 0` if blank pages must be accepted.

## 5. Coordinate system (A4)

All public corners are normalized to the **upright** image (after camera rotation / EXIF): origin
top-left, x right, y down, (1, 1) bottom-right. Corners are ordered clockwise starting from the
corner closest to the image's top-left (`TL, TR, BR, BL` in image space). They are *not* reordered
by text direction; a page lying upside down keeps image-space labels until Phase 9.

## Real-photo calibration (2026-11-27)

First real hand-held photos (10 shots of a ruled notebook page on a beige sofa next to a laptop,
WhatsApp-compressed 1600×1200) replayed as live frames with `ContractLiveDiagnosticTest`
(`-Pa4.dataset.dir=<folder> -Pa4.debug.dir=<out>` draws accepted/rejected outlines). Reported problem:
"page detected, never auto-captures".

| Finding | Evidence | Change |
|---|---|---|
| Edge-continuation penalty rejected real pages | true pages: geometry 0.83–0.95, aspect 0.96–1.0, paper 1.0, but continuation 0.75–1.0 → confidence ≈ 0.28 (sofa texture, cables, a protruding notebook cover continue past the corners) | continuation now = longest continuous run of same-polarity edge pixels beyond a corner, and it only penalises when paper-coloured surface also lies 6–12 % outside a side (a sub-quad's own sheet) |
| ±7 % aspect tolerance rejected tilted pages | the same page measured 1.39–1.43 flat-ish but 1.497 / 1.513 under strong tilt | default ±10 % (pre-filter ×1.4 at analysis resolution); US Letter is now accepted, ID-1 cards still rejected |
| Bogus outlines from sofa seams / laptop edges won | their paper score 0.43–0.59 vs 1.0 for real pages | confidence weights 0.45 geometry / 0.25 aspect / 0.30 paper (was 0.55/0.30/0.15) |
| LOW_CONTRAST blocked legitimate pages | faint pencil: contrast score ≈ 0.03–0.18, same as a washed-out print | contrast is report-only by default (`minimumContrast = 0`) |
| Sharpness was **not** a problem | live blur level 0.18–0.30 (score 1.0) | unchanged |

Result (live path): 9/10 photos find the right page (confidence 0.74–0.98); 8 pass every auto-capture
gate, 1 correctly asks to move closer (page small in frame); the 10th has the page running off the
frame (correctly not captured). Synthetic suite unchanged except the Letter test, which now uses a
tight tolerance. **Still to do:** the same check on real photos of the printed A4 contract pages
(landscape, printed inner frame), and on-device live testing.

### Capture-stage regression (2026-11-27)

Symptom: "passes every check, then fails at capture". `RealPhotoFlowTest` (real photos → hand-held live
sequence → capture → background processing) reproduced it: auto-capture fired after 4 frames on 8/8
photos, then the capture stage discarded 8/8 ("page too small 757–1013 px, need 1200", "page is not
fully inside the photo"). The still was judged by stricter rules than the live frames that triggered it.

Principle now: **a capture that passed the live checks is kept**; the capture stage refines corners and
reports problems. Hard floor 600 px (600–1200 px kept, `LOW_RESOLUTION` reported); completeness ≥ 0.6
(page touching the edge by ≤ ~4 % kept, `INCOMPLETE` reported); quality not re-enforced on auto captures
(`recheckQualityOnCapture`); the live outline is used when re-detection fails, disagrees by > 8 % of the
diagonal, or is incomplete while the live one is complete. Rejections stay on screen for 3 s.
Result: 8/8 captured photos produce a correctly cropped page.

## Document-type recognition (2026-12-01)

Every captured page is now recognised as one of the four documents of a Mylo consumer contract pack and
turned upright: `ScannedPage.documentType` (`ContractDocumentTypes.KYC`, `CONTRACT_1`, `CONTRACT_2`,
`PROMISSORY_NOTE`, or null = not recognised), `documentTypeScore`, `autoRotatedDegrees`.

| id | Document | Sheet as photographed |
|---|---|---|
| `KYC` | Know-your-customer form (نموذج اعرف عميلك) | A3 spread, pages 1–2 |
| `C1` | Murabaha financing contract, pages 1–2 | A3 spread |
| `C2` | Contract pages 3–4 (signatures, stamp) | A3 spread |
| `PN` | Promissory note (سند إذن) | A4 portrait, usually photographed sideways |

An A3 spread is also √2, so the existing A4 detector finds it unchanged (baseline: outline correct on
84/84 photos, checked by eye).

**Method.** `PageFingerprint`: the rectified page on a 40 × 28 grid (≈ 1 cm cells on A3), ink density
relative to the local paper level (90th percentile per 2 × 2 cells, max over neighbours), square-rooted,
standardised. `DocumentClassifier` correlates it, in all four rotations, with one template per type and
returns the best type, the rotation that makes it upright, its score and the margin over the next type.
Accepted when score ≥ 0.45 and margin ≥ 0.10. Pure Kotlin (same code on Android, iOS, JVM), no ML
runtime; the model is 4 × 1120 int8 values in `MyloContractModelData.kt` (≈ 6 KB). A learned CNN was
not needed: the forms are fixed print, so their layout alone separates them; handwriting, stamps and
lighting only lower the score.

**Training.** `ContractModelTrainer` (jvmTest) crops every labelled photo with the production cropper,
fingerprints it, aligns each sample to its type's upright orientation (seeded by one hand-checked sample
per type, refined against the class mean), and writes the class means as the model:

```
./gradlew :vision-a4:jvmTest --tests '*ContractModelTrainer*' \
  -Pa4.dataset.dir="<Consumers Contracts>" \
  -Pa4.model.out="$PWD/vision-a4/src/commonMain/kotlin/com/mylo/vision/a4/classification/MyloContractModelData.kt" \
  [-Pa4.debug.dir=<out>]   # writes the upright crops for checking the orientation labels by eye
```

Dataset layout: `<dir>/<consumer>/…_<KYC|PN|C1|C2>_….png`; the consumer folder is the validation group.
The photos contain personal data and are **never committed**.

**Results** (84 photos, 20 consumers, 21 per type; desk, glare and handwriting vary):

| Check | Result |
|---|---|
| Leave-one-consumer-out, type | 84/84 |
| Leave-one-consumer-out, upright rotation | 84/84 (PN: 20 needed 270°, 1 needed 90°) |
| Correct-type score | 0.57–0.96, median 0.91 |
| Margin over the next type | ≥ 0.17, median 0.36 (closest pair: KYC ↔ C1) |
| Non-contract pages (generic letter, one half of a spread, blank) | ≤ 0.25 → rejected |
| End to end through `A4PageProcessor` (`ContractTypeDatasetTest`), photos as taken | 84/84 type, all outputs upright |
| Same photos turned 90/180/270° | 334/336; both misses are one bent KYC/C1 sheet where the turned photo made the *page detector* choose a different outline (crop, not recognition) |
| Cost | classification is a few ms on the JVM; full capture processing median ≈ 90–130 ms (JVM) |

KYC/C1/C2 were never photographed upside down; 180° is covered by the turned-photo check above, not by
real photos. Retrain when a form's printed layout changes, and add photos of new forms (a new type id)
the same way. `A4ContractScannerConfig.documentTypes` (null = off) and `autoRotateRecognizedPages`
control the feature; the shared scanner UI shows a checklist of the four documents (✓ captured, ×N
duplicates), the recognised name after each capture and on the review screen.

## Guided contract flow and the ID scanner's design (2026-12-01)

**Order.** `A4ContractScannerConfig.documentSequence` (default `ContractDocumentTypes.ALL`):
KYC form → contract pages 1–2 → contract pages 3–4 → promissory note. `null` = free scanning of any pages.
`ContractScannerStatus.expectedDocument` is the document to scan now (the retaken page's type during a
retake; captures still processing count as scanned); scanning stops with `ScanHint.ALL_DOCUMENTS_CAPTURED`.

**Wrong document.** The page in view is recognised on the live frames (`DocumentClassifier.classify(frame, quad)`,
page rectified to 440 px, every frame in guided mode; two consecutive frames must agree →
`status.documentInView`). When it is another document than `expectedDocument`, the engine holds it with
`ScanHint.WRONG_DOCUMENT` (no capture; red highlight, shake, reject haptic and "This is the promissory note —
put it aside and scan the contract, pages 1–2"). A capture that still turns out to be another document (or,
with `rejectUnrecognizedPages`, no known document) is not saved: `ContractScannerError.WrongDocument(expected, found)`.
A recognised document that differs from the last capture also clears the duplicate guard at once: the two
sides of the contract sheet (C1/C2) have similar coarse layouts and were taken for the same page.

**Measured** (`GuidedSequenceFlowTest`, real photos replayed as hand-held live frames, per consumer: KYC, then
the promissory note while C1 is expected, then C1, C2, PN): wrong document held 20/20 and never saved; pages never
out of order; the whole sequence completed hands-free for 19/20. The 20th is the bent sheet (consumer_015)
whose outline alternates between two candidates, so it never steadies for auto-capture (the user gets
"Hold still" and the shutter).

**Glare calibration.** On these 84 readable photos the glare check held 24 (29 %) forever: overhead office light
covered up to 11 % of the page (median 0, 90th percentile 6.6 %) while GLARE fired above 2 %.
`PageQualityConfig.maxGlareFraction` 0.04 → 0.30 (GLARE above 15 %); the synthetic tests now use a 20 % washed-out
hotspot. Not yet validated against photos where glare really hides text.

**UI.** The contract camera uses the ID scanner's `ScannerOverlay` (vision-ui): spring-tracked AR outline with
dimmed surroundings, scan sweep, capture flash, success check, severity-coloured hint capsule, haptics
(`cornerRounding = 0.012` for paper). Around it: frosted header with close, title, "Step 2 of 4", torch and a
four-segment step tracker; iOS-style shutter bar. The success check is shown only after the page was verified in
the background. Review: iOS inset-grouped checklist of the four documents (thumbnail, "Scanned" / "Not scanned
yet" + Scan), preview labelled with the recognised document, rotate / retake / delete; Finish once all four are
scanned. English and Arabic (RTL, Arabic-Indic digits). Light status-bar icons on Android while it is shown.

**Testing without a camera.** `A4CameraOptions.simulatedPhotos` plays photos as the live camera (tap = next
photo); the iOS sample uses `Documents/contract-demo` on the Simulator, the Android sample the app's
`files/contract-demo` folder (`adb shell am start -n com.mylo.vision.sample/.MainActivity --ei mode 2` opens
contract mode). Checked on the iPhone 17 Pro Simulator (English and Arabic) and the Android emulator. Note: the
sample photos are ≈ 1400 px wide, so captured pages measure ≈ 1150 px and show "Low resolution" (floor 1200 px);
an 8 MP phone capture puts the page at ≈ 2300 px.

## Field photos of a second print run (2026-12-02)

Five phone photos of a new, blank pack failed. Causes and changes:

| Photo | Cause | Change |
|---|---|---|
| KYC, C1 (on a table) | Recognition: the new print fills the rounded panels with a grey halftone and the fields are blank; the training photos have white panels, handwriting, signatures and a blue stamp. Correct-type scores fell to 0.34–0.43 (accept ≥ 0.45) and KYC/C1 tied. Guided mode refuses unrecognised pages, so even the well-framed C1 failed. | Fingerprint v2: only fine print counts (ink relative to the brightest pixel within ≈ 3 mm, 12 px per cell), and stills use the **print layer** (brightest of R, G, B), which removes blue pen, signatures and stamps. Guided capture confirms the *expected* document with a smaller lead (`expectedMargin` 0.03); naming or blocking a *different* document still needs 0.10. |
| KYC (table), PN (table) | Framing: a corner 0.3 % / 0.1 % inside the photo edge; the 1 % completeness margin never let them auto-capture. | `completenessMargin` 0.01 → 0 (corner anywhere inside the photo). |
| C2 (table) | A corner 2 % outside the photo: really cut off. | None ("Part of the sheet is cut off" is right). |
| KYC (held in the hand over a picture book) | Detection: no candidate for the sheet at all — white sheet on a pale, busy book, a stack of sheets underneath, thumb over the left edge. The only candidate is the grey panel inside the page, correctly rejected. | None yet: needs a different detector (segmentation) or the sheet placed on a plain, darker surface. |

Results: old dataset unchanged (outlines 84/84, LOCO type + orientation 84/84, live/luma LOCO 84/84, guided 20/20
held / 19/20 complete). New print (`FieldPhotosTest`, never trained on): 4/4 detectable sheets accepted as the
expected document and turned upright (scores 0.51–0.62), every wrong expectation refused (12/12). Without the
expected document the new KYC/C1 are still ambiguous (lead 0.07–0.08): free scanning names them less reliably
than guided scanning. Photos of more packs of the new print would allow a second template per document.

## Shaky captures (2026-12-02)

Shaky pages were saved because nothing checked the still for blur. The live sharpness levels came from the ID
scanner (BLURRY above a re-blur level of 0.40), which no page ever reaches, and automatic captures skipped the
quality re-check on the still.

- **Still check.** The still is measured on the page rectified to 800 px with its own levels
  (`captureSharpBlurLevel` 0.14 and `captureBlurryBlurLevel` 0.20, so BLURRY above 0.17).
  - All 88 real photos scored ≤ 0.153.
  - `StillSharpnessCalibrationTest.captureCheck` ran the real cropper on the 84 dataset photos with synthetic
    hand-shake. Share of shaken copies refused, by smear length as a share of the page's long side:

    | Smear | Refused |
    |---|---|
    | 0.3 % | 42/84 |
    | 0.45 % | 73/84 |
    | 0.6 % | 80/84 |
    | 0.8 % | 83/84 |

    No unshaken photo was refused.
  - A blurry automatic capture is not saved: `ContractScannerError.BlurryPhoto`, which shows "The photo was
    blurry: hold the phone still". The page is then captured again once the phone is held still.
  - Manual captures are kept and flagged.
- **Live steadiness.**
  - Per-frame corner movement must be ≤ 0.8 % of the frame diagonal (was 1.5 %).
  - New `maxDrift`: the outline may wander at most 1.2 % from where it was when the hold began, so a slow drift
    on a fast phone no longer counts as steady.
  - The hold is 500 ms (was 400 ms).
  - Cost: in the guided replay, 2 of 20 packs (was 1) do not auto-capture C1. Their bent sheet makes the outline
    flicker by 1.5–2 % between frames, so those pages need the shutter.
- The live preview keeps the lenient sharpness levels: a 640×480 frame cannot show blur that matters on the still.

## Page size: up to 1 MB (2026-12-02)

Pages were ≈ 250 KB. The new defaults keep more detail:

| Setting | Before | Now |
|---|---|---|
| Android still capture (`A4CameraOptions`) | 8 MP (3264×2448) | 12 MP (4000×3000) |
| Output long-side cap (`maxOutputLongSide`) | 2480 px (210 dpi) | 3508 px (300 dpi), never upscaled |
| JPEG quality | 95 | 98 |
| Size ceiling | none | `maxPageBytes` = 1 MB |

A page over the ceiling is re-encoded from the same pixels at quality 95, 92, 88, 84, 80 and 75, then made
10 % smaller per step at quality 85, until it fits (`PageSizeBudgetTest`).

Cost: about 2× the pixels per page, so processing takes longer and uses more memory. Choose 8 MP and 2480 px
for old phones.

Phone results are not measured yet.

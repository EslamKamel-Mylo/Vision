# Architecture

## Goals that shaped the design

1. Detect the card **anywhere** in the frame, at any rotation, under perspective, with fingers on its
   edges — without a guide rectangle.
2. Behave identically on Android and iOS, and be testable on a laptop against real photos.
3. Keep the core usable without the bundled camera or UI.

## Key decision: the vision engine is pure Kotlin (commonMain), OpenCV is an optional accelerator

| Option | Pros | Cons |
|---|---|---|
| OpenCV on both platforms | Mature, fast | iOS needs a ~100 MB opencv2.xcframework + ObjC++ bridge through cinterop; two code paths to keep in sync; no JVM tests |
| Native CV per platform (Vision.framework / ML Kit) | Small | Different algorithms → different behaviour per platform; Vision's rectangle detector cannot be tuned for ID-1 cards |
| **Pure Kotlin engine + pluggable backend (chosen)** | One algorithm everywhere; full pipeline runs in JVM unit tests on real images; no iOS binary dependency | Slower than OpenCV for the pixel-heavy stages → mitigated by `VisionBackend` (OpenCV on Android) and by analysing at ≤640 px |

`VisionBackend` covers only the pixel-heavy, algorithm-neutral operations (blur + Sobel + Canny,
perspective warp of the final capture). Candidate generation, scoring, refinement, classification,
quality and the state machine are shared, so OpenCV and Kotlin backends find the same quad
(asserted by an instrumented test). On the emulator the OpenCV edge stage takes 1.3 ms vs 8.8 ms.

## Processing pipeline

```
camera frame (Y plane, raw orientation)          still image (JPEG/PNG bytes)
        │  LumaFrame (no copy/rotation)                  │ ImageCodec.decode (EXIF, ≤2560 px)
        ▼                                                ▼
 downscale to ≤640 px, upright (box filter, rotation applied while sampling)
        ▼
 Canny edges (Gaussian 5x5, Sobel, NMS, hysteresis, auto threshold)          ← VisionBackend
        ▼
 straight segments: chain tracing with heading continuation → Douglas-Peucker → collinear merge
        ▼
 quads from 2 pairs of near-parallel lines; filters: convex, area, corner angles,
 perspective-aware true aspect ratio (Zhang-He), edge support with polarity consistency
        ▼  top-N candidates (5 live / 10 stills)
 sub-pixel corner refinement on the FULL-resolution source (profile search + robust line fit)
        ▼
 rectify 320×202 → classifier (front/back/unknown + 0°/180° orientation)
        ▼  best by 0.45·geometry + 0.55·classification
 orientation fix (relabel corners) → quality on a 512 px rectified crop
        ▼
 DocumentDetectionResult (normalized corners, side, confidences, quality)
        │ live: AutoCaptureEngine (stability + quality gates) → capture request (once)
        ▼ still: DocumentProcessor
 re-detect on the capture → validate → warp to profile aspect (≤1280 px) → enhance → encode
```

### Why line segments rather than "largest contour"

In real hand-held photos the thumb covers part of the card edge and the hand outline touches it, so
a contour/convex-hull detector merges hand and card. A Hough transform was tried first: text,
barcode and floor texture generated peaks that pushed the card's short edges out of the top-N lines
(18/28 detected). Segment extraction drops text (only short pieces) and re-joins an edge split by a
finger (collinear merge). Result: 28/28.

### Perspective-aware aspect ratio

The apparent side ratio of a tilted card can be far from 1.586. `AspectRatioEstimator` recovers the
true ratio from the projective geometry (Zhang & He); when the focal length is unobservable (one pair
of edges parallel in the image) it assumes a typical phone main camera (0.75 × longest side). This is
what separates ID cards from A4 sheets (1.414) and phones (~2.1) under tilt.

## Classification (no ML dependency)

`DocumentClassifier` works only on the rectified crop, independent from geometry.
`EgyptianNidClassifier` combines:

- **Back**: barcode band — dense, ~50%-dark micro-texture over the lower ~35% of the card. Very
  reliable (all backs ≥ 0.78, all fronts ≈ 0).
- **Front**: correlation of a 16×10 *layout descriptor* (z-scored block means) with per-generation
  templates, plus rules (portrait darker than background, digit row texture, no barcode in either
  orientation).

Both orientations are scored by mirroring region coordinates, which also yields the 180° fix.

**ML evaluation.** A small CNN (e.g. MobileNetV3-small, ~1–2 MB TFLite/Core ML) would likely
generalise better across unseen card generations, but would need hundreds of labelled images per
side and generation, a TFLite + Core ML dependency, and its own validation. With the current data
(14 cards) the rule/template baseline is at 28/28 with leave-one-out validated templates, so ML is
not justified yet. The `DocumentClassifier` interface is the seam to add one later.

## Auto-capture state machine

`AutoCaptureEngine` is a pure, clock-injected reducer (fully unit-tested):

```
INITIALIZING → SEARCHING ⇄ DOCUMENT_DETECTED / DOCUMENT_INCOMPLETE / LOW_QUALITY / DOCUMENT_UNSTABLE
                                     └── N stable good frames ──► READY_TO_CAPTURE ─► CAPTURING
CAPTURING ─► PROCESSING ─► SUCCESS │ retryable failure ─► SEARCHING │ fatal ─► ERROR
```

- Stability: label-independent max corner displacement ≤ threshold (fraction of frame diagonal)
  for `requireStableFrames` consecutive frames; short dropouts are tolerated.
- Exactly one capture per document; frames are ignored while CAPTURING/PROCESSING/SUCCESS; a
  cooldown prevents rapid re-capture after a failed attempt; `restart()` re-arms.

## Threading and memory

- `ScanSession.analyzeFrame` is synchronous on the camera's analysis thread; with CameraX
  `STRATEGY_KEEP_ONLY_LATEST` / AVFoundation `alwaysDiscardsLateVideoFrames` there is never a frame
  queue. A non-blocking `Mutex.tryLock` drops frames that arrive while busy.
- Detection never touches full-resolution pixels except for refinement sampling (≈200 samples/side)
  and two small rectified crops. One reused Y buffer per camera; edge-detector buffers are reused.
- Capture processing runs on `Dispatchers.Default`, decodes with downsampling (≤2560 px), and wipes
  intermediate pixel buffers containing personal data.

## Coordinate system

All public corners are **normalized to the upright image** (after camera rotation / EXIF):
origin top-left, x right, y down, `(1,1)` bottom-right. `DocumentDetectionResult.frameWidth/Height`
give the upright pixel size. Corners are in document order TL, TR, BR, BL of the *card's own*
orientation (TL is the card's top-left even if the card is upside-down in the frame).

## Extending to other documents

Implement `DocumentProfile` (aspect ratio, physical width, classifier). The engine, quality, state
machine and processing are document-agnostic. Adding an Egyptian ID generation = adding a layout
template (generated by `LayoutTemplateTool`).

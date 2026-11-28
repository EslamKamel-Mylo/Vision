# Calibration

All thresholds live in `ScannerConfig`. Defaults were calibrated on 28 real hand-held phone photos
(14 cards, front + back; 810×1080 JPEG; dark office floor and white tables; fingers on card edges)
plus synthetic scenes. Re-calibrate on your own captures before production.

| Parameter | Default | Evidence |
|---|---|---|
| `aspectRatioTolerance` | ±15 % | correct card quads measured 1.540–1.683 (target 1.586); 1.25:1 and 2.1:1 outlines rejected in tests |
| `minimumConfidence` | 0.55 | true detections on the dataset scored 0.72–0.95; synthetic non-ID rectangles (phone, A4, plain card-sized sheet) are not reported |
| sharpness (`sharpBlurLevel`/`blurryBlurLevel`) | 0.30 / 0.50 re-blur | sharp crops 0.18–0.33, visibly blurred photo 0.53, 2 px box blur 0.39–0.58 |
| `maxGlareFraction` | 4 % of card (compact blobs only) | synthetic 18×22 % hotspot rejected; thin white strips/quiet zones ignored; one real photo with a reflection streak over the date line is rejected |
| `minLuma`/`maxLuma`/`minContrast` | 70 / 215 / 60 | all 28 dataset photos score brightness 1.0; a 7× darkened copy is rejected (test) |
| `requireStableFrames` / `stabilityThreshold` | 6 / 1.2 % diag | ≈0.2–0.4 s at 15–30 fps. **Not yet calibrated on live camera footage** — tune with the sample app |
| `minDocumentWidthPx` (capture) | 480 px | output should be legible for downstream (server-side) reading; dataset photos (card ≈ 400 px) fall below → resolution score < 1 but not blocking |

Why the re-blur metric instead of Laplacian variance: Laplacian variance of sharp crops ranged from
88 to 4759 depending on content (barcodes vs plain fronts) — a 50× spread that no single threshold
handles. The re-blur metric (Crété-Roffet 2007) stayed within 0.18–0.33 for all sharp crops.

## Front layout templates

`EgyptianNidClassifier.FRONT_TEMPLATES` are generated, not hand-written:

```
./gradlew :vision-core:jvmTest --tests '*LayoutTemplateTool*' \
  -Pnid.template=true -Pnid.dataset.dir=<photos> -Pnid.reference.dir=<reference scans>
```

The tool seeds the template only with crops whose orientation is unambiguous, reports
**leave-one-out** results and separation against backs and background quads, and prints the Kotlin
array. The descriptor is **detrended** (a best-fit illumination plane over the 16×10 grid is removed)
so light gradients across hand-held cards do not swamp the layout.

The portrait window (grid columns 0–3, rows 0–5) holds personal content — hair, hijab, clothing —
so the classifier scores `LayoutDescriptor.robustCorrelation`: the better of the full-grid correlation
and the correlation with the portrait cells left out. Without it, one holder in a light shirt scored
0.39 because the template's strongest cells were the dark clothing under a typical portrait.

Current numbers (50 labelled photos: 28 original + 22 newer hand-held/gallery samples):
generation A from 24 fronts, LOO robust correlation 0.59–0.92 (mean 0.79) with one badly faded card
at 0.34, orientation 24/24, backs ≤ 0.34, background candidates ≤ 0.36. Generation B comes from a single scan
(not validated).

## Still-image fallbacks

`processImage` (not live frames) has two extra paths, both still gated by the classifier:

- **Pre-cropped images**: when the image's own aspect ratio is within ±8 % of the card's, the whole
  frame is tried as a candidate (gallery uploads / exported scans have no background, hence no border).
  Phone photos (4:3, 16:9) never qualify. Such a card is complete by construction, and a saturated
  white background covering > 35 % of the card is not counted as glare.
- **Retry**: if nothing is accepted, detection runs once more with 50 lines instead of 30 and Canny
  thresholds lowered to the 85th percentile / 30 (wood grain or keyboards crowding out the card's
  sides; white card on a white table).

Other tools: `SharpnessCalibrationTool` (blur metrics on real + synthetically blurred crops),
`EdgeDebugTest` / `CandidateDebugTest` (edge maps, segments, candidates; `-Pnid.debug.dir=...`),
`CandidateCropDebugTool` (rectified crop + classifier scores per candidate; needs `-Pnid.debug.filter`),
`CaptureReportTool` (captured / rejection reason for every photo in `-Pnid.dataset.dir`).

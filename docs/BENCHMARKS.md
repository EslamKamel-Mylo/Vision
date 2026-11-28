# Benchmarks

All numbers below were **measured**; none are estimates. They are *not* yet representative of real
phones: real-device runs (including a low-end device) are still to be done.

## How to run

```bash
./scripts/device-benchmark.sh "/path/to/photos"   # device or emulator connected; copies are deleted afterwards
./gradlew :vision-opencv:connectedDebugAndroidTest  # functional + edge-stage micro-benchmark
./gradlew :vision-core:jvmTest -Pnid.dataset.dir="/path/to/photos"   # accuracy + JVM timings
```

`DeviceBenchmarkTest` treats each 810×1080 photo as a camera frame (analysis at 405×540), runs 3
warm-up + 10 timed detections per photo with each backend, then runs the full `processImage`.

## Android emulator — 2026-11-25

`sdk_gphone16k_arm64`, API 37, arm64-v8a, 4 vCPUs on an Apple-silicon Mac (hardware-accelerated
emulation). 28 real photos.

| Metric | Kotlin backend | OpenCV backend |
|---|---|---|
| Live detection avg / p50 / p90 / max | 44.3 / 43.9 / 53.4 / 69.6 ms | 37.8 / 37.5 / 47.7 / 58.7 ms |
| Implied single-thread rate | ~23 fps | ~26 fps |
| Detected | 28/28 | 28/28 |
| Edge stage only (640×360, median) | 8.8 ms | 1.3 ms |
| `processImage` (decode+detect+crop+enhance+encode) avg / max | 86 / 234 ms | 73 / 88 ms |
| Crop (perspective warp) avg | 3.2 ms | 0.6 ms |
| Native heap growth during detection | 0 MB | +1.7 MB |

Java heap figures from this run are dominated by the benchmark itself decoding 28 bitmaps and are
not meaningful for the detector. Before the optimisation pass (classification without image
rotation, ≤5 candidates + early exit for live frames, reused edge buffers) live detection was
62 ms (Kotlin) / 57 ms (OpenCV) on the same emulator.

## Performance pass — 2026-11-25 (same emulator, OpenCV backend unless noted)

Driven by slow behaviour reported on tablets. Detection results are unchanged (28/28, same sides).

| Metric | Before | After |
|---|---|---|
| Live session frame, 1280x960 rotated camera-like frames | 41.5 ms (~24 fps) | **20–22 ms (~45–50 fps)** |
| Live detect, Kotlin backend (no OpenCV, e.g. iOS) | 51.3 ms | **31–33 ms** |
| Quality check per frame | 15.0 ms | 4.7 ms (and only every 3rd frame until the card is nearly stable) |
| Frame downscale | 6.1 ms | 1.0 ms |
| Java heap growth during live detection (Kotlin backend) | ~119 MB | ~10 MB (buffers reused → far fewer GC pauses) |
| `processImage`, 810x1080 photo | 71 ms | 57–61 ms |
| `processImage`, 12 MP JPEG (tablet-size still) | 109 ms | 96–99 ms |

Changes: integer, cache-friendly frame downscale; warps step the projective transform incrementally and
sample camera buffers directly; O(1)-per-pixel re-blur metric; edge scoring stops at the first failing
side; quality evaluated only when needed in live mode; per-frame buffers reused (line tracer, OpenCV
edge stage); camera: 4:3 for analysis/preview/capture, `CAPTURE_MODE_MINIMIZE_LATENCY`, still capped at
~5 MP; large JPEGs decoded at half size; enhancement uses lookup tables (no per-pixel allocation).

Remaining per-frame cost (emulator, OpenCV): quads ~7 ms, classification ~5 ms, quality ~5 ms (when run).
Emulator timings vary ±20% between runs; real tablets have not been measured yet.

## JVM (desktop, Apple silicon, for regression tracking)

Per-stage average over the last 8 dataset photos (live mode): downscale 0.6 ms, candidates (edges +
segments + quads) 3.8 ms, refinement 0.2 ms, classification 2.0 ms, quality 1.7 ms.

## Not measured yet

- Real devices (flagship, mid-range, low-end), CPU utilisation and thermal behaviour.
- Dropped-frame rate with the live camera pipeline (design: keep-only-latest, so frames are skipped,
  never queued).
- iOS (Kotlin/Native) timings.

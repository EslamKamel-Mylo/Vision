# Known limitations (honest status)

- **Validation data is small**: 14 real cards (28 photos), two card designs. Accuracy on other
  generations, damaged/laminated cards, strong colour casts or very low light is unknown.
- **Front templates are partly in-sample**: generation A was built from 24 real fronts
  (leave-one-out validated, min 0.59 apart from one badly faded card); generation B comes from a single reference scan and is not validated.
- **Partial-back outlines** (fixed; thresholds from a small sample): a back is accepted only if its
  barcode sits in one half of the crop and both emblems are present. Measured on 23 real backs vs 8
  cut-through outlines; the emblem margin is narrow (real ≥ 10.4, the false positive 5.4).
- **Faded / worn fronts**: a card whose print has faded badly (pyramids and hologram barely visible)
  can still fall below the front-layout threshold and be reported as "no ID found" (1 of 24 fronts).
- **Adversarial backgrounds**: a high-contrast checkerboard/tile pattern whose cells are card-sized
  can crowd the card's edges out of the candidate set (seen in a synthetic test; not seen in real photos).
- **Fully occluded edges**: if a finger covers most of one card edge, the edge cannot be recovered
  and the card may be reported with lower confidence or missed in that frame.
- **Glare**: compact saturated hotspots over ≥ 4 % of the card reject the capture even if the text is
  still legible to a human (one dataset photo). Tune `maxGlareFraction` to what your downstream reading tolerates.
- **Auto-capture timing** (`requireStableFrames`, `stabilityThreshold`) has not been tuned on live
  camera footage yet.
- **Performance** measured only on an emulator and JVM; real-device and iOS numbers are pending.
- **iOS**: the `VisionSample` Xcode project builds and processes real card photos in the Simulator
  (correct side and crop), but the live camera driver has not been run on a physical device yet. Frame rotation assumes a portrait UI
  (`frameRotationDegrees = 90`); landscape UIs must update it.
- **Android camera driver** compiles and is used by the sample app but has not been exercised on a
  physical device in this phase (the emulator camera is synthetic).
- **Binary size**: OpenCV adds ~24 MB per ABI (arm64). Use App Bundles, a trimmed OpenCV build, or the
  Kotlin backend if size matters more than the ~15 % speed-up.
- Not published to a Maven repository; consume the modules as Gradle projects for now.

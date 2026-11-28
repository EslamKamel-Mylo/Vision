# iOS test app (SwiftUI)

`VisionSample.xcodeproj` is a ready-to-run Xcode project for testing the Vision SDK on iOS. The Kotlin
side (detection, classification, quality, auto-capture, camera, Compose UI) is built from this repo as
the static framework **`MyloVision`** by a build phase that runs Gradle — there is nothing to install
or copy by hand.

## Run it

1. Open `sample-ios/VisionSample.xcodeproj` in Xcode (26.x tested).
2. Pick a simulator or your iPhone/iPad and press Run. The first build compiles the Kotlin framework
   with Gradle (a few minutes); later builds are incremental.
3. For a real device: select your team under Signing & Capabilities (bundle id `com.mylo.vision.sample`,
   change it if it clashes).

From the command line:

```bash
xcodebuild -project sample-ios/VisionSample.xcodeproj -scheme VisionSample -sdk iphonesimulator -destination 'platform=iOS Simulator,name=iPhone 17 Pro' build
```

## What it does

| Tab | Works on | Shows |
|---|---|---|
| **Live scan** | real iPhone/iPad (the Simulator has no camera) | camera preview, automatic detection and capture, optional debug corners, result |
| **From photo** | Simulator and devices | pick any photo → side, quality scores, timings, perspective-corrected crop (with padding), ID number + birth date/gender/governorate |

To test in the Simulator, add photos with `xcrun simctl addmedia booted <photo.jpg>` (or drag them onto
the Simulator window) and pick them in the **From photo** tab.

## How it is wired

- Build phase **Compile Kotlin Framework**: `./gradlew :vision-ui:embedAndSignAppleFrameworkForXcode`
  (needs `ENABLE_USER_SCRIPT_SANDBOXING = NO`).
- `FRAMEWORK_SEARCH_PATHS = $(SRCROOT)/../vision-ui/build/xcode-frameworks/$(CONFIGURATION)/$(SDK_NAME)`,
  `OTHER_LDFLAGS = -framework MyloVision`.
- Swift calls: `IosInteropKt.createTestScanner()`, `IosInteropKt.processPhoto(scanner:data:onResult:)`,
  `IosInteropKt.imageData(document:)`, `IosInteropKt.summary(result:)`, and
  `VisionScannerViewControllerKt.VisionScannerViewController(...)` for the live camera screen.
- Info.plist keys are generated from build settings (`NSCameraUsageDescription`, etc.).

Verified: builds for the iOS Simulator and processes a real card photo end to end (correct side and
ID number). The live camera tab has not been run on a physical device yet.

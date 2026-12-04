# iOS test app (SwiftUI)

`VisionSample.xcodeproj` is a ready-to-run Xcode project for testing the Vision SDK on iOS. The Kotlin
side (detection, classification, quality, auto-capture, camera, Compose UI, and the ClariVision
verification client) is built from this repo as the static framework **`MyloVision`** (module
`:sample-ios-framework`) by a build phase that runs Gradle — there is nothing to install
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
| **Verify** | Simulator (photos) and devices (camera) | capture front + back, upload both to a ClariVision server (`clarivision-server`), show its status, verdict and the fields it read per side |

**Verify** needs a running server: `make api` and `make worker` in `clarivision-server`. The Simulator
reaches it at `http://localhost:8000` (the default); on a device, enter the Mac's Wi-Fi address in the
Server row. Only this tab uploads anything, and only to the address shown.

To test in the Simulator, add photos with `xcrun simctl addmedia booted <photo.jpg>` (or drag them onto
the Simulator window) and pick them in the **From photo** tab.

## How it is wired

- Build phase **Compile Kotlin Framework**: `./gradlew :sample-ios-framework:embedAndSignAppleFrameworkForXcode`
  (needs `ENABLE_USER_SCRIPT_SANDBOXING = NO`). That module only bundles `:vision-ui` and `:verify-client`
  into one framework (an app can link one Kotlin runtime); `:vision-ui` still builds its own `MyloVision`
  framework for SDK users.
- `FRAMEWORK_SEARCH_PATHS = $(SRCROOT)/../sample-ios-framework/build/xcode-frameworks/$(CONFIGURATION)/$(SDK_NAME)`,
  `OTHER_LDFLAGS = -framework MyloVision`.
- Swift calls: `IosInteropKt.createTestScanner()`, `IosInteropKt.processPhoto(scanner:data:onResult:)`,
  `IosInteropKt.imageData(document:)`, `IosInteropKt.summary(result:)`, and
  `VisionScannerViewControllerKt.VisionScannerViewController(...)` for the live camera screen, and
  `ClariVisionVerifyClient_iosKt.createVerifyClient(baseUrl:)` + `try await client.verify(frontJpeg:backJpeg:onStatus:)`
  for server verification.
- Info.plist allows plain HTTP to local-network servers only (`NSAllowsLocalNetworking`, test app).
- Info.plist keys are generated from build settings (`NSCameraUsageDescription`, etc.).

Verified: builds for the iOS Simulator and processes a real card photo end to end (correct side and
ID number). The live camera tab has not been run on a physical device yet.

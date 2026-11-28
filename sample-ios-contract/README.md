# iOS contract scanner sample (SwiftUI)

`ContractSample.xcodeproj` runs the A4 contract scanner (`vision-a4-ui`, framework **`MyloContractScanner`**).
It is separate from the ID-scanner sample (`sample-ios`): different framework, different UI.

1. Open `sample-ios-contract/ContractSample.xcodeproj` in Xcode.
2. Select your team under Signing & Capabilities (bundle id `com.mylo.vision.contract.dev`).
3. Run on an iPhone (the Simulator has no camera). The first build compiles the Kotlin framework with
   Gradle (`:vision-a4-ui:embedAndSignAppleFrameworkForXcode`).

Flow: pick an output mode → Start scanning → pages are captured automatically (manual shutter as
fallback) → Review (reorder, rotate, retake, delete, add more) → Finish → Export PDF → Share.
Pages are stored in `Library/Caches/a4-contracts` during the session and deleted on "New contract".

# Security & privacy

National ID images are highly sensitive. The SDK is designed so that nothing leaves the device.

## What the SDK guarantees

- **No network**: no SDK module performs network I/O or declares the INTERNET permission. The
  sample app does not declare it either.
- **No persistence**: frames and captures stay in memory. The Android still capture is written to an
  in-memory stream, never a file. Nothing is written to shared storage.
- **No logging of content**: the SDK logs no image data, ID numbers or personal fields. Diagnostics
  expose only geometry, scores and timings.
- **Buffer hygiene**: intermediate pixel buffers containing card content are zeroed after processing;
  the session's fallback frame copy is wiped after use; `ProcessedDocument.wipe()` zeroes outputs.
- **Optional original**: the original capture is only returned when `keepOriginal = true`.
- **No text is read on-device**: the SDK detects, checks and crops the card; it does not OCR or
  extract any field. Reading the card (e.g. server-side OCR) is the host app's responsibility and must
  follow its own consent and data-handling rules.

## What the host app should do

- Call `ProcessedDocument.wipe()` once the image has been uploaded/handed over.
- Upload only over TLS with certificate pinning; never cache ID images unencrypted.
- If you must store an image temporarily, use app-private storage, encrypt it (e.g. Jetpack Security /
  Keychain-protected keys), and delete it after use.
- Set `FLAG_SECURE` (Android) on screens that show IDs; hide content in the iOS app switcher.
  (The sample app leaves it **off** by default so demos can be screen-recorded; build with
  `-Psecure.screens=true` to enable it.)
- Never log `ProcessedDocument.image` or any text read from it downstream; scrub crash-report attachments.

## Test data

Real ID images are never committed: dataset tests read them from a path passed with
`-Pnid.dataset.dir` / `-Pnid.reference.dir`; the layout templates are 16×10 averages of many cards
and contain no recoverable personal data; the device benchmark script removes every copy it makes.

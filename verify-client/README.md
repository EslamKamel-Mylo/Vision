# verify-client

Kotlin Multiplatform (Android + iOS) client for the ClariVision verification server
(`clarivision-server`). Ktor 3 + kotlinx.serialization. Not published yet.

```kotlin
ClariVisionVerifyClient("http://10.0.2.2:8000").use { client ->       // Android emulator → host
    val result = client.verify(frontJpeg, backJpeg) { status -> /* AWAITING_IMAGES, PROCESSING, DONE… */ }
    when (result.status) {
        VerificationStatus.DONE -> result.fields(VerifySide.FRONT)["national_id"]?.value
        else -> result.error // code, message, side
    }
}
```

`verify` creates a session, uploads both sides at the same time, then polls until `done` or `failed`
(`VerifyOptions`: 90 s overall, 750 ms between polls, 30 s per request). A `failed` session is a
normal result. HTTP errors (`VerifyException.Http`, with the server's `code`), network problems
(`Network`) and the overall timeout (`Timeout`, with the session id) throw.

Swift: `ClariVisionVerifyClient_iosKt.createVerifyClient(baseUrl:)` and
`try await client.verify(frontJpeg: Data, backJpeg: Data) { status in … }`.

## Generated code

`src/` holds only the hand-written facade. The API and models (`com.clarivision.verify.generated`) are
generated on every build by OpenAPI Generator (`kotlin` generator, `multiplatform` library) from the
committed spec `openapi/clarivision-verify.json` into `build/generated/openapi`.

```bash
./gradlew :verify-client:refreshOpenApiSpec    # re-download the spec from http://localhost:8000
./gradlew :verify-client:refreshOpenApiSpec -Pclarivision.server.url=http://host:8000
./gradlew :verify-client:generateVerifyApi     # regenerate (also runs before every compile)
```

The facade reads the session as raw JSON and decodes the generated `SessionOut` from it, so per-side
OCR `fields` (`{value, confidence, valid, details, needs_review}`) and `result.cross_checks` reach apps
even before the spec describes them. Unknown keys and statuses never fail parsing.

## Tests

```bash
./gradlew :verify-client:testDebugUnitTest :verify-client:iosSimulatorArm64Test   # mock engine
./gradlew :verify-client:testDebugUnitTest --tests '*LiveServerTest*' -Pclarivision.live.url=http://localhost:8000
```

The live test uploads a synthetic grey card (never a real ID) and needs the API and worker running.

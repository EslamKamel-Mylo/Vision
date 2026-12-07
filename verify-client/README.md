# verify-client

Kotlin Multiplatform (Android + iOS) client for the ClariVision verification server
(`clarivision-server`). Ktor 3 + kotlinx.serialization. Not published yet.

Verification sessions are what a company pays for (one per session that ends `done`). The flow:

1. **Your backend** creates a session with its secret API key: `POST /v1/sessions` →
   `{session_id, upload_token, expires_at, max_attempts}`, and hands the id and token to the app.
2. **The app** (this client) uploads both sides with the upload token and gets a status only: no field
   values ever reach the phone.
3. `retake_required` → photograph the named side(s) again and upload them to the same session (3 attempts).
4. `done` → your backend reads the result (`GET /v1/sessions/{id}` with the API key). `failed` / `expired`
   → your backend creates a new session.

```kotlin
val session = VerifySession(sessionId, uploadToken)                  // from your backend
ClariVisionVerifyClient("http://10.0.2.2:8000").use { client ->       // Android emulator → host
    var state = client.verify(session, frontJpeg, backJpeg) { status -> /* PROCESSING, DONE… */ }
    while (state.status == VerificationStatus.RETAKE_REQUIRED) {
        // state.error = VerifyError(5006, "Blurred Image", FRONT); state.retakeSides, state.attemptsLeft
        state = client.retake(session, state.retakeSides.single(), newJpeg)   // both sides: verify() again
    }
    when (state.status) {
        VerificationStatus.DONE -> /* tell your backend */
        else -> /* FAILED (4003 trials, 3010 expired card, 3101 mismatch) or EXPIRED (4008): new session */
    }
}
```

Uploads use `?wait=10`: the upload that completes the pair answers once processing is done (about 1 s), so
there is rarely any polling; if it is still `processing`, the client long-polls `GET /v1/sessions/{id}/status`
(`VerifyOptions`: 60 s overall, 10 s server wait, 40 s per request). `retake_required`, `failed` and
`expired` are normal results. HTTP errors throw `VerifyException.Http` with the server's `code`
(`session_expired`, `session_closed`, `invalid_upload_token`, `image_too_large`…) and numeric `errorCode`
(4008, 4011, 4001, 5002…); `sessionUnusable` says the session must be replaced. Network problems throw
`Network`, the overall timeout `Timeout`.

`ClariVisionCompanyClient(baseUrl, apiKey)` is the backend side (`createSession()`, `session(id)` with the
fields and cross-checks, `account()`). It is here for Kotlin backends and for the sample apps' debug-only
demo backend; **never ship an API key in an app**.

Swift: `ClariVisionVerifyClient_iosKt.createVerifyClient(baseUrl:)`,
`try await client.verify(session:frontJpeg:backJpeg:onStatus:)`, `try await client.retake(session:side:jpegData:onStatus:)`,
and for demos `createCompanyClient(baseUrl:apiKey:)`.

## Sample apps (demo backend)

The Android and iOS samples have no backend, so in debug builds they create sessions and read results
themselves with a demo company key: on the server `make company NAME="Demo" CREDIT=100`, then

- Android: `clarivision.demoApiKey=cvk_…` in `local.properties` (git-ignored; release builds get an empty key);
- iOS: `CLARIVISION_DEMO_API_KEY=cvk_…` in the Run scheme's environment.

## Generated code

`src/` holds only the hand-written facade. The models (`com.clarivision.verify.generated.model`) are
generated on every build by OpenAPI Generator (`kotlin` generator, `multiplatform` library) from the
committed spec `openapi/clarivision-verify.json` into `build/generated/openapi`.

```bash
./gradlew :verify-client:refreshOpenApiSpec    # re-download the spec from http://localhost:8000
./gradlew :verify-client:refreshOpenApiSpec -Pclarivision.server.url=http://host:8000
./gradlew :verify-client:generateVerifyApi     # regenerate (also runs before every compile)
```

The facade makes its four calls with Ktor directly (the generated API classes can hold only one bearer
token, and the server has two: API key and upload token) and reads responses as raw JSON, so unknown keys
and statuses never fail parsing. The company view also decodes the generated `SessionOut`.

## Tests

```bash
./gradlew :verify-client:testDebugUnitTest :verify-client:iosSimulatorArm64Test   # mock engine
./gradlew :verify-client:testDebugUnitTest --tests '*LiveServerTest*' \
    -Pclarivision.live.url=http://localhost:8000 -Pclarivision.live.key=cvk_...
```

The live test creates a session with the key, uploads a synthetic grey card (never a real ID) and reads the
company view; it needs the API (migrated database) and worker running.

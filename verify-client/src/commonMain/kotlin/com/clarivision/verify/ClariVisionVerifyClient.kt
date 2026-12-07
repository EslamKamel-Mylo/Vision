package com.clarivision.verify

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The phone side of a ClariVision verification (`clarivision-server`).
 *
 * Your **backend** creates the session with its secret API key (`POST /v1/sessions`, or
 * [ClariVisionCompanyClient] in a demo) and gives the app a [VerifySession]: the session id and its
 * short-lived upload token. The app never holds the API key and never sees what was read from the card:
 * it gets a [SessionState] (status and an error code), and your backend fetches the result.
 *
 * ```
 * val client = ClariVisionVerifyClient("https://verify.example.com")
 * var state = client.verify(session, frontJpeg, backJpeg)
 * while (state.status == VerificationStatus.RETAKE_REQUIRED) {
 *     // show state.error?.message, photograph state.retakeSides again
 *     state = client.retake(session, side, newJpeg)
 * }
 * // DONE: tell your backend; FAILED / EXPIRED: your backend starts a new session
 * ```
 *
 * The client owns its [HttpClient]; call [close] when done with it. The images go only to [baseUrl].
 */
public class ClariVisionVerifyClient internal constructor(
    public val baseUrl: String,
    private val options: VerifyOptions,
    engine: HttpClientEngine?,
) : AutoCloseable {

    /** Uses the platform's HTTP engine (OkHttp on Android, NSURLSession on iOS). */
    public constructor(baseUrl: String, options: VerifyOptions = VerifyOptions()) : this(baseUrl, options, null)

    /** With a specific Ktor engine (tests use `MockEngine`). */
    public constructor(baseUrl: String, engine: HttpClientEngine, options: VerifyOptions = VerifyOptions()) :
        this(baseUrl, options, engine as HttpClientEngine?)

    private val http: HttpClient = verifyHttpClient(engine, options.requestTimeout)
    private val root = baseUrl.trimEnd('/')

    /**
     * Uploads [front] and [back] (JPEG bytes) at the same time and waits for the server's answer:
     * [VerificationStatus.DONE], [VerificationStatus.RETAKE_REQUIRED] (photograph [SessionState.retakeSides]
     * again and call [retake]), [VerificationStatus.FAILED] or [VerificationStatus.EXPIRED].
     * [onStatus] is told about each status change.
     *
     * @throws VerifyException on HTTP errors (bad token, closed session, rejected image...), network
     *   failures, or when [VerifyOptions.timeout] passes.
     */
    @Throws(VerifyException::class, kotlin.coroutines.cancellation.CancellationException::class)
    public suspend fun verify(
        session: VerifySession,
        front: ByteArray,
        back: ByteArray,
        onStatus: (VerificationStatus) -> Unit = {},
    ): SessionState {
        val afterUpload = coroutineScope {
            val f = async { upload(session, VerifySide.FRONT, front) }
            val b = async { upload(session, VerifySide.BACK, back) }
            listOf(f.await(), b.await())
        }
        // The upload that completed the pair waited for processing; prefer its (most advanced) answer.
        return waitForResult(session, afterUpload.maxBy { it.status.progress }, StatusTracker(onStatus))
    }

    /** Uploads one side again after [VerificationStatus.RETAKE_REQUIRED] and waits, like [verify]. */
    @Throws(VerifyException::class, kotlin.coroutines.cancellation.CancellationException::class)
    public suspend fun retake(
        session: VerifySession,
        side: VerifySide,
        jpeg: ByteArray,
        onStatus: (VerificationStatus) -> Unit = {},
    ): SessionState = waitForResult(session, upload(session, side, jpeg), StatusTracker(onStatus))

    /** The current state, once (no waiting). */
    @Throws(VerifyException::class, kotlin.coroutines.cancellation.CancellationException::class)
    public suspend fun status(session: VerifySession): SessionState = fetchStatus(session, wait = Duration.ZERO)

    override fun close() {
        http.close()
    }

    private suspend fun waitForResult(session: VerifySession, first: SessionState, tracker: StatusTracker): SessionState {
        var current = first
        tracker.report(current.status)
        val finished = withTimeoutOrNull(options.timeout) {
            while (current.status == VerificationStatus.PROCESSING) {
                delay(options.pollInterval) // only matters against a server that ignores `wait`
                current = fetchStatus(session, options.serverWait) // long poll: the server answers on change
                tracker.report(current.status)
            }
            current
        }
        return finished ?: throw VerifyException.Timeout(session.sessionId, options.timeout, current.status)
    }

    private suspend fun upload(session: VerifySession, side: VerifySide, jpeg: ByteArray): SessionState {
        val body = MultiPartFormDataContent(
            formData {
                append(
                    "image",
                    jpeg,
                    Headers.build {
                        append(HttpHeaders.ContentType, ContentType.Image.JPEG.toString())
                        append(HttpHeaders.ContentDisposition, "filename=\"${side.wire}.jpg\"")
                    },
                )
            },
        )
        val json = request("upload ${side.wire}") {
            http.put("$root/v1/sessions/${session.sessionId}/images/${side.wire}") {
                bearerAuth(session.uploadToken)
                parameter("wait", options.serverWait.inWholeMilliseconds / 1000.0)
                setBody(body)
            }
        }
        return json.state("upload ${side.wire}")
    }

    private suspend fun fetchStatus(session: VerifySession, wait: Duration): SessionState {
        val json = request("get status") {
            http.get("$root/v1/sessions/${session.sessionId}/status") {
                bearerAuth(session.uploadToken)
                if (wait > Duration.ZERO) parameter("wait", wait.inWholeMilliseconds / 1000.0)
            }
        }
        return json.state("get status")
    }
}

private fun JsonObject.state(what: String): SessionState = try {
    SessionState.fromJson(this)
} catch (e: Exception) {
    throw VerifyException.Network("$what: unexpected response (${e.message})", e)
}

/** Timing for [ClariVisionVerifyClient]. */
public data class VerifyOptions(
    /** Overall wait for an answer other than `processing` after the uploads. */
    val timeout: Duration = 60.seconds,
    /** How long the server may hold an upload or status request while processing (it caps this at 10 s). */
    val serverWait: Duration = 10.seconds,
    /** Per HTTP request: must stay above [serverWait] plus the upload time on a slow network. */
    val requestTimeout: Duration = 40.seconds,
    /** Pause before each status poll. */
    val pollInterval: Duration = 300.milliseconds,
)

private class StatusTracker(private val onStatus: (VerificationStatus) -> Unit) {
    private var last: VerificationStatus? = null

    fun report(status: VerificationStatus) {
        if (status != last) {
            last = status
            onStatus(status)
        }
    }
}

internal fun verifyHttpClient(engine: HttpClientEngine?, requestTimeout: Duration): HttpClient {
    val config: io.ktor.client.HttpClientConfig<*>.() -> Unit = {
        install(HttpTimeout) { requestTimeoutMillis = requestTimeout.inWholeMilliseconds }
        expectSuccess = false
    }
    return if (engine != null) HttpClient(engine, config) else HttpClient(config)
}

/** Lenient: the server may add keys and statuses before this client is regenerated. */
internal val VerifyJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
}

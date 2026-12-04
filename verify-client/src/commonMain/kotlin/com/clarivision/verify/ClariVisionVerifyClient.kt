package com.clarivision.verify

import com.clarivision.verify.generated.api.SessionsApi
import com.clarivision.verify.generated.infrastructure.HttpResponse
import com.clarivision.verify.generated.model.SessionOut
import com.clarivision.verify.generated.model.Side
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.forms.FormPart
import io.ktor.client.request.forms.InputProvider
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.Buffer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Verifies an Egyptian national ID with a ClariVision server (`clarivision-server`).
 *
 * ```
 * val client = ClariVisionVerifyClient("http://10.0.2.2:8000")   // Android emulator → host
 * val result = client.verify(frontJpeg, backJpeg)                  // create, upload both, poll
 * if (result.status == VerificationStatus.DONE) result.fields(VerifySide.FRONT)["national_id"]?.value
 * ```
 *
 * One call: creates a session, uploads front and back concurrently (multipart field `image`, JPEG),
 * then polls the session until the server reports `done` or `failed`, and returns it. A `failed`
 * session is a normal result (see [VerificationResult.error]); transport problems, HTTP errors and
 * the overall [VerifyOptions.timeout] throw [VerifyException].
 *
 * The client owns its [HttpClient]; call [close] when done with it. The images are sent only to
 * [baseUrl]: point it at a server you run.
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

    private val http: HttpClient = run {
        val config: io.ktor.client.HttpClientConfig<*>.() -> Unit = {
            install(ContentNegotiation) { json(VerifyJson) }
            install(HttpTimeout) { requestTimeoutMillis = options.requestTimeout.inWholeMilliseconds }
            expectSuccess = false
        }
        if (engine != null) HttpClient(engine, config) else HttpClient(config)
    }
    private val api = SessionsApi(baseUrl.trimEnd('/'), http)

    /**
     * Creates a session, uploads [front] and [back] (JPEG bytes) at the same time, and waits for the
     * server's verdict. [onStatus] is told about each status change (`AWAITING_IMAGES` once the
     * session exists, `PROCESSING` after the uploads, then `DONE` / `FAILED`).
     *
     * @throws VerifyException on HTTP errors, network failures, or when [VerifyOptions.timeout] passes.
     */
    @Throws(VerifyException::class, kotlin.coroutines.cancellation.CancellationException::class)
    public suspend fun verify(
        front: ByteArray,
        back: ByteArray,
        onStatus: (VerificationStatus) -> Unit = {},
    ): VerificationResult {
        val created = call("create session") { api.createSessionV1SessionsPost() }
        val id = created.id
        var last = created.status
        onStatus(last)

        val afterUpload = coroutineScope {
            val f = async { call("upload front") { api.uploadImageV1SessionsSessionIdImagesSidePut(id, Side.front, jpegPart(front, "front")) } }
            val b = async { call("upload back") { api.uploadImageV1SessionsSessionIdImagesSidePut(id, Side.back, jpegPart(back, "back")) } }
            listOf(f.await(), b.await())
        }
        // Whichever upload landed second saw both images; prefer the most advanced status.
        var current = afterUpload.maxBy { it.status.ordinal }
        if (current.status != last) { last = current.status; onStatus(last) }

        val finished = withTimeoutOrNull(options.timeout) {
            while (!current.status.isFinal) {
                delay(options.pollInterval)
                current = call("get session") { api.getSessionV1SessionsSessionIdGet(id) }
                if (current.status != last) { last = current.status; onStatus(last) }
            }
            current
        }
        return finished ?: throw VerifyException.Timeout(id, options.timeout, current.status)
    }

    /** Polls once: the current state of a session created earlier. */
    @Throws(VerifyException::class, kotlin.coroutines.cancellation.CancellationException::class)
    public suspend fun session(id: String): VerificationResult = call("get session") { api.getSessionV1SessionsSessionIdGet(id) }

    override fun close() {
        http.close()
    }

    /**
     * Runs one generated API call and turns the response into a [VerificationResult]. The body is read
     * as raw JSON first so fields the generated models do not know yet (OCR fields, cross checks)
     * are kept; see [VerificationResult.fromJson].
     */
    private suspend fun call(what: String, request: suspend () -> HttpResponse<SessionOut>): VerificationResult {
        val response = try {
            request().response
        } catch (e: VerifyException) {
            throw e
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw VerifyException.Network("$what failed: ${e.message ?: e::class.simpleName}", e)
        }
        val status = response.status.value
        if (status !in 200..299) {
            val text = runCatching { response.bodyAsText() }.getOrDefault("")
            val obj = runCatching { VerifyJson.parseToJsonElement(text).jsonObject }.getOrNull()
            val code = obj?.get("code")?.jsonPrimitive?.content ?: "http_$status"
            val message = obj?.get("message")?.jsonPrimitive?.content ?: text.take(200).ifBlank { "HTTP $status" }
            throw VerifyException.Http(status, code, "$what: $message")
        }
        val json = try {
            response.body<JsonObject>()
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw VerifyException.Network("$what: unreadable response (${e.message})", e)
        }
        return try {
            VerificationResult.fromJson(json)
        } catch (e: Exception) {
            throw VerifyException.Network("$what: unexpected response (${e.message})", e)
        }
    }

    private fun jpegPart(bytes: ByteArray, name: String) = FormPart(
        key = "image",
        value = InputProvider(bytes.size.toLong()) { Buffer().apply { write(bytes) } },
        headers = Headers.build {
            append(HttpHeaders.ContentType, ContentType.Image.JPEG.toString())
            append(HttpHeaders.ContentDisposition, "filename=\"$name.jpg\"")
        },
    )
}

/** Timing for [ClariVisionVerifyClient.verify]. */
public data class VerifyOptions(
    /** Overall wait for `done` / `failed` after the uploads. */
    val timeout: Duration = 90.seconds,
    /** Delay between two session polls. */
    val pollInterval: Duration = 750.milliseconds,
    /** Per HTTP request (an upload over a slow network included). */
    val requestTimeout: Duration = 30.seconds,
)

/** Lenient: the server may add keys and statuses before this client is regenerated. */
internal val VerifyJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
}

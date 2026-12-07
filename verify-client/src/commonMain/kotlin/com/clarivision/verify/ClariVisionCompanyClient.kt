package com.clarivision.verify

import com.clarivision.verify.generated.model.AccountOut
import com.clarivision.verify.generated.model.CreateSessionOut
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The **company** side of ClariVision: creates sessions and reads results with the secret API key.
 *
 * This belongs on your backend (Kotlin servers can use it). An app that contains an API key gives it to
 * anyone who unpacks the app, and with it every result your company paid for. The sample apps use it
 * only in debug builds, as a stand-in for a backend, with a key kept out of git.
 *
 * ```
 * val company = ClariVisionCompanyClient(baseUrl, apiKey)
 * val session = company.createSession()          // → give session to the app (id + upload token)
 * // ... the app runs ClariVisionVerifyClient.verify(session, ...) until DONE ...
 * val result = company.session(session.sessionId) // fields, cross-checks, error details
 * ```
 */
public class ClariVisionCompanyClient internal constructor(
    public val baseUrl: String,
    private val apiKey: String,
    engine: HttpClientEngine?,
    requestTimeout: Duration,
) : AutoCloseable {

    public constructor(baseUrl: String, apiKey: String, requestTimeout: Duration = 30.seconds) :
        this(baseUrl, apiKey, null, requestTimeout)

    /** With a specific Ktor engine (tests use `MockEngine`). */
    public constructor(baseUrl: String, apiKey: String, engine: HttpClientEngine) :
        this(baseUrl, apiKey, engine as HttpClientEngine?, 30.seconds)

    private val http: HttpClient = verifyHttpClient(engine, requestTimeout)
    private val root = baseUrl.trimEnd('/')

    /**
     * Starts a verification. Free: only a session that ends `done` is charged.
     *
     * @throws VerifyException.Http 402 / 4002 when the balance does not cover another session, 429 / 4010
     *   at the open-session cap, 429 / 4009 above the creation rate, 401 / 4001 for a wrong key.
     */
    @Throws(VerifyException::class, kotlin.coroutines.cancellation.CancellationException::class)
    public suspend fun createSession(): VerifySession {
        val created = request("create session") { http.post("$root/v1/sessions") { bearerAuth(apiKey) } }
            .decode("create session", CreateSessionOut.serializer())
        return VerifySession(created.sessionId, created.uploadToken, created.expiresAt, created.maxAttempts)
    }

    /** The full verification: fields, cross-checks, error details. Another company's session is a 404. */
    @Throws(VerifyException::class, kotlin.coroutines.cancellation.CancellationException::class)
    public suspend fun session(sessionId: String): VerificationResult {
        val json = request("get session") { http.get("$root/v1/sessions/$sessionId") { bearerAuth(apiKey) } }
        return try {
            VerificationResult.fromJson(json)
        } catch (e: Exception) {
            throw VerifyException.Network("get session: unexpected response (${e.message})", e)
        }
    }

    /** Balance (successful verifications left), open sessions and limits. */
    @Throws(VerifyException::class, kotlin.coroutines.cancellation.CancellationException::class)
    public suspend fun account(): AccountOut =
        request("get account") { http.get("$root/v1/account") { bearerAuth(apiKey) } }
            .decode("get account", AccountOut.serializer())

    override fun close() {
        http.close()
    }

    override fun toString(): String = "ClariVisionCompanyClient($baseUrl)" // never the key
}

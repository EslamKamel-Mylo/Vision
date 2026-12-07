package com.mylo.vision.sample.nid

import com.clarivision.verify.ClariVisionCompanyClient
import com.clarivision.verify.VerificationResult
import com.clarivision.verify.VerifySession
import io.ktor.client.engine.HttpClientEngine

/**
 * Stand-in for the company's backend, so the sample runs without one. In a real app these two calls
 * happen on the company's server, with its secret API key, and the app receives only the session id and
 * upload token (and later "done"); it never sees the key or the fields.
 *
 * The key comes from `clarivision.demoApiKey` in local.properties, debug builds only (BuildConfig.DEMO_API_KEY).
 */
internal class DemoBackend(private val baseUrl: String, private val apiKey: String, private val engine: HttpClientEngine) {

    /** POST /v1/sessions with the API key: what the company backend does before opening the scan screen. */
    suspend fun createSession(): VerifySession = client().use { it.createSession() }

    /** GET /v1/sessions/{id} with the API key: the company backend reads the result after "done". */
    suspend fun result(sessionId: String): VerificationResult = client().use { it.session(sessionId) }

    private fun client() = ClariVisionCompanyClient(baseUrl, apiKey, engine)

    companion object {
        const val MISSING_KEY = "No demo API key. Create one on the server (make company NAME=\"Demo\" CREDIT=100), " +
            "put clarivision.demoApiKey=cvk_… in local.properties and rebuild. A real app gets its session from its backend."
    }
}

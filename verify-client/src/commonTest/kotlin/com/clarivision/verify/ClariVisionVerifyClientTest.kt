package com.clarivision.verify

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val ID = "3f2c1d7e-0000-4000-8000-000000000001"
private const val TOKEN = "cvu_test-token"
private const val KEY = "cvk_test-key"
private val SESSION = VerifySession(ID, TOKEN)
private val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)

/** What the server sends the phone: status only. */
private fun phone(
    status: String,
    front: Boolean = true,
    back: Boolean = true,
    attempts: Int = 0,
    code: Int? = null,
    message: String? = null,
    side: String? = null,
) = """
    {"session_id":"$ID","status":"$status","front_uploaded":$front,"back_uploaded":$back,
     "attempts":$attempts,"attempts_left":${3 - attempts},"expires_at":"2026-12-06T12:30:00Z",
     "error_code":${code ?: "null"},"error_message":${message?.let { "\"$it\"" } ?: "null"},
     "error_side":${side?.let { "\"$it\"" } ?: "null"}}
""".trimIndent()

private val DONE_RESULT = """
    {"front":{"method":"contour","corners":[[1,2],[3,4],[5,6],[7,8]],"side":"front","confidence":0.93,"flipped":false,
              "fields":{
                "national_id":{"value":"29506221600274","confidence":0.97,"valid":true,"details":{"birth_date":"1995-06-22"},"needs_review":false},
                "name":{"value":"محمد أحمد","confidence":0.71,"valid":null,"details":{},"needs_review":true}},
              "brand_new_key":{"x":1}},
     "back":{"method":"full_frame","side":"back","confidence":0.88,"flipped":true,
             "fields":{"expiry_date":{"value":null,"confidence":0.2,"valid":null,"details":{},"needs_review":true}}},
     "cross_checks":[{"name":"national_id_match","ok":true,"message":"ok","details":{}}]}
""".trimIndent()

private fun company(status: String, result: String = "null", error: String = "null", charged: Boolean = false) = """
    {"id":"$ID","status":"$status","front":{"uploaded":true},"back":{"uploaded":true},
     "result":$result,"error":$error,"attempts":1,"expires_at":"2026-12-06T12:30:00Z","charged":$charged,
     "created_at":"2026-12-06T12:00:00Z","updated_at":"2026-12-06T12:00:01Z","processed_at":null}
""".trimIndent()

/** A scripted server: answers for the upload that completes the pair, then for each status poll. */
private class FakeServer(private val afterPair: String, private val polls: List<String> = emptyList()) {
    val requests = mutableListOf<HttpRequestData>()
    val uploads = mutableListOf<String>()
    private var poll = 0

    fun MockRequestHandleScope.handle(req: HttpRequestData): HttpResponseData {
        requests += req
        val path = req.url.encodedPath
        val bearer = req.headers[HttpHeaders.Authorization]
        return when {
            req.method == HttpMethod.Post && path == "/v1/sessions" ->
                if (bearer == "Bearer $KEY") json("""{"session_id":"$ID","upload_token":"$TOKEN","status":"awaiting_images","expires_at":"2026-12-06T12:30:00Z","max_attempts":3}""", HttpStatusCode.Created)
                else error401("invalid_api_key")
            bearer != "Bearer $TOKEN" && bearer != "Bearer $KEY" -> error401("invalid_upload_token")
            req.method == HttpMethod.Put && path.startsWith("/v1/sessions/$ID/images/") -> {
                val side = path.substringAfterLast('/')
                uploads += side
                if (uploads.size == 1) json(phone("awaiting_images", front = side == "front", back = side == "back")) else json(afterPair)
            }
            req.method == HttpMethod.Get && path == "/v1/sessions/$ID/status" -> json(polls[minOf(poll++, polls.lastIndex)])
            req.method == HttpMethod.Get && path == "/v1/sessions/$ID" ->
                json(company("done", DONE_RESULT, charged = true))
            else -> json("""{"detail":{"code":"session_not_found","error_code":5004,"message":"no route $path"}}""", HttpStatusCode.NotFound)
        }
    }

    fun engine(scope: TestScope) = testEngine(scope) { req -> handle(req) }

    private fun MockRequestHandleScope.error401(code: String) =
        json("""{"detail":{"code":"$code","error_code":4001,"message":"Invalid"}}""", HttpStatusCode.Unauthorized)
}

private fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
    respond(body, status, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))

class ClariVisionVerifyClientTest {

    @Test
    fun uploadsBothSidesWithTheTokenAndReturnsTheStatusOnly() = runTest {
        val server = FakeServer(afterPair = phone("done", attempts = 1))
        val seen = mutableListOf<VerificationStatus>()
        val state = ClariVisionVerifyClient("http://server:8000/", server.engine(this)).use {
            it.verify(SESSION, JPEG, JPEG) { s -> seen += s }
        }

        assertEquals(VerificationStatus.DONE, state.status)
        assertEquals(ID, state.sessionId)
        assertEquals(1, state.attempts)
        assertNull(state.error)
        assertEquals(listOf(VerificationStatus.DONE), seen)
        assertEquals(setOf("front", "back"), server.uploads.toSet())
        server.requests.forEach { assertEquals("Bearer $TOKEN", it.headers[HttpHeaders.Authorization]) }
        server.requests.forEach { assertEquals("10.0", it.url.parameters["wait"], "server-side wait on uploads") }
        assertEquals("server", server.requests.first().url.host)
    }

    @Test
    fun uploadsAreMultipartJpegNamedImage() = runTest {
        val server = FakeServer(afterPair = phone("done"))
        ClariVisionVerifyClient("http://server:8000", server.engine(this)).use { it.verify(SESSION, JPEG, JPEG) }

        val puts = server.requests.filter { it.method == HttpMethod.Put }
        assertEquals(2, puts.size)
        puts.forEach { req ->
            val body = req.body as OutgoingContent
            assertEquals(ContentType.MultiPart.FormData, body.contentType?.withoutParameters())
            val text = readBody(req)
            assertTrue("name=image" in text || "name=\"image\"" in text, text)
            assertTrue("image/jpeg" in text, text)
        }
    }

    @Test
    fun longPollsWhileProcessing() = runTest {
        val server = FakeServer(afterPair = phone("processing"), polls = listOf(phone("processing"), phone("done", attempts = 1)))
        val seen = mutableListOf<VerificationStatus>()
        val state = ClariVisionVerifyClient("http://server:8000", server.engine(this)).use { it.verify(SESSION, JPEG, JPEG) { s -> seen += s } }

        assertEquals(VerificationStatus.DONE, state.status)
        assertEquals(listOf(VerificationStatus.PROCESSING, VerificationStatus.DONE), seen)
        val polls = server.requests.filter { it.url.encodedPath.endsWith("/status") }
        assertEquals(2, polls.size)
        polls.forEach { assertEquals("10.0", it.url.parameters["wait"]) }
    }

    @Test
    fun retakeRequiredNamesTheSideAndRetakeUploadsOnlyIt() = runTest {
        val server = FakeServer(
            afterPair = phone("retake_required", attempts = 1, code = 5006, message = "Blurred Image", side = "front"),
        )
        ClariVisionVerifyClient("http://server:8000", server.engine(this)).use { client ->
            val state = client.verify(SESSION, JPEG, JPEG)
            assertEquals(VerificationStatus.RETAKE_REQUIRED, state.status)
            assertEquals(VerifyError(5006, "Blurred Image", VerifySide.FRONT), state.error)
            assertEquals(listOf(VerifySide.FRONT), state.retakeSides)
            assertEquals(2, state.attemptsLeft)
            assertFalse(state.status.isFinal)

            client.retake(SESSION, VerifySide.FRONT, JPEG)
        }
        assertEquals(3, server.uploads.size)
        assertEquals("front", server.uploads.last())
    }

    @Test
    fun noSideMeansRetakeBoth() = runTest {
        val server = FakeServer(afterPair = phone("retake_required", attempts = 1, code = 5006, message = "Blurred Image"))
        val state = ClariVisionVerifyClient("http://server:8000", server.engine(this)).use { it.verify(SESSION, JPEG, JPEG) }
        assertEquals(VerifySide.entries, state.retakeSides)
    }

    @Test
    fun failedAndExpiredAreFinalResultsNotExceptions() = runTest {
        for ((status, code) in listOf("failed" to 4003, "expired" to 4008)) {
            val server = FakeServer(afterPair = phone(status, attempts = 3, code = code, message = "x"))
            val state = ClariVisionVerifyClient("http://server:8000", server.engine(this)).use { it.verify(SESSION, JPEG, JPEG) }
            assertTrue(state.status.isFinal)
            assertEquals(code, state.error?.code)
            assertEquals(emptyList(), state.retakeSides)
        }
    }

    @Test
    fun httpErrorCarriesServerCodes() = runTest {
        val engine = testEngine(this) { _ ->
            json("""{"detail":{"code":"session_expired","error_code":4008,"message":"Session Expired"}}""", HttpStatusCode.Conflict)
        }
        val e = assertFailsWith<VerifyException.Http> { ClariVisionVerifyClient("http://server:8000", engine).use { it.verify(SESSION, JPEG, JPEG) } }
        assertEquals(409, e.status)
        assertEquals("session_expired", e.code)
        assertEquals(4008, e.errorCode)
        assertTrue(e.sessionUnusable)
        assertTrue("Session Expired" in e.message.orEmpty())
    }

    @Test
    fun wrongTokenIsAnHttpError() = runTest {
        val server = FakeServer(afterPair = phone("done"))
        val e = assertFailsWith<VerifyException.Http> {
            ClariVisionVerifyClient("http://server:8000", server.engine(this)).use { it.verify(VerifySession(ID, "cvu_wrong"), JPEG, JPEG) }
        }
        assertEquals(401, e.status)
        assertEquals("invalid_upload_token", e.code)
    }

    @Test
    fun timesOutWhenTheServerNeverFinishes() = runTest {
        val server = FakeServer(afterPair = phone("processing"), polls = listOf(phone("processing")))
        val options = VerifyOptions(timeout = 5.seconds)
        val e = assertFailsWith<VerifyException.Timeout> {
            ClariVisionVerifyClient("http://server:8000", server.engine(this), options).use { it.verify(SESSION, JPEG, JPEG) }
        }
        assertEquals(ID, e.sessionId)
        assertEquals(VerificationStatus.PROCESSING, e.lastStatus)
    }

    @Test
    fun unknownStatusDoesNotBreakParsing() = runTest {
        val server = FakeServer(afterPair = phone("queued_for_review"))
        val state = ClariVisionVerifyClient("http://server:8000", server.engine(this)).use { it.verify(SESSION, JPEG, JPEG) }
        assertEquals(VerificationStatus.UNKNOWN, state.status)
    }

    @Test
    fun tokenStaysOutOfToString() {
        assertFalse(TOKEN in SESSION.toString())
    }
}

class ClariVisionCompanyClientTest {

    @Test
    fun createsASessionWithTheApiKey() = runTest {
        val server = FakeServer(afterPair = phone("done"))
        val session = ClariVisionCompanyClient("http://server:8000", KEY, server.engine(this)).use { it.createSession() }
        assertEquals(VerifySession(ID, TOKEN, "2026-12-06T12:30:00Z", 3), session)
        assertEquals("Bearer $KEY", server.requests.single().headers[HttpHeaders.Authorization])
    }

    @Test
    fun wrongKeyIsRefused() = runTest {
        val server = FakeServer(afterPair = phone("done"))
        val e = assertFailsWith<VerifyException.Http> {
            ClariVisionCompanyClient("http://server:8000", "cvk_wrong", server.engine(this)).use { it.createSession() }
        }
        assertEquals(4001, e.errorCode)
    }

    @Test
    fun readsTheFullResult() = runTest {
        val server = FakeServer(afterPair = phone("done"))
        val result = ClariVisionCompanyClient("http://server:8000", KEY, server.engine(this)).use { it.session(ID) }

        assertEquals(VerificationStatus.DONE, result.status)
        assertTrue(result.charged)
        assertEquals(1, result.attempts)
        val id = result.fields(VerifySide.FRONT).getValue("national_id")
        assertEquals("29506221600274", id.value)
        assertEquals(0.97, id.confidence)
        assertEquals(true, id.valid)
        assertFalse(id.needsReview)
        assertEquals("1995-06-22", id.details["birth_date"].toString().trim('"'))
        assertTrue(result.fields(VerifySide.FRONT).getValue("name").needsReview)
        assertNull(result.fields(VerifySide.BACK).getValue("expiry_date").value)
        assertTrue(result.needsReview)
        assertEquals(listOf("national_id", "name"), result.fields(VerifySide.FRONT).keys.toList(), "server order kept")
        assertEquals("front", result.front?.detectedSide)
        assertEquals(true, result.back?.flipped)
        assertEquals(1, result.crossChecks?.size)
        assertNotNull(result.session, "generated model still decodes with unknown keys")
        assertEquals("contour", result.session?.result?.front?.method)
    }

    @Test
    fun failedResultCarriesTheErrorCodes() = runTest {
        val error = """{"code":"exceeded_trials","error_code":4003,"message":"Exceeded Number of Trials","side":"front","descriptions":[]}"""
        val engine = testEngine(this) { _ -> json(company("failed", error = error)) }
        val result = ClariVisionCompanyClient("http://server:8000", KEY, engine).use { it.session(ID) }
        assertEquals(VerificationStatus.FAILED, result.status)
        assertEquals(VerifyError(4003, "Exceeded Number of Trials", VerifySide.FRONT, "exceeded_trials"), result.error)
        assertFalse(result.charged)
    }
}

/**
 * Runs the mock on the test scheduler: with Ktor's default IO dispatcher a request is in flight on a
 * real thread, and runTest's virtual clock would jump straight to the verify timeout meanwhile.
 */
private fun testEngine(scope: TestScope, handler: MockRequestHandler) = MockEngine(
    MockEngineConfig().apply {
        dispatcher = StandardTestDispatcher(scope.testScheduler)
        addHandler(handler)
    },
)

private suspend fun readBody(req: HttpRequestData): String = req.body.toByteArray().decodeToString()

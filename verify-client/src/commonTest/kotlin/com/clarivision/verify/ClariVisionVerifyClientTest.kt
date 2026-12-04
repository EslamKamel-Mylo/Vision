package com.clarivision.verify

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.MockRequestHandleScope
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
private val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)

private fun session(status: String, front: Boolean = false, back: Boolean = false, result: String = "null", error: String = "null") = """
    {"id":"$ID","status":"$status",
     "front":{"uploaded":$front},"back":{"uploaded":$back},
     "result":$result,"error":$error,
     "created_at":"2026-12-04T10:00:00Z","updated_at":"2026-12-04T10:00:01Z","processed_at":null}
""".trimIndent()

/** Today's shape plus what milestones 3/4 add: per-side `fields` and `cross_checks`, and keys no model knows. */
private val DONE_RESULT = """
    {"front":{"method":"contour","corners":[[1,2],[3,4],[5,6],[7,8]],"side":"front","confidence":0.93,"flipped":false,
              "fields":{
                "national_id":{"value":"29506221600274","confidence":0.97,"valid":true,"details":{"birth_date":"1995-06-22"},"needs_review":false},
                "name":{"value":"محمد أحمد","confidence":0.71,"valid":null,"details":{},"needs_review":true}},
              "brand_new_key":{"x":1}},
     "back":{"method":"full_frame","side":"back","confidence":0.88,"flipped":true,
             "fields":{"expiry_date":{"value":null,"confidence":0.2,"valid":null,"details":{},"needs_review":true}}},
     "cross_checks":{"national_id_match":{"ok":true}}}
""".trimIndent()

private class FakeServer(private val polls: List<String>) {
    val requests = mutableListOf<HttpRequestData>()
    val uploads = mutableListOf<String>()
    private var poll = 0

    fun MockRequestHandleScope.handle(req: HttpRequestData): HttpResponseData {
        requests += req
        val path = req.url.encodedPath
        return when {
            req.method == HttpMethod.Post && path == "/v1/sessions" -> json(session("awaiting_images"), HttpStatusCode.Created)
            req.method == HttpMethod.Put && path.startsWith("/v1/sessions/$ID/images/") -> {
                val side = path.substringAfterLast('/')
                uploads += side
                // Second upload completes the pair, like the real server.
                json(if (uploads.size == 2) session("processing", true, true) else session("awaiting_images", side == "front", side == "back"))
            }
            req.method == HttpMethod.Get && path == "/v1/sessions/$ID" -> json(polls[minOf(poll++, polls.lastIndex)])
            else -> json("""{"code":"not_found","message":"no route $path"}""", HttpStatusCode.NotFound)
        }
    }

    fun engine(scope: TestScope) = testEngine(scope) { req -> handle(req) }

    private fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(body, status, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
}

class ClariVisionVerifyClientTest {

    @Test
    fun createsUploadsBothSidesPollsAndReturnsFields() = runTest {
        val server = FakeServer(listOf(session("processing", true, true), session("done", true, true, DONE_RESULT)))
        val seen = mutableListOf<VerificationStatus>()
        val result = ClariVisionVerifyClient("http://server:8000/", server.engine(this)).use { it.verify(JPEG, JPEG) { s -> seen += s } }

        assertEquals(VerificationStatus.DONE, result.status)
        assertEquals(ID, result.id)
        assertEquals(listOf(VerificationStatus.AWAITING_IMAGES, VerificationStatus.PROCESSING, VerificationStatus.DONE), seen)
        assertEquals(setOf("front", "back"), server.uploads.toSet())
        assertEquals(2, server.requests.count { it.url.encodedPath == "/v1/sessions/$ID" }, "polls until done")
        assertEquals("server", server.requests.first().url.host)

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
        assertNotNull(result.crossChecks?.get("national_id_match"))
        assertNotNull(result.session, "generated model still decodes with unknown keys")
        assertEquals("contour", result.session?.result?.front?.method)
    }

    @Test
    fun uploadsAreMultipartJpegNamedImage() = runTest {
        val server = FakeServer(listOf(session("done", true, true, DONE_RESULT)))
        ClariVisionVerifyClient("http://server:8000", server.engine(this)).use { it.verify(JPEG, JPEG) }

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
    fun failedSessionIsAResultNotAnException() = runTest {
        val failed = session("failed", true, true, error = """{"code":"no_card","message":"No ID card found.","side":"back"}""")
        val server = FakeServer(listOf(failed))
        val result = ClariVisionVerifyClient("http://server:8000", server.engine(this)).use { it.verify(JPEG, JPEG) }

        assertEquals(VerificationStatus.FAILED, result.status)
        assertEquals(VerifyError("no_card", "No ID card found.", VerifySide.BACK), result.error)
        assertNull(result.front)
    }

    @Test
    fun httpErrorCarriesServerCode() = runTest {
        val engine = testEngine(this) { req ->
            if (req.method == HttpMethod.Post) respond(session("awaiting_images"), HttpStatusCode.Created, headersOf(HttpHeaders.ContentType, "application/json"))
            else respond("""{"code":"not_jpeg","message":"Only JPEG images are accepted."}""", HttpStatusCode.UnsupportedMediaType, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val e = assertFailsWith<VerifyException.Http> { ClariVisionVerifyClient("http://server:8000", engine).use { it.verify(JPEG, JPEG) } }
        assertEquals(415, e.status)
        assertEquals("not_jpeg", e.code)
    }

    @Test
    fun timesOutWhenTheServerNeverFinishes() = runTest {
        val server = FakeServer(listOf(session("processing", true, true)))
        val options = VerifyOptions(timeout = 5.seconds, pollInterval = 1.seconds)
        val e = assertFailsWith<VerifyException.Timeout> {
            ClariVisionVerifyClient("http://server:8000", server.engine(this), options).use { it.verify(JPEG, JPEG) }
        }
        assertEquals(ID, e.sessionId)
        assertEquals(VerificationStatus.PROCESSING, e.lastStatus)
    }

    @Test
    fun unknownStatusDoesNotBreakParsing() = runTest {
        val server = FakeServer(listOf(session("queued_for_review", true, true), session("done", true, true, DONE_RESULT)))
        val seen = mutableListOf<VerificationStatus>()
        val result = ClariVisionVerifyClient("http://server:8000", server.engine(this)).use { it.verify(JPEG, JPEG) { s -> seen += s } }
        assertTrue(VerificationStatus.UNKNOWN in seen)
        assertEquals(VerificationStatus.DONE, result.status)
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

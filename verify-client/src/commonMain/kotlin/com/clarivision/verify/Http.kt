package com.clarivision.verify

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Runs one request and returns its JSON body. Error statuses become [VerifyException.Http] with the
 * server's `{"detail": {"code", "error_code", "message"}}`; transport problems become [VerifyException.Network].
 */
internal suspend fun request(what: String, send: suspend () -> HttpResponse): JsonObject {
    val response = try {
        send()
    } catch (e: kotlin.coroutines.cancellation.CancellationException) {
        throw e
    } catch (e: Exception) {
        throw VerifyException.Network("$what failed: ${e.message ?: e::class.simpleName}", e)
    }
    val status = response.status.value
    val text = try {
        response.bodyAsText()
    } catch (e: kotlin.coroutines.cancellation.CancellationException) {
        throw e
    } catch (e: Exception) {
        throw VerifyException.Network("$what: unreadable response (${e.message})", e)
    }
    val json = runCatching { VerifyJson.parseToJsonElement(text).jsonObject }.getOrNull()
    if (status !in 200..299) {
        // FastAPI puts our error in "detail"; its own 422 validation errors put a list there.
        val detail = json?.get("detail") as? JsonObject ?: json
        throw VerifyException.Http(
            status = status,
            code = detail?.get("code").string() ?: "http_$status",
            errorCode = (detail?.get("error_code") as? JsonPrimitive)?.intOrNull,
            message = "$what: " + (detail?.get("message").string() ?: text.take(200).ifBlank { "HTTP $status" }),
        )
    }
    return json ?: throw VerifyException.Network("$what: response is not a JSON object", null)
}

internal fun <T> JsonObject.decode(what: String, serializer: KSerializer<T>): T = try {
    VerifyJson.decodeFromJsonElement(serializer, this)
} catch (e: Exception) {
    throw VerifyException.Network("$what: unexpected response (${e.message})", e)
}

private fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.contentOrNull
